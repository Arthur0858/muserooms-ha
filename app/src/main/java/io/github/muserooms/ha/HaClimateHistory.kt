package io.github.muserooms.ha

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.TreeMap

/** One timestamped numeric sensor reading. */
data class HaSample(val atMs: Long, val value: Double)

/**
 * Local rolling time-series store for climate sensors.
 * Keeps at most one (latest) sample per [bucketMs] bucket within [windowMs], capped at
 * `windowMs / bucketMs` points per entity. Thread-safe.
 */
class HaClimateHistory(
    val windowMs: Long = DEFAULT_WINDOW_MS,
    val bucketMs: Long = DEFAULT_BUCKET_MS,
) {
    private val safeWindowMs: Long = windowMs.coerceAtLeast(1L)
    private val safeBucketMs: Long = bucketMs.coerceAtLeast(1L)
    private val maxPoints: Int = (safeWindowMs / safeBucketMs).coerceAtLeast(1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    private val seriesByEntity = LinkedHashMap<String, TreeMap<Long, HaSample>>()

    /** Adds a numeric sample for [entityId]. Keeps the latest sample in each bucket and evicts stale points. */
    @Synchronized
    fun add(entityId: String, atMs: Long, value: Double) {
        val id = entityId.trim()
        if (id.isEmpty() || !value.isFinite()) return
        val buckets = seriesByEntity.getOrPut(id) { TreeMap() }
        val bucketKey = Math.floorDiv(atMs, safeBucketMs)
        val existing = buckets[bucketKey]
        if (existing == null || atMs >= existing.atMs) {
            buckets[bucketKey] = HaSample(atMs, value)
        }
        val latestAtMs = buckets.lastEntry()?.value?.atMs ?: atMs
        val cutoff = latestAtMs - safeWindowMs
        val it = buckets.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.value.atMs < cutoff) {
                it.remove()
            } else {
                break
            }
        }
        while (buckets.size > maxPoints) {
            buckets.pollFirstEntry()
        }
    }

    /** Records [e] if its state parses as a finite Double, using [HaEntity.lastChangedMillis] or [nowMs]. */
    @Synchronized
    fun addState(e: HaEntity, nowMs: Long) {
        val v = e.state.trim().toDoubleOrNull() ?: return
        if (!v.isFinite()) return
        val atMs = e.lastChangedMillis ?: nowMs
        add(e.entityId, atMs, v)
    }

    /** Merges multiple parsed history series into this store. */
    @Synchronized
    fun merge(samplesByEntity: Map<String, List<HaSample>>) {
        for ((id, list) in samplesByEntity) {
            for (s in list) {
                add(id, s.atMs, s.value)
            }
        }
    }

    /** Returns samples for [entityId] inside `[nowMs - windowMs, +inf)` sorted ascending by timestamp. */
    @Synchronized
    fun series(entityId: String, nowMs: Long): List<HaSample> {
        val buckets = seriesByEntity[entityId.trim()] ?: return emptyList()
        val cutoff = nowMs - safeWindowMs
        return buckets.values.filter { it.atMs >= cutoff }
    }

    /** Returns the set of entity IDs that currently have at least one sample. */
    @Synchronized
    fun entities(): Set<String> =
        seriesByEntity.filterValues { it.isNotEmpty() }.keys.toSet()

    /**
     * Prunes samples older than [windowMs] (24h) relative to [nowMs], removes entities with no
     * remaining samples, and caps the total entity count to [maxEntities] while prioritizing
     * [pinnedEntityIds] (e.g. configured `climate_sensors`) and then most recently updated entities.
     * Returns the number of evicted entities.
     */
    @Synchronized
    fun prune(
        nowMs: Long,
        maxEntities: Int,
        pinnedEntityIds: Set<String> = emptySet(),
    ): Int {
        val cutoff = nowMs - safeWindowMs
        var evictedEntities = 0
        val mapIt = seriesByEntity.entries.iterator()
        while (mapIt.hasNext()) {
            val entry = mapIt.next()
            val buckets = entry.value
            val bucketIt = buckets.entries.iterator()
            while (bucketIt.hasNext()) {
                if (bucketIt.next().value.atMs < cutoff) {
                    bucketIt.remove()
                } else {
                    break
                }
            }
            if (buckets.isEmpty()) {
                mapIt.remove()
                evictedEntities++
            }
        }

        val limit = maxEntities.coerceAtLeast(1)
        if (seriesByEntity.size <= limit) return evictedEntities

        val pinned = pinnedEntityIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val keptPinned = seriesByEntity.keys.count { it in pinned }
        val nonPinnedSlots = (limit - keptPinned).coerceAtLeast(0)
        val nonPinned = seriesByEntity.entries
            .filter { it.key !in pinned }
            .sortedWith(
                compareByDescending<Map.Entry<String, TreeMap<Long, HaSample>>> {
                    it.value.lastEntry()?.value?.atMs ?: Long.MIN_VALUE
                }.thenBy { it.key },
            )
        if (nonPinned.size > nonPinnedSlots) {
            for (i in nonPinnedSlots until nonPinned.size) {
                seriesByEntity.remove(nonPinned[i].key)
                evictedEntities++
            }
        }
        return evictedEntities
    }

    /**
     * Returns time ranges within `[nowMs - windowMs, nowMs]` where [entityId] has no data for at
     * least [minGapMs], including any leading gap from window start to the first sample and any
     * trailing gap from the last sample to [nowMs].
     */
    @Synchronized
    fun gaps(
        entityId: String,
        nowMs: Long,
        minGapMs: Long = DEFAULT_MIN_GAP_MS,
    ): List<LongRange> {
        val minGap = minGapMs.coerceAtLeast(1L)
        val start = nowMs - safeWindowMs
        val pts = series(entityId, nowMs).filter { it.atMs <= nowMs }
        if (pts.isEmpty()) {
            return if (nowMs - start >= minGap) listOf(start..nowMs) else emptyList()
        }
        val out = mutableListOf<LongRange>()
        val firstAt = pts.first().atMs
        if (firstAt - start >= minGap) {
            out += start..firstAt
        }
        for (i in 0 until pts.lastIndex) {
            val a = pts[i].atMs
            val b = pts[i + 1].atMs
            if (b - a >= minGap) {
                out += a..b
            }
        }
        val lastAt = pts.last().atMs
        if (nowMs - lastAt >= minGap) {
            out += lastAt..nowMs
        }
        return out
    }

    /** Serializes this history to JSON (version 1). */
    @Synchronized
    fun toJson(): String {
        val seriesObj = JSONObject()
        for ((id, buckets) in seriesByEntity) {
            if (buckets.isEmpty()) continue
            val arr = JSONArray()
            for (s in buckets.values) {
                arr.put(JSONArray().put(s.atMs).put(s.value))
            }
            seriesObj.put(id, arr)
        }
        return JSONObject()
            .put("version", VERSION)
            .put("window_ms", safeWindowMs)
            .put("bucket_ms", safeBucketMs)
            .put("series", seriesObj)
            .toString()
    }

    companion object {
        const val RELATIVE_PATH = "ha/climate-history.json"
        const val VERSION = 1
        const val DEFAULT_WINDOW_MS = 24L * 60L * 60L * 1000L
        const val DEFAULT_BUCKET_MS = 5L * 60L * 1000L
        const val DEFAULT_MIN_GAP_MS = 30L * 60L * 1000L

        /** Parses JSON produced by [toJson]; invalid or unsupported files return an empty history. */
        fun fromJson(
            text: String,
            windowMs: Long = DEFAULT_WINDOW_MS,
            bucketMs: Long = DEFAULT_BUCKET_MS,
        ): HaClimateHistory {
            val out = HaClimateHistory(windowMs = windowMs, bucketMs = bucketMs)
            val root = try {
                JSONObject(text.removePrefix("\uFEFF"))
            } catch (_: Exception) {
                return out
            }
            if (root.optInt("version", -1) != VERSION) return out
            val seriesObj = root.optJSONObject("series") ?: return out
            for (id in seriesObj.keys()) {
                val arr = seriesObj.optJSONArray(id) ?: continue
                for (i in 0 until arr.length()) {
                    val pair = arr.optJSONArray(i) ?: continue
                    if (pair.length() < 2) continue
                    val atNum = pair.opt(0) as? Number ?: continue
                    val valNum = pair.opt(1) as? Number ?: continue
                    out.add(id, atNum.toLong(), valNum.toDouble())
                }
            }
            return out
        }

        fun load(
            file: File,
            windowMs: Long = DEFAULT_WINDOW_MS,
            bucketMs: Long = DEFAULT_BUCKET_MS,
        ): HaClimateHistory {
            if (!file.isFile) return HaClimateHistory(windowMs = windowMs, bucketMs = bucketMs)
            val text = try {
                file.readText(Charsets.UTF_8)
            } catch (_: Exception) {
                return HaClimateHistory(windowMs = windowMs, bucketMs = bucketMs)
            }
            return fromJson(text, windowMs = windowMs, bucketMs = bucketMs)
        }

        /** Atomically writes [history] to [file] via a temporary sibling file. */
        fun save(file: File, history: HaClimateHistory): Boolean = try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(history.toJson(), Charsets.UTF_8)
            if (file.exists() && !file.delete()) false else tmp.renameTo(file)
        } catch (_: Exception) {
            false
        }
    }
}

/** Home Assistant `/api/history/period/...` client and response parser. */
object HaHistoryApi {
    /**
     * Builds the HA history API URL with UTC ISO-8601 timestamp (seconds precision, unencoded colons)
     * and `minimal_response&no_attributes`.
     */
    fun historyUrl(base: String, startMs: Long, entityIds: List<String>): String {
        val iso = DateTimeFormatter.ISO_INSTANT.format(
            Instant.ofEpochMilli(startMs).truncatedTo(ChronoUnit.SECONDS),
        )
        val ids = entityIds.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",")
        return base.trimEnd('/') +
            "/api/history/period/" + iso +
            "?filter_entity_id=" + ids +
            "&minimal_response&no_attributes"
    }

    /** Calls GET `/api/history/period/...` for [entityIds] starting at [startMs]. */
    fun fetch(base: String, token: String, startMs: Long, entityIds: List<String>): HaResult {
        val ids = entityIds.map { it.trim() }.filter { it.isNotEmpty() }
        if (ids.isEmpty()) return HaResult(true, 200, "[]", HaApi.MSG_OK)
        return HaApi.request("GET", historyUrl(base, startMs, ids), token, null)
    }

    /**
     * Parses HA history API response (array of arrays). The first item of each inner array carries
     * `entity_id`; subsequent `minimal_response` items carry `state` and `last_changed`.
     * Non-numeric states are skipped; malformed JSON returns an empty map.
     */
    fun parse(body: String): Map<String, List<HaSample>> {
        val root = try {
            JSONArray(body.removePrefix("\uFEFF"))
        } catch (_: Exception) {
            return emptyMap()
        }
        val out = LinkedHashMap<String, MutableList<HaSample>>()
        for (i in 0 until root.length()) {
            val inner = root.optJSONArray(i) ?: continue
            var entityId = ""
            for (j in 0 until inner.length()) {
                val obj = inner.optJSONObject(j) ?: continue
                val id = obj.optString("entity_id").trim()
                if (id.isNotEmpty()) entityId = id
                if (entityId.isEmpty()) continue
                val rawState = obj.opt("state") as? String ?: continue
                val value = rawState.trim().toDoubleOrNull() ?: continue
                if (!value.isFinite()) continue
                val tsStr = (obj.opt("last_changed") as? String)
                    ?: (obj.opt("last_updated") as? String)
                val atMs = HaApi.parseIsoMillis(tsStr) ?: continue
                out.getOrPut(entityId) { mutableListOf() }.add(HaSample(atMs, value))
            }
        }
        for (list in out.values) {
            list.sortBy { it.atMs }
        }
        return out
    }
}
