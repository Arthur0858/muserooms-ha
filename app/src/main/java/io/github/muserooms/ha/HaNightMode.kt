package io.github.muserooms.ha

/**
 * Optional night mode configuration in dashboard.json.
 * Active only during [HaDashboardConfig.quietHours] when [enabled] is true.
 */
data class HaNightModeConfig(
    val enabled: Boolean = false,
    val dimAlpha: Float = 0.35f,
    val hideHaStrip: Boolean = false,
    val brightness: Float? = null,
)

/** Resolved night-mode presentation state for the standby HA strip and window brightness. */
data class HaNightState(
    val active: Boolean,
    val stripAlpha: Float,
    val stripVisible: Boolean,
    val windowBrightness: Float?,
)

/**
 * Pure resolver for night mode during quiet hours.
 * When inactive (disabled, invalid/empty quietHours, or outside quiet hours), returns full
 * visibility/alpha and null brightness (system default).
 */
object HaNightMode {
    const val DEFAULT_DIM_ALPHA = 0.35f
    const val MIN_DIM_ALPHA = 0.1f
    const val MAX_DIM_ALPHA = 1.0f
    const val MIN_BRIGHTNESS = 0.01f
    const val MAX_BRIGHTNESS = 1.0f

    private val INACTIVE = HaNightState(
        active = false,
        stripAlpha = 1.0f,
        stripVisible = true,
        windowBrightness = null,
    )

    fun resolve(cfg: HaNightModeConfig, quietHours: String, minuteOfDay: Int): HaNightState {
        if (!cfg.enabled || !HaQuietHours.isQuiet(quietHours, minuteOfDay)) {
            return INACTIVE
        }
        val alpha = if (cfg.dimAlpha.isNaN()) {
            DEFAULT_DIM_ALPHA
        } else {
            cfg.dimAlpha.coerceIn(MIN_DIM_ALPHA, MAX_DIM_ALPHA)
        }
        val winBrightness = cfg.brightness
            ?.takeUnless { it.isNaN() }
            ?.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
        return HaNightState(
            active = true,
            stripAlpha = alpha,
            stripVisible = !cfg.hideHaStrip,
            windowBrightness = winBrightness,
        )
    }
}
