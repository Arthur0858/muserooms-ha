package io.github.muserooms.ha

/** Configuration for in-memory entity and climate history bounds (`memory_guard` in dashboard.json). */
data class HaMemoryGuardConfig(
    val enabled: Boolean = true,
    val maxEntities: Int = HaMemoryGuard.DEFAULT_MAX_ENTITIES,
    val maxHistoryEntities: Int = HaMemoryGuard.DEFAULT_MAX_HISTORY_ENTITIES,
)

/**
 * Pure memory-guard helpers for older/low-RAM devices:
 * - Deterministic state map trimming that always retains dashboard-referenced entities, then
 *   climate sensors, then most recently changed entities.
 * - Heap pressure and ComponentCallbacks2 trim-level checks (never calls System.gc()).
 */
object HaMemoryGuard {
    const val DEFAULT_MAX_ENTITIES = 600
    const val MIN_MAX_ENTITIES = 100
    const val MAX_MAX_ENTITIES = 5000

    const val DEFAULT_MAX_HISTORY_ENTITIES = 64
    const val MIN_MAX_HISTORY_ENTITIES = 8
    const val MAX_MAX_HISTORY_ENTITIES = 512

    const val HEAP_PRESSURE_PERCENT = 85
    const val UI_COALESCE_VISIBLE_MS = 500L
    const val UI_COALESCE_BACKGROUND_MS = 2_000L

    /** ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE (avoiding Android framework dependency in pure logic). */
    const val TRIM_LEVEL_RUNNING_MODERATE = 5

    /** Collects entity IDs directly referenced by [cfg] that must never be evicted. */
    fun pinnedEntityIds(cfg: HaDashboardConfig): Set<String> {
        val out = LinkedHashSet<String>()
        for (b in cfg.buttons) {
            b.entityId.trim().takeIf { it.isNotEmpty() }?.let { out += it }
            b.stateEntity.trim().takeIf { it.isNotEmpty() }?.let { out += it }
        }
        for (a in cfg.appliances) {
            a.entityId.trim().takeIf { it.isNotEmpty() }?.let { out += it }
        }
        for (c in cfg.climateSensors) {
            c.trim().takeIf { it.isNotEmpty() }?.let { out += it }
        }
        cfg.batteryGuard.batteryEntity.trim().takeIf { it.isNotEmpty() }?.let { out += it }
        cfg.batteryGuard.plugEntity.trim().takeIf { it.isNotEmpty() }?.let { out += it }
        return out
    }

    /**
     * Returns true when a realtime state map has grown enough past [HaMemoryGuardConfig.maxEntities]
     * to justify a batch trim (avoids re-sorting on every single WebSocket event).
     */
    fun shouldTrimRealtime(currentSize: Int, cfg: HaMemoryGuardConfig): Boolean {
        if (!cfg.enabled) return false
        val limit = cfg.maxEntities.coerceIn(MIN_MAX_ENTITIES, MAX_MAX_ENTITIES)
        val threshold = limit + maxOf(16, limit / 10)
        return currentSize > threshold
    }

    /**
     * Trims [states] to at most [maxEntities] (or half when [aggressive] is true), returning [states]
     * unchanged when already within the limit.
     *
     * Retention priority:
     * 1. Entities directly configured in [cfg] (buttons + state_entity, appliances, climate_sensors, battery_guard)
     * 2. Temperature / humidity sensors
     * 3. Most recently changed entities (`lastChangedMillis` desc, then `entityId` asc for stability)
     */
    fun trimStates(
        states: Map<String, HaEntity>,
        cfg: HaDashboardConfig,
        maxEntities: Int = cfg.memoryGuard.maxEntities,
        aggressive: Boolean = false,
    ): Map<String, HaEntity> {
        val baseLimit = maxEntities.coerceIn(MIN_MAX_ENTITIES, MAX_MAX_ENTITIES)
        val limit = if (aggressive) (baseLimit / 2).coerceAtLeast(MIN_MAX_ENTITIES) else baseLimit
        if (states.size <= limit) return states

        val pinned = pinnedEntityIds(cfg)
        val pinnedEntries = ArrayList<HaEntity>()
        val climateEntries = ArrayList<HaEntity>()
        val otherEntries = ArrayList<HaEntity>()

        for (e in states.values) {
            when {
                e.entityId in pinned -> pinnedEntries += e
                HaStatus.isTemperature(e) || HaStatus.isHumidity(e) -> climateEntries += e
                else -> otherEntries += e
            }
        }

        val comparator = Comparator<HaEntity> { a, b ->
            val ta = a.lastChangedMillis ?: Long.MIN_VALUE
            val tb = b.lastChangedMillis ?: Long.MIN_VALUE
            val cmp = tb.compareTo(ta)
            if (cmp != 0) cmp else a.entityId.compareTo(b.entityId)
        }
        pinnedEntries.sortBy { it.entityId }
        climateEntries.sortWith(comparator)
        otherEntries.sortWith(comparator)

        val out = LinkedHashMap<String, HaEntity>(maxOf(limit, pinnedEntries.size))
        for (e in pinnedEntries) {
            out[e.entityId] = e
        }
        val remainingSlots = (limit - out.size).coerceAtLeast(0)
        var added = 0
        for (e in climateEntries) {
            if (added >= remainingSlots) break
            out[e.entityId] = e
            added++
        }
        for (e in otherEntries) {
            if (added >= remainingSlots) break
            out[e.entityId] = e
            added++
        }
        return out
    }

    /** Computes Java heap usage percentage (0..100) from Runtime memory numbers. */
    fun heapUsagePercent(totalBytes: Long, freeBytes: Long, maxBytes: Long): Int {
        if (maxBytes <= 0L) return 0
        val used = (totalBytes - freeBytes).coerceAtLeast(0L)
        return ((used * 100L) / maxBytes).toInt().coerceIn(0, 100)
    }

    /** True when heap usage reaches or exceeds [HEAP_PRESSURE_PERCENT] (85%). */
    fun isHeapUnderPressure(totalBytes: Long, freeBytes: Long, maxBytes: Long): Boolean =
        heapUsagePercent(totalBytes, freeBytes, maxBytes) >= HEAP_PRESSURE_PERCENT

    /** True when an Android ComponentCallbacks2 trim level warrants aggressive memory trimming. */
    fun shouldTrimForLevel(level: Int): Boolean = level >= TRIM_LEVEL_RUNNING_MODERATE
}

/**
 * Pure UI redraw coalescer so high-frequency WebSocket events do not redraw the whole screen on
 * every single event, while guaranteeing the final update is always flushed.
 */
class HaUiCoalescer(
    private val visibleIntervalMs: Long = HaMemoryGuard.UI_COALESCE_VISIBLE_MS,
    private val backgroundIntervalMs: Long = HaMemoryGuard.UI_COALESCE_BACKGROUND_MS,
) {
    private var lastDrawAtMs: Long = 0L
    var pending: Boolean = false
        private set

    /**
     * Returns 0 when the UI may redraw immediately, or the positive delay in milliseconds until
     * the next coalesced redraw slot.
     */
    fun delayForNextDraw(
        nowMs: Long,
        panelOpen: Boolean,
        powerSaveActive: Boolean,
        forceImmediate: Boolean = false,
    ): Long {
        if (forceImmediate || lastDrawAtMs <= 0L) return 0L
        val intervalMs = if (panelOpen && !powerSaveActive) {
            visibleIntervalMs.coerceAtLeast(1L)
        } else {
            backgroundIntervalMs.coerceAtLeast(1L)
        }
        val elapsed = nowMs - lastDrawAtMs
        if (elapsed < 0L || elapsed >= intervalMs) return 0L
        return intervalMs - elapsed
    }

    fun markPending() {
        pending = true
    }

    fun markDrawn(nowMs: Long) {
        lastDrawAtMs = nowMs
        pending = false
    }

    fun reset() {
        lastDrawAtMs = 0L
        pending = false
    }
}
