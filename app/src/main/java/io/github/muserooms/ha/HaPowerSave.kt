package io.github.muserooms.ha

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import android.view.MotionEvent

/** Power-saving standby configuration inside dashboard.json (`power_save`). */
data class HaPowerSaveConfig(
    val enabled: Boolean = false,
    val idleMinutes: Int = HaPowerSave.DEFAULT_IDLE_MINUTES,
    val brightness: Float = HaPowerSave.DEFAULT_BRIGHTNESS,
)

/**
 * Pure power-save state and brightness priority policy, plus a permission-free sticky battery reader.
 * Brightness priority: interaction > power_save > night_mode > system default.
 */
object HaPowerSave {
    private const val TAG = "HaPowerSave"

    const val DEFAULT_IDLE_MINUTES = 5
    const val MIN_IDLE_MINUTES = 1
    const val MAX_IDLE_MINUTES = 120

    const val DEFAULT_BRIGHTNESS = 0.15f
    const val MIN_BRIGHTNESS = 0.02f
    const val MAX_BRIGHTNESS = 1.0f

    const val LOW_BATTERY_THRESHOLD = 40
    const val QUIET_WAKE_GRACE_MS = 60_000L
    const val BATTERY_CACHE_TTL_MS = 60_000L
    const val TOUCH_MOVE_THROTTLE_MS = 1_000L
    const val SYSTEM_DEFAULT_BRIGHTNESS = -1.0f

    /** Classification of a [MotionEvent.getActionMasked] value for power-save idle tracking. */
    enum class TouchActivity { IMMEDIATE, THROTTLED, IGNORE }

    /**
     * Classifies [actionMasked]:
     * - ACTION_DOWN, ACTION_UP, ACTION_POINTER_DOWN -> [TouchActivity.IMMEDIATE]
     * - ACTION_MOVE -> [TouchActivity.THROTTLED]
     * - ACTION_CANCEL and all other actions -> [TouchActivity.IGNORE]
     */
    fun classifyTouchAction(actionMasked: Int): TouchActivity = when (actionMasked) {
        MotionEvent.ACTION_DOWN,
        MotionEvent.ACTION_UP,
        MotionEvent.ACTION_POINTER_DOWN,
        -> TouchActivity.IMMEDIATE
        MotionEvent.ACTION_MOVE -> TouchActivity.THROTTLED
        else -> TouchActivity.IGNORE
    }

    /**
     * Returns true when a host touch with [actionMasked] at [nowMs] (System.currentTimeMillis clock)
     * should update [lastRecordedMs]. Throttles ACTION_MOVE to at most once per [moveThrottleMs],
     * adopts [nowMs] when the wall clock jumps backward, and never inspects coordinates.
     */
    fun shouldRecordTouch(
        actionMasked: Int,
        nowMs: Long,
        lastRecordedMs: Long,
        moveThrottleMs: Long = TOUCH_MOVE_THROTTLE_MS,
    ): Boolean = when (classifyTouchAction(actionMasked)) {
        TouchActivity.IMMEDIATE -> true
        TouchActivity.THROTTLED -> {
            if (lastRecordedMs <= 0L) true
            else if (nowMs < lastRecordedMs) true
            else (nowMs - lastRecordedMs) >= moveThrottleMs
        }
        TouchActivity.IGNORE -> false
    }

    /** Returns [nowMs] when [shouldRecordTouch] is true, otherwise keeps [lastRecordedMs]. */
    fun recordTouch(
        actionMasked: Int,
        nowMs: Long,
        lastRecordedMs: Long,
        moveThrottleMs: Long = TOUCH_MOVE_THROTTLE_MS,
    ): Long = if (shouldRecordTouch(actionMasked, nowMs, lastRecordedMs, moveThrottleMs)) {
        nowMs
    } else {
        lastRecordedMs
    }

    @Volatile private var cachedBatteryAtMs: Long = 0L
    @Volatile private var cachedBattery: Pair<Int?, Boolean?> = null to null

    /** Clears the cached battery status (primarily for tests). */
    fun clearBatteryCache() {
        cachedBatteryAtMs = 0L
        cachedBattery = null to null
    }

    /**
     * Effective idle timeout in minutes. When unplugged and battery is below 40%,
     * the idle timeout is halved (at least 1 minute).
     */
    fun effectiveIdleMinutes(
        cfg: HaPowerSaveConfig,
        batteryPercent: Int? = null,
        charging: Boolean? = null,
    ): Int {
        val base = cfg.idleMinutes.coerceIn(MIN_IDLE_MINUTES, MAX_IDLE_MINUTES)
        return if (charging == false && batteryPercent != null && batteryPercent in 0 until LOW_BATTERY_THRESHOLD) {
            (base / 2).coerceAtLeast(MIN_IDLE_MINUTES)
        } else {
            base
        }
    }

    /**
     * Returns true when standby power-save should be active:
     * - Disabled or while the HA panel is open -> false
     * - Idle for at least [effectiveIdleMinutes] -> true
     * - Inside [quietHours] and not recently interacted with -> true
     */
    fun shouldEnterPowerSave(
        cfg: HaPowerSaveConfig,
        nowMs: Long,
        lastInteractionMs: Long,
        quietHours: String,
        minuteOfDay: Int,
        panelOpen: Boolean,
        batteryPercent: Int? = null,
        charging: Boolean? = null,
    ): Boolean {
        if (!cfg.enabled || panelOpen) return false
        val idleLimitMs = effectiveIdleMinutes(cfg, batteryPercent, charging).toLong() * 60_000L
        val elapsedMs = (nowMs - lastInteractionMs).coerceAtLeast(0L)
        if (elapsedMs >= idleLimitMs) return true
        if (HaQuietHours.isQuiet(quietHours, minuteOfDay)) {
            if (lastInteractionMs <= 0L) return true
            val quietGraceMs = minOf(idleLimitMs, QUIET_WAKE_GRACE_MS)
            if (elapsedMs >= quietGraceMs) return true
        }
        return false
    }

    /**
     * Whether an important event (appliance finished or daily summary due) should wake the screen
     * from power-save. Quiet hours suppress forced wakeups.
     */
    fun shouldWakeOnEvent(quietHours: String, minuteOfDay: Int): Boolean =
        !HaQuietHours.isQuiet(quietHours, minuteOfDay)

    /**
     * Resolves window screenBrightness with strict priority:
     * interaction > power_save > night_mode > system default (-1.0f).
     */
    fun resolveBrightness(
        interacting: Boolean,
        powerSaveActive: Boolean,
        powerSaveBrightness: Float,
        nightModeActive: Boolean,
        nightModeBrightness: Float?,
    ): Float {
        if (interacting) return SYSTEM_DEFAULT_BRIGHTNESS
        if (powerSaveActive) {
            val b = if (powerSaveBrightness.isNaN()) DEFAULT_BRIGHTNESS else powerSaveBrightness
            return b.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
        }
        if (nightModeActive && nightModeBrightness != null && !nightModeBrightness.isNaN()) {
            return nightModeBrightness.coerceIn(HaNightMode.MIN_BRIGHTNESS, HaNightMode.MAX_BRIGHTNESS)
        }
        return SYSTEM_DEFAULT_BRIGHTNESS
    }

    /**
     * Reads battery percentage (0..100) and charging flag via the sticky ACTION_BATTERY_CHANGED
     * broadcast without requiring any extra permission. Cached for at most [BATTERY_CACHE_TTL_MS]
     * (60 seconds) to avoid polling sticky broadcasts every second. Returns `(null, null)` on failure.
     */
    fun readBattery(context: Context, nowMs: Long = System.currentTimeMillis()): Pair<Int?, Boolean?> {
        val lastAt = cachedBatteryAtMs
        if (lastAt > 0L && nowMs >= lastAt && (nowMs - lastAt) < BATTERY_CACHE_TTL_MS) {
            return cachedBattery
        }
        val result = try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (intent == null) {
                null to null
            } else {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                val pct = if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else null
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                val charging = when (status) {
                    BatteryManager.BATTERY_STATUS_CHARGING,
                    BatteryManager.BATTERY_STATUS_FULL,
                    -> true
                    BatteryManager.BATTERY_STATUS_DISCHARGING,
                    BatteryManager.BATTERY_STATUS_NOT_CHARGING,
                    -> false
                    else -> null
                }
                pct to charging
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read battery status: ${e.javaClass.simpleName}")
            null to null
        }
        cachedBattery = result
        cachedBatteryAtMs = nowMs
        return result
    }
}
