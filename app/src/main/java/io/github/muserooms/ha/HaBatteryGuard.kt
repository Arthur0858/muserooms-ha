package io.github.muserooms.ha

/** What the battery guard wants the charging plug to do. */
enum class HaGuardAction { NONE, TURN_ON, TURN_OFF }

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
}
