package io.github.muserooms.ha

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Snapshot of Home Assistant entity states saved for offline startup. */
data class HaCachedStates(
    val savedAtMs: Long,
    val states: List<HaEntity>,
)

/** Persistence and freshness helpers for the offline HA entity state cache. */
object HaStateCache {
    const val RELATIVE_PATH = "ha/state-cache.json"
    const val VERSION = 1

    fun serialize(states: List<HaEntity>, savedAtMs: Long): String {
        val arr = JSONArray()
        for (e in states) {
            val obj = JSONObject()
                .put("entity_id", e.entityId)
                .put("state", e.state)
                .put("name", e.name)
                .put("unit", e.unit)
                .put("device_class", e.deviceClass)
            if (e.lastChangedMillis != null) {
                obj.put("last_changed_ms", e.lastChangedMillis)
            }
            arr.put(obj)
        }
        return JSONObject()
            .put("version", VERSION)
            .put("saved_at_ms", savedAtMs)
            .put("states", arr)
            .toString()
    }

    fun deserialize(text: String): HaCachedStates? {
        val root = try {
            JSONObject(text.removePrefix("\uFEFF"))
        } catch (_: Exception) {
            return null
        }
        if (root.optInt("version", -1) != VERSION) return null
        val savedAtNum = root.opt("saved_at_ms") as? Number ?: return null
        val arr = root.optJSONArray("states") ?: return null
        val states = ArrayList<HaEntity>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("entity_id").trim()
            if (id.isEmpty()) continue
            val lastChanged = if (o.has("last_changed_ms") && !o.isNull("last_changed_ms")) {
                (o.opt("last_changed_ms") as? Number)?.toLong()
            } else {
                null
            }
            states += HaEntity(
                entityId = id,
                state = o.optString("state"),
                name = o.optString("name").ifEmpty { id.substringAfter('.') },
                unit = o.optString("unit"),
                deviceClass = o.optString("device_class"),
                lastChangedMillis = lastChanged,
            )
        }
        return HaCachedStates(savedAtMs = savedAtNum.toLong(), states = states)
    }

    fun load(file: File): HaCachedStates? {
        if (!file.isFile) return null
        val text = try {
            file.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            return null
        }
        return deserialize(text)
    }

    fun save(file: File, states: List<HaEntity>, savedAtMs: Long): Boolean = try {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(serialize(states, savedAtMs), Charsets.UTF_8)
        if (file.exists() && !file.delete()) false else tmp.renameTo(file)
    } catch (_: Exception) {
        false
    }

    fun ageLabel(nowMs: Long, savedAtMs: Long, chinese: Boolean): String {
        val diffMs = (nowMs - savedAtMs).coerceAtLeast(0L)
        val minutes = diffMs / 60_000L
        val hours = minutes / 60L
        val days = hours / 24L
        return when {
            minutes < 1L -> if (chinese) "剛剛" else "just now"
            hours < 1L -> if (chinese) "$minutes 分鐘前" else "$minutes min ago"
            days < 1L -> if (chinese) "$hours 小時前" else "$hours h ago"
            else -> if (chinese) "$days 天前" else "$days d ago"
        }
    }

    fun shouldSave(lastSavedAtMs: Long, nowMs: Long, minIntervalMs: Long = 60_000L): Boolean {
        if (lastSavedAtMs <= 0L) return true
        return (nowMs - lastSavedAtMs) >= minIntervalMs
    }
}
