package io.github.muserooms.ha

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Validation failure kind when importing a dashboard.json file. */
enum class HaImportError {
    NONE,
    EMPTY,
    TOO_LARGE,
    INVALID_JSON,
    NOT_OBJECT,
    INVALID_SCHEMA,
    UNKNOWN_CONFIG,
}

/** Result of validating and sanitizing a candidate dashboard.json import. */
data class HaConfigImportResult(
    val ok: Boolean,
    val error: HaImportError = HaImportError.NONE,
    val detail: String = "",
    val config: HaDashboardConfig = HaDashboardConfig.EMPTY,
    val sanitizedJson: String = "",
    val strippedSecretKeys: List<String> = emptyList(),
)

/**
 * Pure import/export helper for dashboard.json.
 * - Export always produces clean, formatted JSON and strips any token/secret keys; it never reads
 *   or includes the HA access token from SharedPreferences.
 * - Import validates JSON syntax, size, and dashboard schema before writing to private storage.
 */
object HaConfigTransfer {
    const val MAX_IMPORT_BYTES = 256 * 1024
    const val EXPORT_FILENAME = "dashboard.json"

    private val KNOWN_TOP_KEYS = setOf(
        "buttons",
        "appliances",
        "state_labels",
        "idle_states",
        "all_idle_label",
        "exclude_sensors",
        "group_climate_by_room",
        "max_climate_rooms",
        "clock_scale",
        "burn_in_shift",
        "announce_on_finish",
        "announce_states",
        "quiet_hours",
        "battery_guard",
        "night_mode",
        "room_order",
        "room_aliases",
        "climate_sensors",
        "realtime",
        "offline_cache",
        "trends",
        "daily_summary",
        "theme",
        "language",
        "appliance_notify",
        "appliance_reminder_minutes",
        "text_scale",
        "night_theme",
        "power_save",
        "watchdog",
        "memory_guard",
        "widget",
        "lock_screen_shortcuts",
    )

    private val SECRET_KEY_PARTS = listOf(
        "token",
        "authorization",
        "bearer",
        "password",
        "secret",
        "api_key",
        "apikey",
    )

    fun isSecretKey(key: String): Boolean {
        val k = key.trim().lowercase()
        return SECRET_KEY_PARTS.any { k.contains(it) }
    }

    /** Recursively removes any secret/token-like keys from [obj]. Returns removed key paths. */
    fun stripSecrets(obj: JSONObject, prefix: String = ""): List<String> {
        val removed = mutableListOf<String>()
        val keys = obj.keys().asSequence().toList()
        for (k in keys) {
            val path = if (prefix.isEmpty()) k else "$prefix.$k"
            if (isSecretKey(k)) {
                obj.remove(k)
                removed += path
                continue
            }
            val v = obj.opt(k)
            when (v) {
                is JSONObject -> removed += stripSecrets(v, path)
                is JSONArray -> stripSecretsInArray(v, path, removed)
            }
        }
        return removed
    }

    private fun stripSecretsInArray(arr: JSONArray, prefix: String, removed: MutableList<String>) {
        for (i in 0 until arr.length()) {
            val v = arr.opt(i)
            val path = "$prefix[$i]"
            when (v) {
                is JSONObject -> removed += stripSecrets(v, path)
                is JSONArray -> stripSecretsInArray(v, path, removed)
            }
        }
    }

    /** Serializes [config] into a JSONObject, optionally merging onto [existingRaw], without secrets. */
    fun toJsonObject(config: HaDashboardConfig, existingRaw: String? = null): JSONObject {
        val root = if (!existingRaw.isNullOrBlank()) {
            try { JSONObject(existingRaw.removePrefix("\uFEFF")) } catch (_: Exception) { JSONObject() }
        } else JSONObject()
        root.put("buttons", JSONArray().apply {
            for (b in config.buttons) put(JSONObject().apply {
                put("label", b.label)
                put("entity_id", b.entityId)
                if (b.action != "auto") put("action", b.action)
                if (b.spoken.isNotEmpty()) put("spoken", b.spoken)
                if (b.spokenOff.isNotEmpty()) put("spoken_off", b.spokenOff)
                if (b.stateEntity.isNotEmpty()) put("state_entity", b.stateEntity)
                if (b.confirm != null) put("confirm", b.confirm)
            })
        })
        root.put("appliances", JSONArray().apply {
            for (a in config.appliances) put(JSONObject().apply {
                put("entity_id", a.entityId)
                put("label", a.label)
                put("hide_when_idle", a.hideWhenIdle)
            })
        })
        root.put("state_labels", JSONObject().apply { for ((k, v) in config.stateLabels) put(k, v) })
        root.put("idle_states", JSONArray(config.idleStates.toList()))
        root.put("all_idle_label", config.allIdleLabel)
        root.put("exclude_sensors", JSONArray(config.excludeSensors))
        root.put("group_climate_by_room", config.groupClimateByRoom)
        root.put("max_climate_rooms", config.maxClimateRooms)
        root.put("clock_scale", Math.round(config.clockScale * 1000.0) / 1000.0)
        root.put("burn_in_shift", config.burnInShift)
        root.put("announce_on_finish", config.announceOnFinish)
        root.put("announce_states", JSONArray(config.announceStates.toList()))
        if (config.quietHours.isNotBlank()) root.put("quiet_hours", config.quietHours) else root.remove("quiet_hours")
        if (config.roomOrder.isNotEmpty()) root.put("room_order", JSONArray(config.roomOrder)) else root.remove("room_order")
        if (config.roomAliases.isNotEmpty()) {
            root.put("room_aliases", JSONObject().apply { for ((k, v) in config.roomAliases) put(k, v) })
        } else {
            root.remove("room_aliases")
        }
        if (config.climateSensors.isNotEmpty()) root.put("climate_sensors", JSONArray(config.climateSensors)) else root.remove("climate_sensors")
        root.put("realtime", if (config.realtime.trim().equals("off", ignoreCase = true)) "off" else HaDashboardConfig.DEFAULT_REALTIME)
        root.put("offline_cache", config.offlineCache)
        root.put("trends", config.trends)
        root.put("theme", HaTheme.normalize(config.theme))
        root.put("language", HaLocale.normalizeConfig(config.language))
        root.put("appliance_notify", config.applianceNotify)
        root.put(
            "appliance_reminder_minutes",
            config.applianceReminderMinutes.coerceIn(HaApplianceReminder.MIN_MINUTES, HaApplianceReminder.MAX_MINUTES),
        )
        root.put("text_scale", HaTheme.normalizeTextScale(config.textScale))
        root.put("night_theme", HaTheme.normalizeNightTheme(config.nightTheme))
        val ps = config.powerSave
        if (ps != HaPowerSaveConfig() || root.has("power_save")) {
            root.put(
                "power_save",
                JSONObject()
                    .put("enabled", ps.enabled)
                    .put("idle_minutes", ps.idleMinutes.coerceIn(HaPowerSave.MIN_IDLE_MINUTES, HaPowerSave.MAX_IDLE_MINUTES))
                    .put("brightness", Math.round(ps.brightness.coerceIn(HaPowerSave.MIN_BRIGHTNESS, HaPowerSave.MAX_BRIGHTNESS) * 1000.0) / 1000.0),
            )
        } else {
            root.remove("power_save")
        }
        val ds = config.dailySummary
        if (ds != HaDailySummaryConfig() || root.has("daily_summary")) {
            root.put(
                "daily_summary",
                JSONObject()
                    .put("enabled", ds.enabled)
                    .put("time", HaDailySummaryConfig.normalizeTime(ds.time))
                    .put("speak", ds.speak),
            )
        } else {
            root.remove("daily_summary")
        }
        val bg = config.batteryGuard
        if (bg.enabled || bg.batteryEntity.isNotEmpty() || bg.plugEntity.isNotEmpty() || bg.announce || root.has("battery_guard")) {
            val bgObj = root.optJSONObject("battery_guard") ?: JSONObject()
            bgObj.put("enabled", bg.enabled)
            bgObj.put("battery_entity", bg.batteryEntity)
            bgObj.put("plug_entity", bg.plugEntity)
            bgObj.put("low", bg.low)
            bgObj.put("high", bg.high)
            if (bg.announce) bgObj.put("announce", true) else bgObj.remove("announce")
            root.put("battery_guard", bgObj)
        }
        val nm = config.nightMode
        if (nm != HaNightModeConfig()) {
            val nmObj = JSONObject().apply {
                put("enabled", nm.enabled)
                put("dim_alpha", Math.round(nm.dimAlpha * 1000.0) / 1000.0)
                put("hide_ha_strip", nm.hideHaStrip)
                if (nm.brightness != null) {
                    put("brightness", Math.round(nm.brightness * 1000.0) / 1000.0)
                }
            }
            root.put("night_mode", nmObj)
        } else {
            root.remove("night_mode")
        }
        val wd = config.watchdog
        if (wd != HaWatchdogConfig() || root.has("watchdog")) {
            root.put(
                "watchdog",
                JSONObject()
                    .put("enabled", wd.enabled)
                    .put("silent_minutes", wd.silentMinutes.coerceIn(HaWatchdog.MIN_SILENT_MINUTES, HaWatchdog.MAX_SILENT_MINUTES)),
            )
        } else {
            root.remove("watchdog")
        }
        val mg = config.memoryGuard
        if (mg != HaMemoryGuardConfig() || root.has("memory_guard")) {
            root.put(
                "memory_guard",
                JSONObject()
                    .put("enabled", mg.enabled)
                    .put("max_entities", mg.maxEntities.coerceIn(HaMemoryGuard.MIN_MAX_ENTITIES, HaMemoryGuard.MAX_MAX_ENTITIES))
                    .put("max_history_entities", mg.maxHistoryEntities.coerceIn(HaMemoryGuard.MIN_MAX_HISTORY_ENTITIES, HaMemoryGuard.MAX_MAX_HISTORY_ENTITIES)),
            )
        } else {
            root.remove("memory_guard")
        }
        val wg = config.widget
        if (wg != HaWidgetConfig() || root.has("widget")) {
            root.put(
                "widget",
                JSONObject()
                    .put("enabled", wg.enabled)
                    .put("privacy", wg.privacy)
                    .put("follow_display", wg.followDisplay),
            )
        } else {
            root.remove("widget")
        }
        root.put("lock_screen_shortcuts", config.lockScreenShortcuts)
        stripSecrets(root)
        return root
    }

    /** Produces formatted dashboard.json text for export. Never includes any token or secret key. */
    fun exportJson(config: HaDashboardConfig, existingRaw: String? = null): String =
        toJsonObject(config, existingRaw).toString(2) + "\n"

    /** Exports directly from an on-disk dashboard.json (or defaults when missing), stripping secrets. */
    fun exportFromFile(file: File): String {
        val raw = if (file.isFile) runCatching { file.readText(Charsets.UTF_8) }.getOrNull() else null
        val cfg = if (raw != null) HaDashboardConfig.parse(raw) else HaDashboardConfig.EMPTY
        return exportJson(cfg, raw)
    }

    private fun isValidEntityId(id: String): Boolean {
        val dot = id.indexOf('.')
        return dot > 0 && dot < id.length - 1 && !id.any { it.isWhitespace() }
    }

    /** Validates candidate dashboard.json text and returns a sanitized copy ready to save. */
    fun validateAndSanitize(raw: String?): HaConfigImportResult {
        if (raw == null || raw.isBlank()) {
            return HaConfigImportResult(ok = false, error = HaImportError.EMPTY)
        }
        val bytes = raw.toByteArray(Charsets.UTF_8).size
        if (bytes > MAX_IMPORT_BYTES) {
            return HaConfigImportResult(ok = false, error = HaImportError.TOO_LARGE, detail = "$bytes bytes")
        }
        val cleaned = raw.removePrefix("\uFEFF").trim()
        if (cleaned.startsWith("[")) {
            val isArray = runCatching { JSONArray(cleaned) }.isSuccess
            return HaConfigImportResult(
                ok = false,
                error = if (isArray) HaImportError.NOT_OBJECT else HaImportError.INVALID_JSON,
                detail = if (isArray) "JSON array" else "malformed JSON",
            )
        }
        val root = try {
            JSONObject(cleaned)
        } catch (e: Exception) {
            return HaConfigImportResult(
                ok = false,
                error = HaImportError.INVALID_JSON,
                detail = e.message.orEmpty().take(120),
            )
        }

        val stripped = stripSecrets(root)

        val keys = root.keys().asSequence().toSet()
        if (keys.isNotEmpty() && keys.none { it in KNOWN_TOP_KEYS }) {
            return HaConfigImportResult(
                ok = false,
                error = HaImportError.UNKNOWN_CONFIG,
                detail = keys.take(4).joinToString(", "),
            )
        }

        schemaError(root)?.let { detail ->
            return HaConfigImportResult(
                ok = false,
                error = HaImportError.INVALID_SCHEMA,
                detail = detail,
            )
        }

        val sanitized = root.toString(2) + "\n"
        val cfg = HaDashboardConfig.parse(sanitized)
        return HaConfigImportResult(
            ok = true,
            error = HaImportError.NONE,
            config = cfg,
            sanitizedJson = sanitized,
            strippedSecretKeys = stripped,
        )
    }

    private fun schemaError(root: JSONObject): String? {
        if (root.has("buttons")) {
            val arr = root.optJSONArray("buttons") ?: return "buttons must be an array"
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: return "buttons[$i] must be an object"
                val label = (o.opt("label") as? String)?.trim().orEmpty()
                val entity = (o.opt("entity_id") as? String)?.trim().orEmpty()
                if (label.isEmpty()) return "buttons[$i].label is required"
                if (!isValidEntityId(entity)) return "buttons[$i].entity_id is invalid"
                if (o.has("state_entity")) {
                    val se = o.opt("state_entity")
                    if (se !is String) return "buttons[$i].state_entity must be a string"
                    val trimmed = se.trim()
                    if (trimmed.isNotEmpty() && !isValidEntityId(trimmed)) {
                        return "buttons[$i].state_entity is invalid"
                    }
                }
                if (o.has("confirm") && o.opt("confirm") !is Boolean) {
                    return "buttons[$i].confirm must be a boolean"
                }
            }
        }
        if (root.has("appliances")) {
            val arr = root.optJSONArray("appliances") ?: return "appliances must be an array"
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: return "appliances[$i] must be an object"
                val entity = (o.opt("entity_id") as? String)?.trim().orEmpty()
                if (!isValidEntityId(entity)) return "appliances[$i].entity_id is invalid"
            }
        }
        if (root.has("state_labels") && root.optJSONObject("state_labels") == null) {
            return "state_labels must be an object"
        }
        for (k in listOf("idle_states", "exclude_sensors", "announce_states")) {
            if (root.has(k) && root.optJSONArray(k) == null) return "$k must be an array"
        }
        if (root.has("clock_scale") && root.opt("clock_scale") !is Number) {
            return "clock_scale must be a number"
        }
        if (root.has("max_climate_rooms")) {
            val n = root.opt("max_climate_rooms") as? Number ?: return "max_climate_rooms must be a number"
            if (n.toInt() < 0) return "max_climate_rooms must be >= 0"
        }
        if (root.has("battery_guard")) {
            val bg = root.optJSONObject("battery_guard") ?: return "battery_guard must be an object"
            val lowVal = if (bg.has("low")) (bg.opt("low") as? Number)?.toInt() ?: return "battery_guard.low must be a number" else 35
            val highVal = if (bg.has("high")) (bg.opt("high") as? Number)?.toInt() ?: return "battery_guard.high must be a number" else 80
            if (lowVal !in 1..99 || highVal !in 1..100 || lowVal >= highVal) {
                return "battery_guard requires 1 <= low < high <= 100"
            }
            if (bg.has("announce") && bg.opt("announce") !is Boolean) {
                return "battery_guard.announce must be a boolean"
            }
        }
        if (root.has("night_mode")) {
            val nm = root.optJSONObject("night_mode") ?: return "night_mode must be an object"
            if (nm.has("enabled") && nm.opt("enabled") !is Boolean) {
                return "night_mode.enabled must be a boolean"
            }
            if (nm.has("hide_ha_strip") && nm.opt("hide_ha_strip") !is Boolean) {
                return "night_mode.hide_ha_strip must be a boolean"
            }
            if (nm.has("dim_alpha")) {
                val n = nm.opt("dim_alpha") as? Number ?: return "night_mode.dim_alpha must be a number"
                val d = n.toDouble()
                if (d.isNaN() || d < 0.0 || d > 1.0) return "night_mode.dim_alpha must be between 0 and 1"
            }
            if (nm.has("brightness") && !nm.isNull("brightness")) {
                val n = nm.opt("brightness") as? Number ?: return "night_mode.brightness must be a number"
                val d = n.toDouble()
                if (d.isNaN() || d < 0.0 || d > 1.0) return "night_mode.brightness must be between 0 and 1"
            }
        }
        if (root.has("room_order")) {
            val arr = root.optJSONArray("room_order") ?: return "room_order must be an array of strings"
            for (i in 0 until arr.length()) {
                if (arr.opt(i) !is String) return "room_order[$i] must be a string"
            }
        }
        if (root.has("room_aliases")) {
            val obj = root.optJSONObject("room_aliases") ?: return "room_aliases must be an object"
            for (k in obj.keys()) {
                if (obj.opt(k) !is String) return "room_aliases.$k must be a string"
            }
        }
        if (root.has("climate_sensors")) {
            val arr = root.optJSONArray("climate_sensors") ?: return "climate_sensors must be an array of strings"
            for (i in 0 until arr.length()) {
                if (arr.opt(i) !is String) return "climate_sensors[$i] must be a string"
            }
        }
        if (root.has("realtime") && root.opt("realtime") !is String) {
            return "realtime must be a string"
        }
        if (root.has("offline_cache") && root.opt("offline_cache") !is Boolean) {
            return "offline_cache must be a boolean"
        }
        if (root.has("trends") && root.opt("trends") !is Boolean) {
            return "trends must be a boolean"
        }
        if (root.has("theme") && root.opt("theme") !is String) {
            return "theme must be a string"
        }
        if (root.has("language") && root.opt("language") !is String) {
            return "language must be a string"
        }
        if (root.has("appliance_notify") && root.opt("appliance_notify") !is Boolean) {
            return "appliance_notify must be a boolean"
        }
        if (root.has("appliance_reminder_minutes")) {
            val n = root.opt("appliance_reminder_minutes") as? Number
                ?: return "appliance_reminder_minutes must be a number"
            if (n.toInt() !in HaApplianceReminder.MIN_MINUTES..HaApplianceReminder.MAX_MINUTES) {
                return "appliance_reminder_minutes must be between 0 and 240"
            }
        }
        if (root.has("text_scale") && root.opt("text_scale") !is String) {
            return "text_scale must be a string"
        }
        if (root.has("night_theme") && root.opt("night_theme") !is String) {
            return "night_theme must be a string"
        }
        if (root.has("power_save")) {
            val ps = root.optJSONObject("power_save") ?: return "power_save must be an object"
            if (ps.has("enabled") && ps.opt("enabled") !is Boolean) {
                return "power_save.enabled must be a boolean"
            }
            if (ps.has("idle_minutes")) {
                val n = ps.opt("idle_minutes") as? Number ?: return "power_save.idle_minutes must be a number"
                if (n.toInt() !in HaPowerSave.MIN_IDLE_MINUTES..HaPowerSave.MAX_IDLE_MINUTES) {
                    return "power_save.idle_minutes must be between 1 and 120"
                }
            }
            if (ps.has("brightness")) {
                val n = ps.opt("brightness") as? Number ?: return "power_save.brightness must be a number"
                val d = n.toDouble()
                if (d.isNaN() || d < HaPowerSave.MIN_BRIGHTNESS.toDouble() || d > HaPowerSave.MAX_BRIGHTNESS.toDouble()) {
                    return "power_save.brightness must be between 0.02 and 1.0"
                }
            }
        }
        if (root.has("daily_summary")) {
            val ds = root.optJSONObject("daily_summary") ?: return "daily_summary must be an object"
            if (ds.has("enabled") && ds.opt("enabled") !is Boolean) {
                return "daily_summary.enabled must be a boolean"
            }
            if (ds.has("speak") && ds.opt("speak") !is Boolean) {
                return "daily_summary.speak must be a boolean"
            }
            if (ds.has("time") && ds.opt("time") !is String) {
                return "daily_summary.time must be a string"
            }
        }
        if (root.has("watchdog")) {
            val wd = root.optJSONObject("watchdog") ?: return "watchdog must be an object"
            if (wd.has("enabled") && wd.opt("enabled") !is Boolean) {
                return "watchdog.enabled must be a boolean"
            }
            if (wd.has("silent_minutes")) {
                val n = wd.opt("silent_minutes") as? Number ?: return "watchdog.silent_minutes must be a number"
                if (n.toInt() !in HaWatchdog.MIN_SILENT_MINUTES..HaWatchdog.MAX_SILENT_MINUTES) {
                    return "watchdog.silent_minutes must be between 2 and 240"
                }
            }
        }
        if (root.has("memory_guard")) {
            val mg = root.optJSONObject("memory_guard") ?: return "memory_guard must be an object"
            if (mg.has("enabled") && mg.opt("enabled") !is Boolean) {
                return "memory_guard.enabled must be a boolean"
            }
            if (mg.has("max_entities")) {
                val n = mg.opt("max_entities") as? Number ?: return "memory_guard.max_entities must be a number"
                if (n.toInt() !in HaMemoryGuard.MIN_MAX_ENTITIES..HaMemoryGuard.MAX_MAX_ENTITIES) {
                    return "memory_guard.max_entities must be between 100 and 5000"
                }
            }
            if (mg.has("max_history_entities")) {
                val n = mg.opt("max_history_entities") as? Number
                    ?: return "memory_guard.max_history_entities must be a number"
                if (n.toInt() !in HaMemoryGuard.MIN_MAX_HISTORY_ENTITIES..HaMemoryGuard.MAX_MAX_HISTORY_ENTITIES) {
                    return "memory_guard.max_history_entities must be between 8 and 512"
                }
            }
        }
        if (root.has("widget")) {
            val wg = root.optJSONObject("widget") ?: return "widget must be an object"
            if (wg.has("enabled") && wg.opt("enabled") !is Boolean) {
                return "widget.enabled must be a boolean"
            }
            if (wg.has("privacy") && wg.opt("privacy") !is Boolean) {
                return "widget.privacy must be a boolean"
            }
            if (wg.has("follow_display") && wg.opt("follow_display") !is Boolean) {
                return "widget.follow_display must be a boolean"
            }
        }
        if (root.has("lock_screen_shortcuts") && root.opt("lock_screen_shortcuts") !is Boolean) {
            return "lock_screen_shortcuts must be a boolean"
        }
        return null
    }

    /** Atomically writes validated dashboard JSON to [file] using a temporary sibling file. */
    fun writeImported(file: File, sanitizedJson: String): Boolean = try {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(sanitizedJson, Charsets.UTF_8)
        if (file.exists() && !file.delete()) false else tmp.renameTo(file)
    } catch (_: Exception) {
        false
    }
}
