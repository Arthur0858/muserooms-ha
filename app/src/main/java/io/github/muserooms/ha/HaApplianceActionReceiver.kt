package io.github.muserooms.ha

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** Validated payload for an appliance "Taken out" notification action. */
data class HaApplianceActionPayload(
    val entityId: String,
    val label: String,
    val cycleAtMs: Long,
)

/**
 * Thread-safe persistent store of acknowledged appliance completion cycles (`entityId -> cycleAtMs`),
 * written atomically to `files/ha/appliance-acks.json` in app-private storage.
 * Never stores tokens, URLs, or raw entity states.
 */
object HaApplianceAckStore {
    private const val TAG = "HaApplianceAckStore"
    const val RELATIVE_PATH = "ha/appliance-acks.json"
    const val VERSION = 1
    const val MAX_ENTRIES = 64

    private val lock = Any()

    fun file(context: Context): File = File(context.filesDir, RELATIVE_PATH)

    /** Serializes acknowledgement map to JSON. */
    fun toJson(acks: Map<String, Long>): String {
        val entriesObj = JSONObject()
        for ((k, v) in acks) {
            if (k.isNotBlank() && v > 0L) {
                entriesObj.put(k, v)
            }
        }
        return JSONObject()
            .put("version", VERSION)
            .put("acks", entriesObj)
            .toString()
    }

    /** Parses JSON produced by [toJson]; returns empty map on malformed input. */
    fun fromJson(text: String): Map<String, Long> {
        val root = try {
            JSONObject(text.removePrefix("\uFEFF"))
        } catch (e: Exception) {
            Log.w(TAG, "Malformed appliance ack JSON: ${e.javaClass.simpleName}")
            return emptyMap()
        }
        if (root.optInt("version", -1) != VERSION) return emptyMap()
        val obj = root.optJSONObject("acks") ?: return emptyMap()
        val out = LinkedHashMap<String, Long>()
        for (k in obj.keys()) {
            val id = k.trim()
            val v = (obj.opt(k) as? Number)?.toLong() ?: continue
            if (id.isNotEmpty() && v > 0L) {
                out[id] = v
            }
        }
        return out
    }

    /** Loads persisted acknowledgements from [file]. Synchronized for concurrent access. */
    fun load(file: File): Map<String, Long> = synchronized(lock) {
        if (!file.isFile) return emptyMap()
        val text = try {
            file.readText(Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read appliance acks: ${e.javaClass.simpleName}")
            return emptyMap()
        }
        fromJson(text)
    }

    /**
     * Records an acknowledgement for [entityId] at completion cycle [cycleAtMs].
     * Keeps the newer cycle timestamp when an older one arrives, caps stored entries to [MAX_ENTRIES],
     * and writes atomically via a temporary sibling file.
     */
    fun record(file: File, entityId: String, cycleAtMs: Long): Boolean {
        val id = entityId.trim()
        if (id.isEmpty() || cycleAtMs <= 0L) return false
        return synchronized(lock) {
            val current = LinkedHashMap<String, Long>()
            if (file.isFile) {
                val existingText = try {
                    file.readText(Charsets.UTF_8)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to read existing appliance acks: ${e.javaClass.simpleName}")
                    null
                }
                if (existingText != null) {
                    current.putAll(fromJson(existingText))
                }
            }
            val prev = current[id]
            if (prev != null && cycleAtMs <= prev) {
                return@synchronized true
            }
            current[id] = cycleAtMs
            val trimmed = if (current.size > MAX_ENTRIES) {
                current.entries
                    .sortedByDescending { it.value }
                    .take(MAX_ENTRIES)
                    .associateTo(LinkedHashMap()) { it.key to it.value }
            } else {
                current
            }
            saveLocked(file, trimmed)
        }
    }

    private fun saveLocked(file: File, acks: Map<String, Long>): Boolean = try {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(toJson(acks), Charsets.UTF_8)
        if (file.exists() && !file.delete()) {
            Log.w(TAG, "Failed to replace appliance acks file")
            false
        } else if (!tmp.renameTo(file)) {
            Log.w(TAG, "Failed to rename appliance acks temp file")
            false
        } else {
            true
        }
    } catch (e: Exception) {
        Log.w(TAG, "Failed to save appliance acks: ${e.javaClass.simpleName}")
        false
    }
}

/** In-process bus notifying a live [HaOverlay] immediately when a "Taken out" action fires. */
object HaApplianceAckBus {
    private val listeners = CopyOnWriteArrayList<(HaApplianceActionPayload) -> Unit>()

    fun register(listener: (HaApplianceActionPayload) -> Unit) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun unregister(listener: (HaApplianceActionPayload) -> Unit) {
        listeners.remove(listener)
    }

    fun notify(payload: HaApplianceActionPayload) {
        for (l in listeners) {
            l(payload)
        }
    }
}

/**
 * Private (non-exported) BroadcastReceiver handling the "Taken out" action button on appliance
 * finished and reminder notifications. Persists the cycle acknowledgement off the main thread,
 * cancels only that appliance's notifications, and notifies any live [HaOverlay] to remove its card.
 */
class HaApplianceActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) {
            Log.w(TAG, "Ignoring null appliance action intent")
            return
        }
        val payload = parsePayload(
            action = intent.action,
            entityId = intent.getStringExtra(EXTRA_ENTITY_ID),
            label = intent.getStringExtra(EXTRA_LABEL),
            cycleAtMs = intent.getLongExtra(EXTRA_CYCLE_AT_MS, 0L),
        )
        if (payload == null) {
            Log.w(TAG, "Ignoring invalid appliance action broadcast")
            return
        }
        val appCtx = context.applicationContext
        val pending = goAsync()
        io.execute {
            try {
                val ackFile = HaApplianceAckStore.file(appCtx)
                if (!HaApplianceAckStore.record(ackFile, payload.entityId, payload.cycleAtMs)) {
                    Log.w(TAG, "Failed to persist appliance taken-out acknowledgement")
                }
                if (payload.label.isNotEmpty()) {
                    HaNotifier.cancelApplianceNotifications(appCtx, payload.label)
                }
                HaApplianceAckBus.notify(payload)
            } catch (e: Exception) {
                Log.w(TAG, "Error handling appliance action: ${e.javaClass.simpleName}")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "HaApplianceAction"
        const val ACTION_TAKEN_OUT = "io.github.muserooms.ha.ACTION_APPLIANCE_TAKEN_OUT"
        const val EXTRA_ENTITY_ID = "io.github.muserooms.ha.EXTRA_APPLIANCE_ENTITY_ID"
        const val EXTRA_LABEL = "io.github.muserooms.ha.EXTRA_APPLIANCE_LABEL"
        const val EXTRA_CYCLE_AT_MS = "io.github.muserooms.ha.EXTRA_APPLIANCE_CYCLE_AT_MS"

        private const val REQ_CODE_BASE = 40_000
        private const val REQ_CODE_SPAN = 9_999

        private val io = Executors.newSingleThreadExecutor()

        /** Pure validation of broadcast action & extras. Rejects unknown actions or incomplete data. */
        fun parsePayload(
            action: String?,
            entityId: String?,
            label: String?,
            cycleAtMs: Long,
        ): HaApplianceActionPayload? {
            if (action != ACTION_TAKEN_OUT) return null
            val id = entityId?.trim().orEmpty()
            val dot = id.indexOf('.')
            if (dot <= 0 || dot >= id.length - 1 || id.any { it.isWhitespace() }) return null
            if (cycleAtMs <= 0L) return null
            return HaApplianceActionPayload(
                entityId = id,
                label = label?.trim().orEmpty(),
                cycleAtMs = cycleAtMs,
            )
        }

        /** Distinct data URI per appliance so PendingIntents for different appliances never collide. */
        fun dataUriString(entityId: String): String =
            "muserooms-ha://appliance-ack/${entityId.trim().lowercase(Locale.US)}"

        fun requestCodeFor(entityId: String): Int {
            var h = 0x811C9DC5.toInt()
            for (ch in entityId.trim().lowercase(Locale.US)) {
                h = h xor ch.code
                h *= 0x01000193
            }
            return REQ_CODE_BASE + ((h and 0x7FFFFFFF) % REQ_CODE_SPAN)
        }

        fun buildIntent(
            context: Context,
            entityId: String,
            label: String,
            cycleAtMs: Long,
        ): Intent = Intent(context, HaApplianceActionReceiver::class.java).apply {
            action = ACTION_TAKEN_OUT
            data = Uri.parse(dataUriString(entityId))
            putExtra(EXTRA_ENTITY_ID, entityId.trim())
            putExtra(EXTRA_LABEL, label.trim())
            putExtra(EXTRA_CYCLE_AT_MS, cycleAtMs)
        }

        fun buildPendingIntent(
            context: Context,
            entityId: String,
            label: String,
            cycleAtMs: Long,
        ): PendingIntent = PendingIntent.getBroadcast(
            context,
            requestCodeFor(entityId),
            buildIntent(context, entityId, label, cycleAtMs),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
