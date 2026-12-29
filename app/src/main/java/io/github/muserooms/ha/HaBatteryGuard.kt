package io.github.muserooms.ha

import kotlin.math.roundToInt

/** What the battery guard wants the charging plug to do. */
enum class HaGuardAction { NONE, TURN_ON, TURN_OFF }

/** Live snapshot of battery guard entities for status display. */
data class HaBatteryGuardStatus(
    val batteryPercent: Int?,
    val plugOn: Boolean?,
)

/** Optional charging protection: keep a device battery between [low] and [high] percent with a smart plug. */
data class HaBatteryGuardConfig(
    val enabled: Boolean = false,
    /** Sensor with the battery percentage, e.g. sensor.tablet_battery_level. */
    val batteryEntity: String = "",
    /** The smart plug (switch.*) that powers the charger. */
    val plugEntity: String = "",
    /** Below this percentage the plug is turned on. */
    val low: Int = 35,
    /** Above this percentage the plug is turned off. */
    val high: Int = 80,
    /** Optional voice announcement when the guard switches the plug (respects quiet_hours). */
    val announce: Boolean = false,
) {
    /** Enabled and fully configured with sane thresholds. */
    val active: Boolean get() = enabled && batteryEntity.contains('.') && plugEntity.startsWith("switch.") &&
        low in 1..99 && high in 1..100 && low < high
}

/**
 * Pure hysteresis logic for charging protection:
 * battery < low -> plug on; battery > high -> plug off; in between -> leave the plug as it is.
 * Nothing happens when the guard is inactive or either state is missing / unavailable.
 */
object HaBatteryGuard {
    fun percent(state: String?): Double? {
        val s = state?.trim()?.removeSuffix("%")?.trim() ?: return null
        val v = s.toDoubleOrNull() ?: return null
        if (v.isNaN() || v < 0.0 || v > 100.0) return null
        return v
    }

    fun decide(config: HaBatteryGuardConfig, batteryState: String?, plugState: String?): HaGuardAction {
        if (!config.active) return HaGuardAction.NONE
        val pct = percent(batteryState) ?: return HaGuardAction.NONE
        val plug = plugState?.trim()?.lowercase() ?: return HaGuardAction.NONE
        if (plug != "on" && plug != "off") return HaGuardAction.NONE
        return when {
            pct < config.low && plug == "off" -> HaGuardAction.TURN_ON
            pct > config.high && plug == "on" -> HaGuardAction.TURN_OFF
            else -> HaGuardAction.NONE
        }
    }

    fun decide(config: HaBatteryGuardConfig, states: Map<String, HaEntity>): HaGuardAction =
        decide(config, states[config.batteryEntity]?.state, states[config.plugEntity]?.state)

    /** Service action string for [HaApi.callButton], or null for NONE. */
    fun serviceAction(a: HaGuardAction): String? = when (a) {
        HaGuardAction.TURN_ON -> "turn_on"
        HaGuardAction.TURN_OFF -> "turn_off"
        HaGuardAction.NONE -> null
    }

    /**
     * Optional voice announcement when the guard switches the plug.
     * Returns null when [action] is NONE or [quiet] is true.
     */
    fun announcement(action: HaGuardAction, batteryPercent: Int?, quiet: Boolean, zh: Boolean): String? {
        if (quiet || action == HaGuardAction.NONE) return null
        return when (action) {
            HaGuardAction.TURN_ON -> if (zh) {
                if (batteryPercent != null) "開始充電，目前電量 ${batteryPercent}%" else "開始充電"
            } else {
                if (batteryPercent != null) "Charging started, battery ${batteryPercent}%" else "Charging started"
            }
            HaGuardAction.TURN_OFF -> if (zh) {
                if (batteryPercent != null) "充電已停止，目前電量 ${batteryPercent}%" else "充電已停止"
            } else {
                if (batteryPercent != null) "Charging stopped, battery ${batteryPercent}%" else "Charging stopped"
            }
            HaGuardAction.NONE -> null
        }
    }

    /**
     * Reads current battery percentage and plug on/off state when the guard is active.
     * Returns null while the guard is disabled or incomplete so the status strip stays clean.
     */
    fun status(config: HaBatteryGuardConfig, states: Map<String, HaEntity>): HaBatteryGuardStatus? {
        if (!config.active) return null
        val pct = percent(states[config.batteryEntity]?.state)?.roundToInt()
        val plugRaw = states[config.plugEntity]?.state?.trim()?.lowercase()
        val plugOn = when (plugRaw) {
            "on" -> true
            "off" -> false
            else -> null
        }
        return HaBatteryGuardStatus(batteryPercent = pct, plugOn = plugOn)
    }

    /** Formats a [HaBatteryGuardStatus] into a concise localized segment, or null when inactive. */
    fun formatStatus(
        status: HaBatteryGuardStatus?,
        batteryLabel: String,
        plugOnLabel: String,
        plugOffLabel: String,
        plugUnknownLabel: String,
    ): String? {
        if (status == null) return null
        val pctText = status.batteryPercent?.let { "$it%" } ?: "--"
        val plugText = when (status.plugOn) {
            true -> plugOnLabel
            false -> plugOffLabel
            null -> plugUnknownLabel
        }
        return "$batteryLabel $pctText · $plugText"
    }
}
