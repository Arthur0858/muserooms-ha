package io.github.muserooms.ha

/** Computed burn-in shift targets (in dp) and cadence for the standby corner strip and panel container. */
data class HaBurnInPlan(
    val intervalMinutes: Int,
    val maxOffsetDp: Int,
    val cornerOffsetDp: Pair<Int, Int>,
    val panelOffsetDp: Pair<Int, Int>,
    val dimTextAlpha: Boolean,
)

/**
 * Theme- and power-save-aware burn-in shift schedule (pure Kotlin).
 * - light: up to ±8dp, shifts corner and panel content
 * - high_contrast: up to ±6dp, shifts corner and panel content, never dims text alpha
 * - dark: up to ±4dp (preserves original ±3dp corner cycle when not in power-save)
 * - night_amber or power-save: shifts every 2 minutes, shifts corner and panel content
 * - disabled (burn_in_shift = false): all offsets return to (0, 0)
 */
object HaBurnIn {
    private val DARK_CYCLE = listOf(
        0 to 0,
        3 to -2,
        -3 to 2,
        2 to 3,
        -2 to -3,
        3 to 3,
        -3 to -3,
    )

    private val LIGHT_CYCLE = listOf(
        0 to 0,
        6 to -4,
        -6 to 4,
        8 to 2,
        -8 to -2,
        4 to 8,
        -4 to -8,
    )

    private val HIGH_CONTRAST_CYCLE = listOf(
        0 to 0,
        4 to -3,
        -4 to 3,
        6 to 2,
        -6 to -2,
        3 to 6,
        -3 to -6,
    )

    private val NIGHT_AMBER_CYCLE = listOf(
        0 to 0,
        4 to -2,
        -4 to 2,
        2 to 4,
        -2 to -4,
        4 to 4,
        -4 to -4,
    )

    fun intervalMinutes(effectiveTheme: String, powerSaveActive: Boolean): Int {
        val mode = HaTheme.normalize(effectiveTheme)
        return if (powerSaveActive || mode == HaTheme.NIGHT_AMBER_MODE) 2 else 1
    }

    fun maxOffsetDp(effectiveTheme: String, enabled: Boolean): Int {
        if (!enabled) return 0
        return when (HaTheme.normalize(effectiveTheme)) {
            HaTheme.LIGHT_MODE -> 8
            HaTheme.HIGH_CONTRAST_MODE -> 6
            HaTheme.NIGHT_AMBER_MODE -> 4
            else -> 4
        }
    }

    fun shouldShiftPanel(effectiveTheme: String, powerSaveActive: Boolean, enabled: Boolean): Boolean {
        if (!enabled) return false
        if (powerSaveActive) return true
        return when (HaTheme.normalize(effectiveTheme)) {
            HaTheme.LIGHT_MODE, HaTheme.HIGH_CONTRAST_MODE, HaTheme.NIGHT_AMBER_MODE -> true
            else -> false
        }
    }

    /**
     * Computes the burn-in shift plan for [epochMinute] (typically `nowMs / 60_000L`).
     * [effectiveTheme] should already be resolved (e.g., `"light"`, `"dark"`, `"high_contrast"`, `"night_amber"`).
     */
    fun compute(
        enabled: Boolean,
        effectiveTheme: String,
        powerSaveActive: Boolean,
        epochMinute: Long,
    ): HaBurnInPlan {
        val mode = HaTheme.normalize(effectiveTheme)
        val interval = intervalMinutes(mode, powerSaveActive)
        if (!enabled) {
            return HaBurnInPlan(
                intervalMinutes = interval,
                maxOffsetDp = 0,
                cornerOffsetDp = 0 to 0,
                panelOffsetDp = 0 to 0,
                dimTextAlpha = false,
            )
        }
        val cycle = when (mode) {
            HaTheme.LIGHT_MODE -> LIGHT_CYCLE
            HaTheme.HIGH_CONTRAST_MODE -> HIGH_CONTRAST_CYCLE
            HaTheme.NIGHT_AMBER_MODE -> NIGHT_AMBER_CYCLE
            else -> DARK_CYCLE
        }
        val step = ((epochMinute / interval) % cycle.size + cycle.size).toInt() % cycle.size
        val corner = cycle[step]
        val panel = if (shouldShiftPanel(mode, powerSaveActive, enabled = true)) {
            (corner.first / 2) to (corner.second / 2)
        } else {
            0 to 0
        }
        return HaBurnInPlan(
            intervalMinutes = interval,
            maxOffsetDp = maxOffsetDp(mode, enabled = true),
            cornerOffsetDp = corner,
            panelOffsetDp = panel,
            dimTextAlpha = mode != HaTheme.HIGH_CONTRAST_MODE,
        )
    }
}
