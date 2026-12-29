package io.github.muserooms.ha

/** Configuration for the automatic connection/refresh recovery watchdog (`watchdog` in dashboard.json). */
data class HaWatchdogConfig(
    val enabled: Boolean = true,
    val silentMinutes: Int = HaWatchdog.DEFAULT_SILENT_MINUTES,
)

/** Recovery decision returned by [HaWatchdog.evaluate]. */
enum class HaWatchdogAction {
    NONE,
    REBUILD_WS,
    RESET_REFRESH,
    REBUILD_WS_AND_REFRESH,
}

/** One watchdog evaluation result with a stable reason code (never contains tokens, URLs, or entity states). */
data class HaWatchdogDecision(
    val action: HaWatchdogAction,
    val reason: String,
)

/** One recorded recovery event (timestamp + stable reason code only). */
data class HaRecoveryEvent(
    val atMs: Long,
    val reason: String,
)

/**
 * Pure time-driven watchdog for long-running Home Assistant dashboard stability.
 * All timestamps are passed as parameters so the logic is deterministic and unit-testable.
 */
class HaWatchdog {
    private val rebuildTimestamps = ArrayDeque<Long>()
    private val events = ArrayDeque<HaRecoveryEvent>()

    var consecutiveSilentRebuilds: Int = 0
        private set

    var recoveryCount: Int = 0
        private set

    /** Current silent-event threshold in minutes, doubling on consecutive silent rebuilds up to cap. */
    fun effectiveSilentMinutes(cfg: HaWatchdogConfig): Int {
        val base = cfg.silentMinutes.coerceIn(MIN_SILENT_MINUTES, MAX_SILENT_MINUTES)
        val cap = maxOf(MAX_SILENT_BACKOFF_MINUTES, base)
        var current = base.toLong()
        repeat(consecutiveSilentRebuilds.coerceIn(0, 10)) {
            if (current >= cap) return cap
            current *= 2L
        }
        return current.coerceAtMost(cap.toLong()).toInt()
    }

    /** Called whenever any WebSocket `state_changed` event arrives (even for unrelated entities). */
    fun onWsEvent(nowMs: Long) {
        if (nowMs > 0L) {
            consecutiveSilentRebuilds = 0
        }
    }

    /** Records a user-triggered manual reconnect and resets silent backoff. */
    fun onManualReconnect(nowMs: Long) {
        consecutiveSilentRebuilds = 0
        recordEvent(nowMs, REASON_MANUAL_RECONNECT)
    }

    /** Appends a recovery event to the bounded log (at most [MAX_EVENTS] entries). */
    fun recordEvent(nowMs: Long, reason: String) {
        events.addLast(HaRecoveryEvent(atMs = nowMs, reason = reason))
        while (events.size > MAX_EVENTS) {
            events.removeFirst()
        }
    }

    /** Returns an immutable snapshot of recent recovery events (oldest first, at most [MAX_EVENTS]). */
    fun recentEvents(): List<HaRecoveryEvent> = events.toList()

    /** Number of WebSocket rebuilds performed within the sliding [REBUILD_WINDOW_MS] window. */
    fun rebuildsInWindow(nowMs: Long): Int {
        pruneRebuildWindow(nowMs)
        return rebuildTimestamps.size
    }

    /** Resets backoff and rate-limit state (e.g. after configuration changes). */
    fun reset() {
        consecutiveSilentRebuilds = 0
        rebuildTimestamps.clear()
    }

    /**
     * Evaluates current WebSocket and REST refresh health at [nowMs] and decides whether to recover.
     *
     * Rules:
     * - Disabled, paused, or unauthenticated -> [HaWatchdogAction.NONE]
     * - `auth_invalid` or `realtime: "off"` -> never rebuilds WebSocket
     * - Already scheduled WebSocket reconnect -> does not interrupt backoff
     * - Silent WebSocket >= [effectiveSilentMinutes] -> [HaWatchdogAction.REBUILD_WS_AND_REFRESH] with doubling backoff
     * - Connecting stuck >= 60s or disconnected without scheduled reconnect -> [HaWatchdogAction.REBUILD_WS]
     * - REST `statusInFlight` stuck >= 2 min -> [HaWatchdogAction.RESET_REFRESH] (or combined with WS rebuild)
     * - At most [MAX_REBUILDS_PER_WINDOW] WS rebuilds per [REBUILD_WINDOW_MS]
     */
    fun evaluate(
        cfg: HaWatchdogConfig,
        nowMs: Long,
        resumed: Boolean,
        hasToken: Boolean,
        realtimeEnabled: Boolean,
        authInvalid: Boolean,
        wsConnected: Boolean,
        wsConnecting: Boolean,
        wsConnectingSinceMs: Long,
        wsReconnectScheduled: Boolean,
        lastWsEventAtMs: Long,
        wsConnectedAtMs: Long,
        statusInFlight: Boolean,
        statusStartedAtMs: Long,
    ): HaWatchdogDecision {
        if (!cfg.enabled) {
            return HaWatchdogDecision(HaWatchdogAction.NONE, REASON_DISABLED)
        }
        if (!resumed || !hasToken) {
            return HaWatchdogDecision(HaWatchdogAction.NONE, REASON_NONE)
        }

        val refreshStuck = statusInFlight &&
            statusStartedAtMs > 0L &&
            (nowMs - statusStartedAtMs) >= REFRESH_STUCK_MS

        var wsReason: String? = null
        if (realtimeEnabled && !authInvalid) {
            wsReason = when {
                wsConnected -> {
                    val lastActivity = maxOf(lastWsEventAtMs, wsConnectedAtMs)
                    val thresholdMs = effectiveSilentMinutes(cfg).toLong() * 60_000L
                    if (lastActivity > 0L && (nowMs - lastActivity) >= thresholdMs) {
                        REASON_SILENT_WS
                    } else {
                        null
                    }
                }
                wsConnecting -> {
                    if (wsConnectingSinceMs > 0L && (nowMs - wsConnectingSinceMs) >= CONNECTING_TIMEOUT_MS) {
                        REASON_CONNECTING_STUCK
                    } else {
                        null
                    }
                }
                !wsReconnectScheduled -> REASON_DISCONNECTED_IDLE
                else -> null
            }
        }

        if (wsReason != null) {
            pruneRebuildWindow(nowMs)
            if (rebuildTimestamps.size >= MAX_REBUILDS_PER_WINDOW) {
                return if (refreshStuck) {
                    recoveryCount++
                    recordEvent(nowMs, REASON_REFRESH_STUCK)
                    HaWatchdogDecision(HaWatchdogAction.RESET_REFRESH, REASON_REFRESH_STUCK)
                } else {
                    HaWatchdogDecision(HaWatchdogAction.NONE, REASON_RATE_LIMITED)
                }
            }

            rebuildTimestamps.addLast(nowMs)
            if (wsReason == REASON_SILENT_WS) {
                consecutiveSilentRebuilds = (consecutiveSilentRebuilds + 1).coerceAtMost(10)
            }
            recoveryCount++
            recordEvent(nowMs, wsReason)
            if (refreshStuck) {
                recordEvent(nowMs, REASON_REFRESH_STUCK)
            }
            val action = if (wsReason == REASON_SILENT_WS || refreshStuck) {
                HaWatchdogAction.REBUILD_WS_AND_REFRESH
            } else {
                HaWatchdogAction.REBUILD_WS
            }
            return HaWatchdogDecision(action, wsReason)
        }

        if (refreshStuck) {
            recoveryCount++
            recordEvent(nowMs, REASON_REFRESH_STUCK)
            return HaWatchdogDecision(HaWatchdogAction.RESET_REFRESH, REASON_REFRESH_STUCK)
        }

        return HaWatchdogDecision(HaWatchdogAction.NONE, REASON_NONE)
    }

    private fun pruneRebuildWindow(nowMs: Long) {
        val cutoff = nowMs - REBUILD_WINDOW_MS
        while (rebuildTimestamps.isNotEmpty() && rebuildTimestamps.first() < cutoff) {
            rebuildTimestamps.removeFirst()
        }
    }

    companion object {
        const val DEFAULT_SILENT_MINUTES = 15
        const val MIN_SILENT_MINUTES = 2
        const val MAX_SILENT_MINUTES = 240
        const val MAX_SILENT_BACKOFF_MINUTES = 60

        const val TICK_INTERVAL_MS = 60_000L
        const val CONNECTING_TIMEOUT_MS = 60_000L
        const val REFRESH_STUCK_MS = 120_000L
        const val MAX_REBUILDS_PER_WINDOW = 5
        const val REBUILD_WINDOW_MS = 10L * 60_000L
        const val MAX_EVENTS = 20

        const val REASON_NONE = "none"
        const val REASON_DISABLED = "disabled"
        const val REASON_SILENT_WS = "ws_silent"
        const val REASON_CONNECTING_STUCK = "ws_connecting_stuck"
        const val REASON_DISCONNECTED_IDLE = "ws_disconnected_idle"
        const val REASON_REFRESH_STUCK = "rest_refresh_stuck"
        const val REASON_RATE_LIMITED = "ws_rebuild_rate_limited"
        const val REASON_MANUAL_RECONNECT = "manual_reconnect"
    }
}
