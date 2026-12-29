package io.github.muserooms.ha

/** Pure helpers for applying incremental WebSocket state updates and filtering relevant entities. */
object HaStateMerge {
    /**
     * Returns a new map with [entityId] added/updated to [newState], or removed when [newState] is null.
     * Preserves the iteration order of existing entries.
     */
    fun apply(
        states: Map<String, HaEntity>,
        entityId: String,
        newState: HaEntity?,
    ): Map<String, HaEntity> {
        val out = LinkedHashMap<String, HaEntity>(states.size + 1)
        out.putAll(states)
        if (newState == null) {
            out.remove(entityId)
        } else {
            out[entityId] = newState
        }
        return out
    }

    /**
     * True when [entityId] affects the dashboard UI (configured buttons/state entities, appliances,
     * climate sensors, battery guard entities, or any `sensor.*` for the climate status strip).
     */
    fun isRelevant(entityId: String, cfg: HaDashboardConfig): Boolean {
        val id = entityId.trim()
        if (id.isEmpty()) return false
        if (id.startsWith("sensor.")) return true
        if (cfg.buttons.any { it.entityId == id || (it.stateEntity.isNotEmpty() && it.stateEntity == id) }) {
            return true
        }
        if (cfg.appliances.any { it.entityId == id }) return true
        if (cfg.climateSensors.any { it == id }) return true
        val bg = cfg.batteryGuard
        if ((bg.batteryEntity.isNotEmpty() && bg.batteryEntity == id) ||
            (bg.plugEntity.isNotEmpty() && bg.plugEntity == id)
        ) {
            return true
        }
        return false
    }
}

/** Realtime WebSocket vs. fallback REST polling policy. */
object HaRealtimePolicy {
    const val FALLBACK_POLL_MS = 300_000L

    fun pollIntervalMs(realtimeConnected: Boolean, baseMs: Long): Long =
        if (realtimeConnected) maxOf(baseMs, FALLBACK_POLL_MS) else baseMs

    fun shouldUseRealtime(mode: String, base: String): Boolean {
        if (mode.trim().equals("off", ignoreCase = true)) return false
        return HaWsCodec.wsUrl(base) != null
    }

    /** Picks the reference timestamp for offline cache age display: last live success if present, else cache save time. */
    fun cacheReferenceTimeMs(lastSuccessAtMs: Long, cachedSavedAtMs: Long): Long =
        if (lastSuccessAtMs > 0L) lastSuccessAtMs else cachedSavedAtMs
}

/** Decides whether the WebSocket client should schedule a reconnect after closing with [reason]. */
object HaWsReconnectPolicy {
    fun shouldReconnect(reason: String): Boolean {
        val normalized = reason.trim().lowercase()
        return normalized != "stopped" && normalized != "auth_invalid"
    }
}

/** Pure label decorator for live WebSocket and offline-cached status lines. */
object HaLiveLabel {
    const val SEPARATOR = " ｜ "

    /**
     * Decorates [line] with [livePrefix] when [live] is true, or with [cachePrefixFormat] formatted
     * with [cachedAge] when [cachedAge] is non-blank. Live takes precedence over [cachedAge].
     */
    fun decorate(
        line: String,
        live: Boolean,
        cachedAge: String?,
        livePrefix: String,
        cachePrefixFormat: String,
    ): String {
        val body = line.trim()
        val prefix = when {
            live -> livePrefix.trim()
            !cachedAge.isNullOrBlank() -> String.format(cachePrefixFormat, cachedAge.trim()).trim()
            else -> ""
        }
        return when {
            prefix.isEmpty() -> body
            body.isEmpty() -> prefix
            else -> "$prefix$SEPARATOR$body"
        }
    }
}

/** Throttles battery guard execution on high-frequency realtime events. */
object HaGuardThrottle {
    const val DEFAULT_MIN_INTERVAL_MS = 60_000L

    fun shouldRun(
        lastRunAtMs: Long,
        nowMs: Long,
        minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
    ): Boolean {
        if (lastRunAtMs <= 0L) return true
        return (nowMs - lastRunAtMs) >= minIntervalMs.coerceAtLeast(0L)
    }
}

/** Tracks live WebSocket connection status and formats it for setup health checks. */
object HaRealtimeStatus {
    @Volatile var connected: Boolean = false
    @Volatile var lastEventAtMs: Long = 0L

    fun describe(
        mode: String,
        connected: Boolean,
        lastEventAtMs: Long,
        nowMs: Long,
        chinese: Boolean,
    ): String {
        if (mode.trim().equals("off", ignoreCase = true)) {
            return if (chinese) "即時推送：已關閉（輪詢）" else "Realtime push: off (polling)"
        }
        val hm = formatHm(lastEventAtMs, nowMs)
        return if (connected) {
            if (chinese) {
                if (hm != null) "即時推送：已連線（最近事件 $hm）"
                else "即時推送：已連線（尚無事件）"
            } else {
                if (hm != null) "Realtime push: connected (last event $hm)"
                else "Realtime push: connected (no events yet)"
            }
        } else {
            if (chinese) {
                if (hm != null) "即時推送：未連線（最近事件 $hm）"
                else "即時推送：未連線"
            } else {
                if (hm != null) "Realtime push: disconnected (last event $hm)"
                else "Realtime push: disconnected"
            }
        }
    }

    private fun formatHm(eventMs: Long, nowMs: Long): String? {
        if (eventMs <= 0L) return null
        val effective = if (nowMs > 0L && eventMs > nowMs) nowMs else eventMs
        val local = java.time.Instant.ofEpochMilli(effective)
            .atZone(java.time.ZoneId.systemDefault())
            .toLocalTime()
        return String.format(java.util.Locale.US, "%02d:%02d", local.hour, local.minute)
    }
}
