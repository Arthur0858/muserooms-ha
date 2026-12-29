package io.github.muserooms.ha

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class HaX100Round3Test {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val minMs = 60_000L
    private val hourMs = 60L * minMs
    private val utc = ZoneId.of("UTC")
    private val taipei = ZoneId.of("Asia/Taipei")

    private fun entity(
        id: String,
        state: String,
        name: String = id.substringAfter('.'),
        unit: String = "°C",
        deviceClass: String = "temperature",
        lastChangedMillis: Long? = null,
    ) = HaEntity(id, state, name, unit, deviceClass, lastChangedMillis)

    // ---- HaClimateHistory ----

    @Test fun historySameBucketKeepsLatestSample() {
        val h = HaClimateHistory(windowMs = 24 * hourMs, bucketMs = 5 * minMs)
        val base = 1_700_000_000_000L - (1_700_000_000_000L % (5 * minMs))
        h.add("sensor.t", base + 10_000L, 21.0)
        h.add("sensor.t", base + 120_000L, 22.5)
        h.add("sensor.t", base + 60_000L, 21.5) // older than 120_000L in same bucket, ignored
        val s = h.series("sensor.t", base + 200_000L)
        assertEquals(1, s.size)
        assertEquals(base + 120_000L, s[0].atMs)
        assertEquals(22.5, s[0].value, 1e-6)
    }

    @Test fun historyEvictsPointsOutsideWindow() {
        val h = HaClimateHistory(windowMs = 2 * hourMs, bucketMs = 5 * minMs)
        val t0 = 1_700_000_000_000L
        h.add("sensor.t", t0, 20.0)
        h.add("sensor.t", t0 + hourMs, 21.0)
        h.add("sensor.t", t0 + 3 * hourMs, 23.0) // pushes t0 outside 2h window
        val s = h.series("sensor.t", t0 + 3 * hourMs)
        assertEquals(listOf(21.0, 23.0), s.map { it.value })
    }

    @Test fun historyRespectsMaxPointsPerEntity() {
        val h = HaClimateHistory(windowMs = 20 * minMs, bucketMs = 5 * minMs) // max 4 points
        val base = 1_700_000_000_000L - (1_700_000_000_000L % (5 * minMs))
        for (i in 0..7) {
            h.add("sensor.t", base + i * 5 * minMs, 20.0 + i)
        }
        val s = h.series("sensor.t", base + 7 * 5 * minMs)
        assertTrue(s.size <= 4)
        assertEquals(27.0, s.last().value, 1e-6)
    }

    @Test fun historyAddStateSkipsNonNumericAndUsesLastChangedOrNow() {
        val h = HaClimateHistory()
        val now = 1_700_000_000_000L
        h.addState(entity("sensor.a", "unavailable"), now)
        h.addState(entity("sensor.a", "unknown"), now)
        h.addState(entity("sensor.a", "NaN"), now)
        assertTrue(h.entities().isEmpty())

        val lc = now - 10 * minMs
        h.addState(entity("sensor.a", "24.3", lastChangedMillis = lc), now)
        h.addState(entity("sensor.b", "55", unit = "%", deviceClass = "humidity", lastChangedMillis = null), now)
        assertEquals(setOf("sensor.a", "sensor.b"), h.entities())
        assertEquals(lc, h.series("sensor.a", now).single().atMs)
        assertEquals(now, h.series("sensor.b", now).single().atMs)
    }

    @Test fun historyGapsIncludesLeadingInteriorAndTrailingGaps() {
        val h = HaClimateHistory(windowMs = 4 * hourMs, bucketMs = 5 * minMs)
        val now = 1_700_000_000_000L
        val start = now - 4 * hourMs
        // Points at start+1h, start+1h10m, start+2h30m
        h.add("sensor.t", start + hourMs, 21.0)
        h.add("sensor.t", start + hourMs + 10 * minMs, 21.5)
        h.add("sensor.t", start + 2 * hourMs + 30 * minMs, 22.0)

        val gaps = h.gaps("sensor.t", now, minGapMs = 30 * minMs)
        assertEquals(3, gaps.size)
        assertEquals(start..(start + hourMs), gaps[0])
        assertEquals((start + hourMs + 10 * minMs)..(start + 2 * hourMs + 30 * minMs), gaps[1])
        assertEquals((start + 2 * hourMs + 30 * minMs)..now, gaps[2])
    }

    @Test fun historyGapsReturnsFullWindowWhenEntityHasNoSamples() {
        val h = HaClimateHistory(windowMs = 2 * hourMs, bucketMs = 5 * minMs)
        val now = 1_700_000_000_000L
        val gaps = h.gaps("sensor.missing", now, minGapMs = 30 * minMs)
        assertEquals(listOf((now - 2 * hourMs)..now), gaps)
    }

    @Test fun historyGapsEmptyWhenContinuouslyCovered() {
        val h = HaClimateHistory(windowMs = 1 * hourMs, bucketMs = 5 * minMs)
        val now = 1_700_000_000_000L
        val start = now - hourMs
        var t = start
        while (t <= now) {
            h.add("sensor.t", t, 22.0)
            t += 10 * minMs
        }
        assertTrue(h.gaps("sensor.t", now, minGapMs = 30 * minMs).isEmpty())
    }

    @Test fun historyJsonRoundTripAndFileSaveLoad() {
        val h = HaClimateHistory()
        val now = 1_700_000_000_000L
        h.add("sensor.living_t", now - 20 * minMs, 23.4)
        h.add("sensor.living_t", now - 5 * minMs, 23.8)
        h.add("sensor.living_h", now - 5 * minMs, 56.0)

        val restored = HaClimateHistory.fromJson(h.toJson())
        assertEquals(h.entities(), restored.entities())
        assertEquals(h.series("sensor.living_t", now), restored.series("sensor.living_t", now))
        assertEquals(h.series("sensor.living_h", now), restored.series("sensor.living_h", now))

        val file = File(tempFolder.root, "ha/climate-history.json")
        assertTrue(HaClimateHistory.save(file, h))
        val loaded = HaClimateHistory.load(file)
        assertEquals(h.series("sensor.living_t", now), loaded.series("sensor.living_t", now))
    }

    @Test fun historyFromJsonBadOrWrongVersionReturnsEmpty() {
        assertTrue(HaClimateHistory.fromJson("{not json").entities().isEmpty())
        assertTrue(HaClimateHistory.fromJson("""{"version":99,"series":{"a":[[1000,22.0]]}}""").entities().isEmpty())
        assertTrue(HaClimateHistory.load(File(tempFolder.root, "does-not-exist.json")).entities().isEmpty())
    }

    // ---- HaHistoryApi ----

    @Test fun historyApiUrlFormatsUtcIsoAndParams() {
        val startMs = Instant.parse("2026-12-30T00:00:00Z").toEpochMilli()
        val url = HaHistoryApi.historyUrl(
            "http://ha.local:8123/",
            startMs,
            listOf("sensor.living_temp", "sensor.living_hum"),
        )
        assertEquals(
            "http://ha.local:8123/api/history/period/2026-12-30T00:00:00Z?filter_entity_id=sensor.living_temp,sensor.living_hum&minimal_response&no_attributes",
            url,
        )
    }

    @Test fun historyApiParseMinimalResponseMultipleEntities() {
        val body = """
            [
              [
                {"entity_id": "sensor.living_temp", "state": "22.5", "last_changed": "2026-12-30T01:00:00+00:00"},
                {"state": "23.0", "last_changed": "2026-12-30T01:15:00Z"}
              ],
              [
                {"entity_id": "sensor.living_hum", "state": "58", "last_changed": "2026-12-30T01:00:00Z"},
                {"state": "60.5", "last_changed": "2026-12-30T01:30:00Z"}
              ]
            ]
        """.trimIndent()
        val parsed = HaHistoryApi.parse(body)
        assertEquals(setOf("sensor.living_temp", "sensor.living_hum"), parsed.keys)
        assertEquals(2, parsed["sensor.living_temp"]?.size)
        assertEquals(22.5, parsed["sensor.living_temp"]!![0].value, 1e-6)
        assertEquals(23.0, parsed["sensor.living_temp"]!![1].value, 1e-6)
        assertEquals(Instant.parse("2026-12-30T01:15:00Z").toEpochMilli(), parsed["sensor.living_temp"]!![1].atMs)
        assertEquals(listOf(58.0, 60.5), parsed["sensor.living_hum"]!!.map { it.value })
    }

    @Test fun historyApiParseSkipsNonNumericAndInvalidTimestamps() {
        val body = """
            [
              [
                {"entity_id": "sensor.temp", "state": "unavailable", "last_changed": "2026-12-30T01:00:00Z"},
                {"state": "unknown", "last_changed": "2026-12-30T01:05:00Z"},
                {"state": "24.1", "last_changed": "not-a-timestamp"},
                {"state": "24.2", "last_changed": "2026-12-30T01:10:00Z"}
              ]
            ]
        """.trimIndent()
        val parsed = HaHistoryApi.parse(body)
        assertEquals(1, parsed["sensor.temp"]?.size)
        assertEquals(24.2, parsed["sensor.temp"]!![0].value, 1e-6)
    }

    @Test fun historyApiParseBadJsonReturnsEmptyMap() {
        assertTrue(HaHistoryApi.parse("not json").isEmpty())
        assertTrue(HaHistoryApi.parse("{}").isEmpty())
        assertTrue(HaHistoryApi.parse("[]").isEmpty())
    }

    // ---- HaSparkline ----

    @Test fun sparklineBlocksEmptyAndZeroWidth() {
        assertEquals("", HaSparkline.blocks(emptyList(), 12))
        assertEquals("", HaSparkline.blocks(listOf(1.0, 2.0), 0))
        assertEquals("", HaSparkline.blocks(listOf(Double.NaN), 6))
    }

    @Test fun sparklineBlocksConstantUsesMiddleBlock() {
        assertEquals("▄▄▄▄▄▄", HaSparkline.blocks(listOf(22.0, 22.0, 22.0), 6))
        assertEquals("▄▄▄▄", HaSparkline.blocks(listOf(25.0), 4))
    }

    @Test fun sparklineBlocksMonotonicRisingAndFalling() {
        val rising = HaSparkline.blocks((0..7).map { it.toDouble() }, 8)
        assertEquals("▁▂▃▄▅▆▇█", rising)
        val falling = HaSparkline.blocks((7 downTo 0).map { it.toDouble() }, 8)
        assertEquals("█▇▆▅▄▃▂▁", falling)
    }

    @Test fun sparklineBlocksResamplesDownAndUpToWidth() {
        val down = HaSparkline.blocks((0..99).map { it.toDouble() }, 12)
        assertEquals(12, down.length)
        assertEquals('▁', down.first())
        assertEquals('█', down.last())

        val up = HaSparkline.blocks(listOf(0.0, 10.0), 5)
        assertEquals(5, up.length)
        assertEquals('▁', up.first())
        assertEquals('█', up.last())
    }

    @Test fun sparklineTrendRisingSteadyFalling() {
        val earlier = List(12) { 20.0 }
        val risingRecent = List(12) { 21.0 }
        val fallingRecent = List(12) { 19.0 }
        val steadyRecent = List(12) { 20.1 }

        assertEquals(1, HaSparkline.trend(earlier + risingRecent, 0.3))
        assertEquals(-1, HaSparkline.trend(earlier + fallingRecent, 0.3))
        assertEquals(0, HaSparkline.trend(earlier + steadyRecent, 0.3))
        assertEquals(0, HaSparkline.trend(listOf(20.0), 0.3))
        assertEquals(0, HaSparkline.trend(emptyList(), 0.3))
    }

    @Test fun sparklineTrendTwoSegmentOverload() {
        assertEquals(1, HaSparkline.trend(listOf(20.0, 20.2), listOf(21.0, 21.2), 0.5))
        assertEquals(-1, HaSparkline.trend(listOf(22.0, 22.0), listOf(21.0, 21.0), 0.5))
        assertEquals(0, HaSparkline.trend(listOf(22.0), listOf(22.2), 0.5))
        assertEquals(0, HaSparkline.trend(emptyList(), listOf(22.0), 0.5))
    }

    @Test fun sparklineArrowAndMinMax() {
        assertEquals("↑", HaSparkline.arrow(1))
        assertEquals("→", HaSparkline.arrow(0))
        assertEquals("↓", HaSparkline.arrow(-1))

        assertNull(HaSparkline.minMax(emptyList()))
        assertNull(HaSparkline.minMax(listOf(Double.NaN, Double.POSITIVE_INFINITY)))
        assertEquals(18.5 to 26.2, HaSparkline.minMax(listOf(22.0, 18.5, 26.2, 21.0)))
    }

    // ---- HaStatus.lineWithTrends ----

    @Test fun statusLineWithTrendsAddsArrowOnlyNotSparkline() {
        val h = HaClimateHistory()
        val now = 1_700_000_000_000L
        for (i in 0 until 12) h.add("sensor.living_temp", now - (24 - i) * 5 * minMs, 20.0)
        for (i in 0 until 12) h.add("sensor.living_temp", now - (12 - i) * 5 * minMs, 22.5)

        val states = listOf(
            entity("sensor.living_temp", "22.5", "Living Temperature", "°C", "temperature"),
            entity("sensor.living_hum", "58", "Living Humidity", "%", "humidity"),
        )
        val lineOn = HaStatus.lineWithTrends(states, HaDashboardConfig(trends = true), history = h, nowMs = now)
        assertTrue(lineOn.contains("↑"))
        assertFalse(lineOn.contains("▁"))
        assertFalse(lineOn.contains("█"))

        val lineOff = HaStatus.lineWithTrends(states, HaDashboardConfig(trends = false), history = h, nowMs = now)
        assertFalse(lineOff.contains("↑"))
    }

    // ---- HaApplianceLog ----

    @Test fun applianceLogRecordsAndClearsAcrossDayBoundary() {
        val log = HaApplianceLog()
        val day1 = ZonedDateTime.of(2026, 12, 30, 14, 5, 0, 0, taipei).toInstant().toEpochMilli()
        val day1Later = ZonedDateTime.of(2026, 12, 30, 18, 0, 0, 0, taipei).toInstant().toEpochMilli()
        val day2 = ZonedDateTime.of(2026, 12, 31, 8, 0, 0, 0, taipei).toInstant().toEpochMilli()

        log.record("洗衣機", day1, taipei)
        assertEquals(listOf("洗衣機" to day1), log.entries(day1Later, taipei))
        // Next day: entries clears and returns empty
        assertTrue(log.entries(day2, taipei).isEmpty())
    }

    @Test fun applianceLogJsonAndFileRoundTrip() {
        val log = HaApplianceLog()
        val t1 = ZonedDateTime.of(2026, 12, 30, 14, 5, 0, 0, taipei).toInstant().toEpochMilli()
        val t2 = ZonedDateTime.of(2026, 12, 30, 16, 20, 0, 0, taipei).toInstant().toEpochMilli()
        log.record("洗衣機", t1, taipei)
        log.record("烘衣機", t2, taipei)

        val restored = HaApplianceLog.fromJson(log.toJson())
        assertEquals(listOf("洗衣機" to t1, "烘衣機" to t2), restored.entries(t2, taipei))

        val file = File(tempFolder.root, "ha/appliance-log.json")
        assertTrue(HaApplianceLog.save(file, log))
        val loaded = HaApplianceLog.load(file)
        assertEquals(listOf("洗衣機" to t1, "烘衣機" to t2), loaded.entries(t2, taipei))

        assertTrue(HaApplianceLog.fromJson("bad json").entries(t2, taipei).isEmpty())
    }

    // ---- HaDailySummary ----

    @Test fun dailySummaryBuildChineseWithRoomsAndAppliances() {
        val h = HaClimateHistory()
        val morning = ZonedDateTime.of(2026, 12, 30, 8, 0, 0, 0, taipei).toInstant().toEpochMilli()
        val afternoon = ZonedDateTime.of(2026, 12, 30, 14, 5, 0, 0, taipei).toInstant().toEpochMilli()
        val evening = ZonedDateTime.of(2026, 12, 30, 21, 30, 0, 0, taipei).toInstant().toEpochMilli()
        h.add("sensor.living_temp", morning, 20.5)
        h.add("sensor.living_temp", afternoon, 25.0)
        h.add("sensor.living_humidity", morning, 52.0)
        h.add("sensor.living_humidity", afternoon, 64.0)

        val lines = HaDailySummary.build(
            history = h,
            rooms = linkedMapOf("客廳" to listOf("sensor.living_temp", "sensor.living_humidity")),
            log = listOf("洗衣機" to afternoon),
            nowMs = evening,
            zone = taipei,
            chinese = true,
        )
        assertEquals(2, lines.size)
        assertEquals("客廳：溫度 20.5°–25.0°，濕度 52%–64%", lines[0])
        assertEquals("洗衣機 14:05 完成", lines[1])
    }

    @Test fun dailySummaryBuildChineseNoAppliances() {
        val h = HaClimateHistory()
        val evening = ZonedDateTime.of(2026, 12, 30, 21, 30, 0, 0, taipei).toInstant().toEpochMilli()
        val lines = HaDailySummary.build(h, emptyMap(), emptyList(), evening, taipei, chinese = true)
        assertEquals(listOf("今日家電：無"), lines)
    }

    @Test fun dailySummaryBuildEnglishWithRoomsAndNoAppliances() {
        val h = HaClimateHistory()
        val t1 = ZonedDateTime.of(2026, 12, 30, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
        val t2 = ZonedDateTime.of(2026, 12, 30, 15, 0, 0, 0, utc).toInstant().toEpochMilli()
        val now = ZonedDateTime.of(2026, 12, 30, 21, 30, 0, 0, utc).toInstant().toEpochMilli()
        h.add("sensor.bedroom_temperature", t1, 19.0)
        h.add("sensor.bedroom_temperature", t2, 23.5)
        h.add("sensor.bedroom_humidity", t1, 45.0)
        h.add("sensor.bedroom_humidity", t2, 55.0)

        val lines = HaDailySummary.build(
            history = h,
            rooms = linkedMapOf("Bedroom" to listOf("sensor.bedroom_temperature", "sensor.bedroom_humidity")),
            log = emptyList(),
            nowMs = now,
            zone = utc,
            chinese = false,
        )
        assertEquals(2, lines.size)
        assertEquals("Bedroom: Temp 19.0°–23.5°, Humidity 45%–55%", lines[0])
        assertEquals("Appliances today: none", lines[1])
    }

    @Test fun dailySummaryBuildEnglishWithApplianceFinish() {
        val h = HaClimateHistory()
        val finish = ZonedDateTime.of(2026, 12, 30, 14, 5, 0, 0, utc).toInstant().toEpochMilli()
        val now = ZonedDateTime.of(2026, 12, 30, 21, 30, 0, 0, utc).toInstant().toEpochMilli()
        val lines = HaDailySummary.build(h, emptyMap(), listOf("Washer" to finish), now, utc, chinese = false)
        assertEquals(listOf("Washer finished at 14:05"), lines)
    }

    @Test fun dailySummaryIsDueAllBranches() {
        val before = ZonedDateTime.of(2026, 12, 30, 21, 29, 0, 0, taipei).toInstant().toEpochMilli()
        val exact = ZonedDateTime.of(2026, 12, 30, 21, 30, 0, 0, taipei).toInstant().toEpochMilli()
        val after = ZonedDateTime.of(2026, 12, 30, 22, 0, 0, 0, taipei).toInstant().toEpochMilli()

        assertFalse(HaDailySummary.isDue("21:30", null, before, taipei))
        assertTrue(HaDailySummary.isDue("21:30", null, exact, taipei))
        assertTrue(HaDailySummary.isDue("21:30", "2026-12-29", after, taipei))
        assertFalse(HaDailySummary.isDue("21:30", "2026-12-30", exact, taipei))
        assertFalse(HaDailySummary.isDue("21:30", "2026-12-30", after, taipei))
        assertFalse(HaDailySummary.isDue("25:99", null, after, taipei))
        assertFalse(HaDailySummary.isDue("", null, after, taipei))
    }

    // ---- Config, Transfer & Round-trip ----

    @Test fun configDefaultsForTrendsAndDailySummary() {
        val cfg = HaDashboardConfig.EMPTY
        assertTrue(cfg.trends)
        assertEquals(HaDailySummaryConfig(enabled = false, time = "21:30", speak = false), cfg.dailySummary)
    }

    @Test fun configParseValidAndBadDailySummaryTime() {
        val valid = HaDashboardConfig.parse(
            """{"trends": false, "daily_summary": {"enabled": true, "time": "9:05", "speak": true}}""",
        )
        assertFalse(valid.trends)
        assertTrue(valid.dailySummary.enabled)
        assertEquals("09:05", valid.dailySummary.time)
        assertTrue(valid.dailySummary.speak)

        val badTime = HaDashboardConfig.parse(
            """{"daily_summary": {"enabled": true, "time": "99:99", "speak": false}}""",
        )
        assertTrue(badTime.dailySummary.enabled)
        assertEquals("21:30", badTime.dailySummary.time)
    }

    @Test fun configTransferExportAndImportRoundTrip() {
        val cfg = HaDashboardConfig(
            trends = false,
            dailySummary = HaDailySummaryConfig(enabled = true, time = "20:45", speak = true),
        )
        val exported = HaConfigTransfer.exportJson(cfg)
        val obj = JSONObject(exported)
        assertFalse(obj.getBoolean("trends"))
        assertNotNull(obj.optJSONObject("daily_summary"))

        val imported = HaConfigTransfer.validateAndSanitize(exported)
        assertTrue(imported.ok)
        assertFalse(imported.config.trends)
        assertEquals(cfg.dailySummary, imported.config.dailySummary)
    }

    @Test fun configTransferRejectsInvalidTypesForNewFields() {
        val badTrends = HaConfigTransfer.validateAndSanitize("""{"trends": "yes"}""")
        assertFalse(badTrends.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badTrends.error)

        val badSummary = HaConfigTransfer.validateAndSanitize("""{"daily_summary": "21:30"}""")
        assertFalse(badSummary.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badSummary.error)

        val badSpeak = HaConfigTransfer.validateAndSanitize("""{"daily_summary": {"speak": 1}}""")
        assertFalse(badSpeak.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badSpeak.error)
    }

    // ---- Editor setTrends & setDailySummary ----

    @Test fun editorSetTrendsSupportsUndo() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        assertTrue(editor.config.trends)
        assertFalse(editor.setTrends(true)) // no-op
        assertTrue(editor.setTrends(false))
        assertFalse(editor.config.trends)
        assertTrue(editor.dirty)
        assertTrue(editor.canUndo)
        assertTrue(editor.undo())
        assertTrue(editor.config.trends)
    }

    @Test fun editorSetDailySummaryValidatesTimeAndSupportsUndo() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        assertFalse(editor.setDailySummary(true, "bad", false))
        assertFalse(editor.setDailySummary(true, "24:00", false))
        assertFalse(editor.setDailySummary(true, "12:60", false))
        assertFalse(editor.dirty)

        assertTrue(editor.setDailySummary(true, "8:05", true))
        assertEquals(HaDailySummaryConfig(enabled = true, time = "08:05", speak = true), editor.config.dailySummary)
        assertTrue(editor.validate().isEmpty())

        assertTrue(editor.undo())
        assertEquals(HaDailySummaryConfig(), editor.config.dailySummary)
    }

    @Test fun configSaveAndLoadPreservesTrendsAndDailySummary() {
        val file = File(tempFolder.root, "ha/dashboard.json")
        val cfg = HaDashboardConfig(
            trends = false,
            dailySummary = HaDailySummaryConfig(enabled = true, time = "22:15", speak = true),
        )
        assertTrue(HaDashboardConfig.save(file, cfg))
        val loaded = HaDashboardConfig.load(file)
        assertFalse(loaded.trends)
        assertEquals(cfg.dailySummary, loaded.dailySummary)
    }
}
