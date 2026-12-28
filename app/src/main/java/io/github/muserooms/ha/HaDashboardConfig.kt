package io.github.muserooms.ha

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One button of the HA panel, as written in dashboard.json. */
data class HaButton(
    val label: String,
    val entityId: String,
    /** auto | turn_on | turn_off | toggle | open | close */
    val action: String = "auto",
    /** Said on success (or when the entity ends up on / open). */
    val spoken: String = "",
    /** Said instead of [spoken] when a toggle ends up off / closed. */
    val spokenOff: String = "",
) {
    val domain: String get() = entityId.substringBefore('.', "")
}

/** One appliance status sensor shown in the status strip. */
data class HaAppliance(val entityId: String, val label: String, val hideWhenIdle: Boolean = false)

/** The external dashboard description: files/ha/dashboard.json in the app's private storage. */
data class HaDashboardConfig(
    val buttons: List<HaButton> = emptyList(),
    val appliances: List<HaAppliance> = emptyList(),
    /** Lowercase raw state -> display label. */
    val stateLabels: Map<String, String> = emptyMap(),
    val idleStates: Set<String> = DEFAULT_IDLE_STATES,
    val allIdleLabel: String = "",
    val excludeSensors: List<String> = DEFAULT_EXCLUDE_SENSORS,
    val groupClimateByRoom: Boolean = true,
    val maxClimateRooms: Int = 6,
) {
    companion object {
        const val RELATIVE_PATH = "ha/dashboard.json"
        val DEFAULT_IDLE_STATES: Set<String> = linkedSetOf("power_off", "off", "idle", "standby", "none")
        val DEFAULT_EXCLUDE_SENSORS: List<String> = listOf("battery", "thermal", "cpu", "soc", "電池")
        private val ACTIONS = setOf("auto", "turn_on", "turn_off", "toggle", "open", "close")

        /** Empty, generic configuration used when the file is missing or unreadable. */
        val EMPTY = HaDashboardConfig()

        fun file(context: Context): File = File(context.filesDir, RELATIVE_PATH)

        /** Loads the file; missing, unreadable or invalid JSON gives [EMPTY]. */
        fun load(file: File): HaDashboardConfig {
            if (!file.isFile) return EMPTY
            val text = try { file.readText(Charsets.UTF_8) } catch (e: Exception) { return EMPTY }
            return parse(text)
        }

        fun load(context: Context): HaDashboardConfig = load(file(context))

        /** Parses dashboard JSON text; invalid JSON gives [EMPTY]. Bad entries are skipped. */
        fun parse(text: String): HaDashboardConfig {
            val root = try { JSONObject(text.removePrefix("\uFEFF")) } catch (e: Exception) { return EMPTY }
            val buttons = mutableListOf<HaButton>()
            root.optJSONArray("buttons")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("entity_id").trim()
                    if (!id.contains('.')) continue
                    val label = o.optString("label").trim().ifEmpty { id.substringAfter('.') }
                    val action = o.optString("action", "auto").trim().lowercase().let { if (it in ACTIONS) it else "auto" }
                    buttons += HaButton(label, id, action, o.optString("spoken").trim(), o.optString("spoken_off").trim())
                }
            }
            val appliances = mutableListOf<HaAppliance>()
            root.optJSONArray("appliances")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("entity_id").trim()
                    if (id.isEmpty()) continue
                    appliances += HaAppliance(id, o.optString("label").trim().ifEmpty { id.substringAfter('.') },
                        o.optBoolean("hide_when_idle", false))
                }
            }
            val labels = LinkedHashMap<String, String>()
            root.optJSONObject("state_labels")?.let { o ->
                for (k in o.keys()) {
                    val v = o.opt(k)
                    if (v is String) labels[k.trim().lowercase()] = v
                }
            }
            val idle = stringList(root.optJSONArray("idle_states"))?.map { it.lowercase() }?.toSet() ?: DEFAULT_IDLE_STATES
            val exclude = stringList(root.optJSONArray("exclude_sensors")) ?: DEFAULT_EXCLUDE_SENSORS
            return HaDashboardConfig(
                buttons = buttons,
                appliances = appliances,
                stateLabels = labels,
                idleStates = idle,
                allIdleLabel = root.optString("all_idle_label").trim(),
                excludeSensors = exclude.map { it.lowercase() }.filter { it.isNotEmpty() },
                groupClimateByRoom = root.optBoolean("group_climate_by_room", true),
                maxClimateRooms = root.optInt("max_climate_rooms", 6).coerceIn(0, 50),
            )
        }

        private fun stringList(arr: JSONArray?): List<String>? {
            if (arr == null) return null
            return (0 until arr.length()).mapNotNull { i -> (arr.opt(i) as? String)?.trim() }
        }
    }
}

/**
 * In-process link between AdminCommandReceiver (ACTION_RELOAD_HA_DASHBOARD) and the running screen.
 * The screen registers while it exists; otherwise the next onResume re-reads the file anyway.
 */
object HaDashboardReload {
    @Volatile private var listener: (() -> Unit)? = null
    @Volatile var pending = false
        private set

    fun register(l: () -> Unit) { listener = l }
    fun unregister(l: () -> Unit) { if (listener === l) listener = null }

    /** Returns true when a live screen was asked to reload. */
    fun request(): Boolean {
        pending = true
        val l = listener ?: return false
        l()
        return true
    }

    fun consumePending(): Boolean {
        val p = pending
        pending = false
        return p
    }
}
