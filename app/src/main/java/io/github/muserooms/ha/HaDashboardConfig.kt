package io.github.muserooms.ha

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One button of the HA panel, as written in dashboard.json. */
data class HaButton(
    val label: String,
    val entityId: String,
    /** auto | turn_on | turn_off | toggle | open | close | lock | unlock | start | return_to_base | dock | pause | stop */
    val action: String = "auto",
    /** Said on success (or when the entity ends up on / open). */
    val spoken: String = "",
    /** Said instead of [spoken] when a toggle ends up off / closed. */
    val spokenOff: String = "",
    /** Optional HA entity ID whose state drives button highlight (e.g. for script/scene buttons). */
    val stateEntity: String = "",
    /** Optional confirmation prompt override before executing; null uses domain default (true for lock). */
    val confirm: Boolean? = null,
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
    /** Standby clock size multiplier, [MIN_CLOCK_SCALE]..[MAX_CLOCK_SCALE]. */
    val clockScale: Float = 1.0f,
    /** Gentle periodic pixel shift of the standby clock and HA strip against burn-in. */
    val burnInShift: Boolean = true,
    /** Speak when a configured appliance finishes. */
    val announceOnFinish: Boolean = true,
    /** Lowercase raw states that count as "finished". */
    val announceStates: Set<String> = DEFAULT_ANNOUNCE_STATES,
    /** Optional "HH:MM-HH:MM" (may wrap past midnight) during which finish announcements stay silent. */
    val quietHours: String = "",
    /** Optional charging protection for the device running this screen (disabled by default). */
    val batteryGuard: HaBatteryGuardConfig = HaBatteryGuardConfig(),
    /** Optional night mode during quiet hours (disabled by default). */
    val nightMode: HaNightModeConfig = HaNightModeConfig(),
    /** Preferred room display order (matched case-insensitively after trim). */
    val roomOrder: List<String> = emptyList(),
    /** Raw room name (case-insensitive) or entity ID -> display room name. */
    val roomAliases: Map<String, String> = emptyMap(),
    /** Optional whitelist of climate sensor entity IDs; empty keeps auto-detection. */
    val climateSensors: List<String> = emptyList(),
    /** Realtime WebSocket mode: "auto" (default) or "off". */
    val realtime: String = DEFAULT_REALTIME,
    /** Whether to persist the last known entity states locally for offline startup. */
    val offlineCache: Boolean = true,
    /** Whether to show climate trend arrows, sparklines, and backfill via HA history API. */
    val trends: Boolean = true,
    /** Optional daily summary card configuration (disabled by default). */
    val dailySummary: HaDailySummaryConfig = HaDailySummaryConfig(),
    /** Panel theme: "auto" (default), "dark", "light", "high_contrast", or "night_amber". */
    val theme: String = DEFAULT_THEME,
    /** HA panel language override: "auto" (default), "en", "zh-TW", or "ja". */
    val language: String = DEFAULT_LANGUAGE,
    /** Send local Android notifications when an appliance finishes (default false for privacy). */
    val applianceNotify: Boolean = false,
    /** Remind if an appliance stays finished for this many minutes (0 = disabled, valid 0..240). */
    val applianceReminderMinutes: Int = 0,
    /** Accessibility text scale: "normal" (1.0), "large" (1.3), or "extra_large" (1.6). */
    val textScale: String = DEFAULT_TEXT_SCALE,
    /** Optional theme override during quiet_hours: "off" (default) or any theme mode. */
    val nightTheme: String = DEFAULT_NIGHT_THEME,
    /** Optional standby power-save overlay and brightness dimming (disabled by default). */
    val powerSave: HaPowerSaveConfig = HaPowerSaveConfig(),
    /** Automatic WebSocket/refresh recovery watchdog (enabled by default). */
    val watchdog: HaWatchdogConfig = HaWatchdogConfig(),
    /** In-memory entity and climate history bounds for older devices (enabled by default). */
    val memoryGuard: HaMemoryGuardConfig = HaMemoryGuardConfig(),
    /** Home screen widget display and privacy settings (enabled with privacy=true by default). */
    val widget: HaWidgetConfig = HaWidgetConfig(),
    /** Ongoing silent lock-screen quick-access notification (disabled by default). */
    val lockScreenShortcuts: Boolean = false,
) {
    /** A copy of this dashboard with [buttons] replaced (used by the in-app button picker). */
    fun withButtons(buttons: List<HaButton>): HaDashboardConfig = copy(buttons = buttons)

    companion object {
        const val RELATIVE_PATH = "ha/dashboard.json"
        val DEFAULT_IDLE_STATES: Set<String> = linkedSetOf("power_off", "off", "idle", "standby", "none")
        val DEFAULT_EXCLUDE_SENSORS: List<String> = listOf("battery", "thermal", "cpu", "soc", "電池")
        const val MIN_CLOCK_SCALE = 0.8f
        const val MAX_CLOCK_SCALE = 1.6f
        const val DEFAULT_REALTIME = "auto"
        const val DEFAULT_THEME = HaTheme.AUTO
        const val DEFAULT_LANGUAGE = HaLocale.AUTO
        const val DEFAULT_TEXT_SCALE = HaTheme.TEXT_SCALE_NORMAL
        const val DEFAULT_NIGHT_THEME = HaTheme.NIGHT_THEME_OFF
        val DEFAULT_ANNOUNCE_STATES: Set<String> = linkedSetOf("finished", "complete", "done")
        val ALLOWED_ACTIONS: Set<String> = linkedSetOf(
            "auto", "turn_on", "turn_off", "toggle",
            "open", "close", "lock", "unlock",
            "start", "return_to_base", "dock", "pause", "stop",
        )
        private val ACTIONS = ALLOWED_ACTIONS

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
                    buttons += HaButton(
                        label = label,
                        entityId = id,
                        action = action,
                        spoken = o.optString("spoken").trim(),
                        spokenOff = o.optString("spoken_off").trim(),
                        stateEntity = o.optString("state_entity").trim(),
                        confirm = o.opt("confirm") as? Boolean,
                    )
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
            val roomOrder = stringList(root.optJSONArray("room_order"))?.filter { it.isNotEmpty() } ?: emptyList()
            val roomAliases = LinkedHashMap<String, String>()
            root.optJSONObject("room_aliases")?.let { o ->
                for (k in o.keys()) {
                    val v = o.opt(k)
                    val key = k.trim().lowercase()
                    if (v is String && key.isNotEmpty() && v.trim().isNotEmpty()) {
                        roomAliases[key] = v.trim()
                    }
                }
            }
            val climateSensors = stringList(root.optJSONArray("climate_sensors"))?.filter { it.isNotEmpty() } ?: emptyList()
            val realtime = if (root.optString("realtime", DEFAULT_REALTIME).trim().equals("off", ignoreCase = true)) {
                "off"
            } else {
                DEFAULT_REALTIME
            }
            val offlineCache = root.optBoolean("offline_cache", true)
            val trends = root.optBoolean("trends", true)
            val dailySummary = parseDailySummary(root.optJSONObject("daily_summary"))
            val theme = HaTheme.normalize(root.optString("theme", DEFAULT_THEME))
            val language = HaLocale.normalizeConfig(root.optString("language", DEFAULT_LANGUAGE))
            val applianceNotify = (root.opt("appliance_notify") as? Boolean) ?: false
            val applianceReminderMinutes = (root.opt("appliance_reminder_minutes") as? Number)
                ?.toInt()
                ?.coerceIn(HaApplianceReminder.MIN_MINUTES, HaApplianceReminder.MAX_MINUTES)
                ?: 0
            val textScale = HaTheme.normalizeTextScale(root.opt("text_scale") as? String)
            val nightTheme = HaTheme.normalizeNightTheme(root.opt("night_theme") as? String)
            val powerSave = parsePowerSave(root.optJSONObject("power_save"))
            val watchdog = parseWatchdog(root.optJSONObject("watchdog"))
            val memoryGuard = parseMemoryGuard(root.optJSONObject("memory_guard"))
            val widget = parseWidget(root.optJSONObject("widget"))
            val lockScreenShortcuts = (root.opt("lock_screen_shortcuts") as? Boolean) ?: false
            return HaDashboardConfig(
                buttons = buttons,
                appliances = appliances,
                stateLabels = labels,
                idleStates = idle,
                allIdleLabel = root.optString("all_idle_label").trim(),
                excludeSensors = exclude.map { it.lowercase() }.filter { it.isNotEmpty() },
                groupClimateByRoom = root.optBoolean("group_climate_by_room", true),
                maxClimateRooms = root.optInt("max_climate_rooms", 6).coerceIn(0, 50),
                clockScale = clampClockScale(root.optDouble("clock_scale", 1.0)),
                burnInShift = root.optBoolean("burn_in_shift", true),
                announceOnFinish = root.optBoolean("announce_on_finish", true),
                announceStates = stringList(root.optJSONArray("announce_states"))
                    ?.map { it.lowercase() }?.filter { it.isNotEmpty() }?.toSet() ?: DEFAULT_ANNOUNCE_STATES,
                quietHours = root.optString("quiet_hours").trim().let { if (HaQuietHours.parse(it) != null) it else "" },
                batteryGuard = parseBatteryGuard(root.optJSONObject("battery_guard")),
                nightMode = parseNightMode(root.optJSONObject("night_mode")),
                roomOrder = roomOrder,
                roomAliases = roomAliases,
                climateSensors = climateSensors,
                realtime = realtime,
                offlineCache = offlineCache,
                trends = trends,
                dailySummary = dailySummary,
                theme = theme,
                language = language,
                applianceNotify = applianceNotify,
                applianceReminderMinutes = applianceReminderMinutes,
                textScale = textScale,
                nightTheme = nightTheme,
                powerSave = powerSave,
                watchdog = watchdog,
                memoryGuard = memoryGuard,
                widget = widget,
                lockScreenShortcuts = lockScreenShortcuts,
            )
        }

        /** Parses the optional "watchdog" object; missing or invalid values fall back to defaults. */
        fun parseWatchdog(o: JSONObject?): HaWatchdogConfig {
            if (o == null) return HaWatchdogConfig()
            val enabled = (o.opt("enabled") as? Boolean) ?: true
            val silentMinutes = (o.opt("silent_minutes") as? Number)
                ?.toInt()
                ?.coerceIn(HaWatchdog.MIN_SILENT_MINUTES, HaWatchdog.MAX_SILENT_MINUTES)
                ?: HaWatchdog.DEFAULT_SILENT_MINUTES
            return HaWatchdogConfig(enabled = enabled, silentMinutes = silentMinutes)
        }

        /** Parses the optional "memory_guard" object; missing or invalid values fall back to defaults. */
        fun parseMemoryGuard(o: JSONObject?): HaMemoryGuardConfig {
            if (o == null) return HaMemoryGuardConfig()
            val enabled = (o.opt("enabled") as? Boolean) ?: true
            val maxEntities = (o.opt("max_entities") as? Number)
                ?.toInt()
                ?.coerceIn(HaMemoryGuard.MIN_MAX_ENTITIES, HaMemoryGuard.MAX_MAX_ENTITIES)
                ?: HaMemoryGuard.DEFAULT_MAX_ENTITIES
            val maxHistoryEntities = (o.opt("max_history_entities") as? Number)
                ?.toInt()
                ?.coerceIn(HaMemoryGuard.MIN_MAX_HISTORY_ENTITIES, HaMemoryGuard.MAX_MAX_HISTORY_ENTITIES)
                ?: HaMemoryGuard.DEFAULT_MAX_HISTORY_ENTITIES
            return HaMemoryGuardConfig(
                enabled = enabled,
                maxEntities = maxEntities,
                maxHistoryEntities = maxHistoryEntities,
            )
        }

        /** Parses the optional "widget" object; missing or invalid values fall back to privacy-first defaults. */
        fun parseWidget(o: JSONObject?): HaWidgetConfig {
            if (o == null) return HaWidgetConfig()
            val enabled = (o.opt("enabled") as? Boolean) ?: true
            val privacy = (o.opt("privacy") as? Boolean) ?: true
            val followDisplay = (o.opt("follow_display") as? Boolean) ?: true
            return HaWidgetConfig(enabled = enabled, privacy = privacy, followDisplay = followDisplay)
        }

        /** Parses the optional "power_save" object; missing or invalid values fall back to defaults. */
        fun parsePowerSave(o: JSONObject?): HaPowerSaveConfig {
            if (o == null) return HaPowerSaveConfig()
            val enabled = (o.opt("enabled") as? Boolean) ?: false
            val idleMinutes = (o.opt("idle_minutes") as? Number)
                ?.toInt()
                ?.coerceIn(HaPowerSave.MIN_IDLE_MINUTES, HaPowerSave.MAX_IDLE_MINUTES)
                ?: HaPowerSave.DEFAULT_IDLE_MINUTES
            val brightness = (o.opt("brightness") as? Number)?.toDouble()
                ?.takeUnless { it.isNaN() }
                ?.toFloat()
                ?.coerceIn(HaPowerSave.MIN_BRIGHTNESS, HaPowerSave.MAX_BRIGHTNESS)
                ?: HaPowerSave.DEFAULT_BRIGHTNESS
            return HaPowerSaveConfig(
                enabled = enabled,
                idleMinutes = idleMinutes,
                brightness = brightness,
            )
        }

        /** Parses the optional "daily_summary" object; missing or invalid values fall back to defaults. */
        fun parseDailySummary(o: JSONObject?): HaDailySummaryConfig {
            if (o == null) return HaDailySummaryConfig()
            return HaDailySummaryConfig(
                enabled = (o.opt("enabled") as? Boolean) ?: false,
                time = HaDailySummaryConfig.normalizeTime(o.opt("time") as? String),
                speak = (o.opt("speak") as? Boolean) ?: false,
            )
        }

        /** Parses the optional "battery_guard" object; missing or invalid values give the disabled default. */
        fun parseBatteryGuard(o: JSONObject?): HaBatteryGuardConfig {
            if (o == null) return HaBatteryGuardConfig()
            val low = o.optInt("low", 35)
            val high = o.optInt("high", 80)
            val sane = low in 1..99 && high in 1..100 && low < high
            return HaBatteryGuardConfig(
                enabled = o.optBoolean("enabled", false),
                batteryEntity = o.optString("battery_entity").trim(),
                plugEntity = o.optString("plug_entity").trim(),
                low = if (sane) low else 35,
                high = if (sane) high else 80,
                announce = o.optBoolean("announce", false),
            )
        }

        /** Parses the optional "night_mode" object; missing or invalid values give the disabled default. */
        fun parseNightMode(o: JSONObject?): HaNightModeConfig {
            if (o == null) return HaNightModeConfig()
            val enabled = (o.opt("enabled") as? Boolean) ?: false
            val hideHaStrip = (o.opt("hide_ha_strip") as? Boolean) ?: false
            val dimAlpha = (o.opt("dim_alpha") as? Number)?.toDouble()
                ?.takeUnless { it.isNaN() }
                ?.toFloat()
                ?.coerceIn(HaNightMode.MIN_DIM_ALPHA, HaNightMode.MAX_DIM_ALPHA)
                ?: HaNightMode.DEFAULT_DIM_ALPHA
            val brightness = if (o.has("brightness") && !o.isNull("brightness")) {
                (o.opt("brightness") as? Number)?.toDouble()
                    ?.takeUnless { it.isNaN() }
                    ?.toFloat()
                    ?.coerceIn(HaNightMode.MIN_BRIGHTNESS, HaNightMode.MAX_BRIGHTNESS)
            } else {
                null
            }
            return HaNightModeConfig(
                enabled = enabled,
                dimAlpha = dimAlpha,
                hideHaStrip = hideHaStrip,
                brightness = brightness,
            )
        }

        /** Keeps the clock scale inside [MIN_CLOCK_SCALE]..[MAX_CLOCK_SCALE]; NaN or missing gives 1. */
        fun clampClockScale(value: Double): Float {
            if (value.isNaN()) return 1.0f
            return value.toFloat().coerceIn(MIN_CLOCK_SCALE, MAX_CLOCK_SCALE)
        }

        /**
         * Writes [config] to files/ha/dashboard.json. Keys already in the file that this class does not
         * manage are kept; managed keys are rewritten. Writes a temp file first, then renames it.
         */
        fun save(context: Context, config: HaDashboardConfig): Boolean = save(file(context), config)

        fun save(file: File, config: HaDashboardConfig): Boolean { return try {
            file.parentFile?.mkdirs()
            val root = if (file.isFile) {
                try { JSONObject(file.readText(Charsets.UTF_8).removePrefix("﻿")) } catch (e: Exception) { JSONObject() }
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
            root.put("realtime", if (config.realtime.trim().equals("off", ignoreCase = true)) "off" else DEFAULT_REALTIME)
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
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(root.toString(2) + "\n", Charsets.UTF_8)
            if (file.exists() && !file.delete()) return false
            tmp.renameTo(file)
        } catch (e: Exception) {
            false
        }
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
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    @Volatile var pending = false
        private set

    fun register(l: () -> Unit) { if (!listeners.contains(l)) listeners.add(l) }
    fun unregister(l: () -> Unit) { listeners.remove(l) }

    /** Returns true when a live screen was asked to reload. */
    fun request(): Boolean {
        pending = true
        if (listeners.isEmpty()) return false
        listeners.forEach { it() }
        return true
    }

    fun consumePending(): Boolean {
        val p = pending
        pending = false
        return p
    }
}
