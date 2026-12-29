package io.github.muserooms.ha

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

/** Daily summary card configuration inside dashboard.json (`daily_summary`). */
data class HaDailySummaryConfig(
    val enabled: Boolean = false,
    val time: String = DEFAULT_TIME,
    val speak: Boolean = false,
) {
    companion object {
        const val DEFAULT_TIME = "21:30"
        private val TIME_REGEX = Regex("^([01]?\\d|2[0-3]):([0-5]\\d)$")

        /** Parses `"HH:mm"` into `(hour, minute)` or null when invalid. */
        fun parseTime(spec: String?): Pair<Int, Int>? {
            val m = TIME_REGEX.find(spec?.trim().orEmpty()) ?: return null
            val (h, min) = m.destructured
            return h.toInt() to min.toInt()
        }

        fun isValidTime(spec: String?): Boolean = parseTime(spec) != null

        /** Normalizes a valid `"H:mm"`/`"HH:mm"` to `"HH:mm"`, or returns [DEFAULT_TIME] when invalid. */
        fun normalizeTime(spec: String?): String {
            val (h, m) = parseTime(spec) ?: return DEFAULT_TIME
            return String.format(Locale.US, "%02d:%02d", h, m)
        }
    }
}

/**
 * Records today's appliance completion events (`label`, `atMs`).
 * Automatically clears previous days' entries when the local date changes. Thread-safe.
 */
class HaApplianceLog {
    private var dayKey: String = ""
    private val events = mutableListOf<Pair<String, Long>>()

    /** Records an appliance completion event; clears older entries if the local date rolled over. */
    @Synchronized
    fun record(label: String, atMs: Long, zone: ZoneId = ZoneId.systemDefault()) {
        val clean = label.trim()
        if (clean.isEmpty()) return
        val day = dayKey(atMs, zone)
        if (dayKey.isNotEmpty() && dayKey != day) {
            events.clear()
        }
        dayKey = day
        events += clean to atMs
    }

    /** Returns today's recorded events; clears and returns empty if the stored day is not today. */
    @Synchronized
    fun entries(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): List<Pair<String, Long>> {
        val today = dayKey(nowMs, zone)
        if (dayKey != today) {
            events.clear()
            dayKey = today
            return emptyList()
        }
        return events.toList()
    }

    @Synchronized
    fun toJson(): String {
        val arr = JSONArray()
        for ((label, atMs) in events) {
            arr.put(JSONObject().put("label", label).put("at_ms", atMs))
        }
        return JSONObject()
            .put("version", VERSION)
            .put("day", dayKey)
            .put("events", arr)
            .toString()
    }

    companion object {
        const val RELATIVE_PATH = "ha/appliance-log.json"
        const val VERSION = 1

        fun dayKey(atMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
            Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate().toString()

        fun fromJson(text: String): HaApplianceLog {
            val out = HaApplianceLog()
            val root = try {
                JSONObject(text.removePrefix("\uFEFF"))
            } catch (_: Exception) {
                return out
            }
            if (root.optInt("version", -1) != VERSION) return out
            val day = root.optString("day").trim()
            val arr = root.optJSONArray("events") ?: return out
            synchronized(out) {
                out.dayKey = day
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val label = obj.optString("label").trim()
                    val atNum = obj.opt("at_ms") as? Number ?: continue
                    if (label.isNotEmpty()) {
                        out.events += label to atNum.toLong()
                    }
                }
            }
            return out
        }

        fun load(file: File): HaApplianceLog {
            if (!file.isFile) return HaApplianceLog()
            val text = try {
                file.readText(Charsets.UTF_8)
            } catch (_: Exception) {
                return HaApplianceLog()
            }
            return fromJson(text)
        }

        fun save(file: File, log: HaApplianceLog): Boolean = try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(log.toJson(), Charsets.UTF_8)
            if (file.exists() && !file.delete()) false else tmp.renameTo(file)
        } catch (_: Exception) {
            false
        }
    }
}

/** Builds daily climate + appliance summary lines and evaluates trigger time. */
object HaDailySummary {
    private fun isHumidityEntityId(entityId: String): Boolean {
        val lower = entityId.trim().lowercase(Locale.US)
        return lower.contains("humid") || lower.contains("濕") || lower.contains("湿") ||
            lower.endsWith("_hum") || lower.endsWith("_rh")
    }

    /**
     * Builds today's summary lines:
     * - Each room's today temperature min–max and humidity min–max (when samples exist today)
     * - Each appliance finish event today (`"洗衣機 14:05 完成"` / `"Washer finished at 14:05"`),
     *   or `"今日家電：無"` / `"Appliances today: none"` when none occurred.
     */
    fun build(
        history: HaClimateHistory,
        rooms: Map<String, List<String>>,
        log: List<Pair<String, Long>>,
        nowMs: Long,
        zone: ZoneId,
        chinese: Boolean,
    ): List<String> {
        val zdt = Instant.ofEpochMilli(nowMs).atZone(zone)
        val today = zdt.toLocalDate()
        val startOfDayMs = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val lines = mutableListOf<String>()

        for ((roomName, entityIds) in rooms) {
            val tempValues = mutableListOf<Double>()
            val humValues = mutableListOf<Double>()
            for (id in entityIds) {
                val todaySamples = history.series(id, nowMs)
                    .filter { it.atMs in startOfDayMs..nowMs }
                    .map { it.value }
                if (todaySamples.isEmpty()) continue
                if (isHumidityEntityId(id)) {
                    humValues += todaySamples
                } else {
                    tempValues += todaySamples
                }
            }
            val tempMm = HaSparkline.minMax(tempValues)
            val humMm = HaSparkline.minMax(humValues)
            if (tempMm == null && humMm == null) continue

            val parts = mutableListOf<String>()
            if (tempMm != null) {
                val tMin = String.format(Locale.US, "%.1f", tempMm.first)
                val tMax = String.format(Locale.US, "%.1f", tempMm.second)
                parts += if (chinese) "溫度 $tMin°–$tMax°" else "Temp $tMin°–$tMax°"
            }
            if (humMm != null) {
                val hMin = humMm.first.roundToInt()
                val hMax = humMm.second.roundToInt()
                parts += if (chinese) "濕度 $hMin%–$hMax%" else "Humidity $hMin%–$hMax%"
            }
            val sep = if (chinese) "，" else ", "
            val colon = if (chinese) "：" else ": "
            lines += roomName.trim() + colon + parts.joinToString(sep)
        }

        val todayEvents = log
            .filter { (_, atMs) -> Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate() == today }
            .sortedBy { it.second }

        if (todayEvents.isEmpty()) {
            lines += if (chinese) "今日家電：無" else "Appliances today: none"
        } else {
            for ((label, atMs) in todayEvents) {
                val localTime = Instant.ofEpochMilli(atMs).atZone(zone).toLocalTime()
                val hm = String.format(Locale.US, "%02d:%02d", localTime.hour, localTime.minute)
                lines += if (chinese) "$label $hm 完成" else "$label finished at $hm"
            }
        }
        return lines
    }

    /**
     * Returns true when [spec] (`"HH:mm"`) has been reached today in [zone] and [lastShownDay] is
     * not today's ISO date (`"yyyy-MM-dd"`). Invalid [spec] returns false.
     */
    fun isDue(spec: String, lastShownDay: String?, nowMs: Long, zone: ZoneId): Boolean {
        val (targetHour, targetMin) = HaDailySummaryConfig.parseTime(spec) ?: return false
        val zdt = Instant.ofEpochMilli(nowMs).atZone(zone)
        val today = zdt.toLocalDate().toString()
        if (lastShownDay == today) return false
        val nowMinutes = zdt.hour * 60 + zdt.minute
        val targetMinutes = targetHour * 60 + targetMin
        return nowMinutes >= targetMinutes
    }
}
