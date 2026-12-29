package io.github.muserooms.ha

import android.view.MotionEvent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class HaX100Round5Test {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val minMs = 60_000L
    private val utc = ZoneId.of("UTC")

    private fun entity(id: String, state: String, lastChangedMs: Long? = null) = HaEntity(
        entityId = id,
        state = state,
        name = id.substringAfter('.'),
        unit = "",
        deviceClass = "",
        lastChangedMillis = lastChangedMs,
    )

    // ---- A. Power-save host touch tracking ----

    @Test fun touchActionClassificationCoversDownUpPointerDownMoveCancelAndOthers() {
        assertEquals(HaPowerSave.TouchActivity.IMMEDIATE, HaPowerSave.classifyTouchAction(MotionEvent.ACTION_DOWN))
        assertEquals(HaPowerSave.TouchActivity.IMMEDIATE, HaPowerSave.classifyTouchAction(MotionEvent.ACTION_UP))
        assertEquals(HaPowerSave.TouchActivity.IMMEDIATE, HaPowerSave.classifyTouchAction(MotionEvent.ACTION_POINTER_DOWN))
        assertEquals(HaPowerSave.TouchActivity.THROTTLED, HaPowerSave.classifyTouchAction(MotionEvent.ACTION_MOVE))
        assertEquals(HaPowerSave.TouchActivity.IGNORE, HaPowerSave.classifyTouchAction(MotionEvent.ACTION_CANCEL))
        assertEquals(HaPowerSave.TouchActivity.IGNORE, HaPowerSave.classifyTouchAction(MotionEvent.ACTION_HOVER_MOVE))
        assertEquals(HaPowerSave.TouchActivity.IGNORE, HaPowerSave.classifyTouchAction(MotionEvent.ACTION_OUTSIDE))
    }

    @Test fun touchMoveThrottlingWithinAndAtThreshold() {
        val t0 = 1_700_000_000_000L
        // First MOVE with no prior timestamp is recorded
        assertTrue(HaPowerSave.shouldRecordTouch(MotionEvent.ACTION_MOVE, t0, 0L))
        // Within 1000ms -> throttled
        assertFalse(HaPowerSave.shouldRecordTouch(MotionEvent.ACTION_MOVE, t0 + 999L, t0))
        assertEquals(t0, HaPowerSave.recordTouch(MotionEvent.ACTION_MOVE, t0 + 500L, t0))
        // At 1000ms -> recorded
        assertTrue(HaPowerSave.shouldRecordTouch(MotionEvent.ACTION_MOVE, t0 + 1_000L, t0))
        assertEquals(t0 + 1_000L, HaPowerSave.recordTouch(MotionEvent.ACTION_MOVE, t0 + 1_000L, t0))
    }

    @Test fun touchMoveBackwardClockAdoptsNewTime() {
        val t0 = 1_700_000_010_000L
        val earlier = t0 - 5_000L
        assertTrue(HaPowerSave.shouldRecordTouch(MotionEvent.ACTION_MOVE, earlier, t0))
        assertEquals(earlier, HaPowerSave.recordTouch(MotionEvent.ACTION_MOVE, earlier, t0))
    }

    @Test fun touchDownUpPointerDownImmediateEvenWithinThrottleAndBackwardClock() {
        val t0 = 1_700_000_000_000L
        assertEquals(t0 + 10L, HaPowerSave.recordTouch(MotionEvent.ACTION_DOWN, t0 + 10L, t0))
        assertEquals(t0 + 20L, HaPowerSave.recordTouch(MotionEvent.ACTION_UP, t0 + 20L, t0))
        assertEquals(t0 + 30L, HaPowerSave.recordTouch(MotionEvent.ACTION_POINTER_DOWN, t0 + 30L, t0))
        assertEquals(t0 - 500L, HaPowerSave.recordTouch(MotionEvent.ACTION_DOWN, t0 - 500L, t0))
    }

    @Test fun touchCancelAndHoverIgnoredLeavingTimestampUnchanged() {
        val t0 = 1_700_000_000_000L
        assertFalse(HaPowerSave.shouldRecordTouch(MotionEvent.ACTION_CANCEL, t0 + 5_000L, t0))
        assertEquals(t0, HaPowerSave.recordTouch(MotionEvent.ACTION_CANCEL, t0 + 5_000L, t0))
        assertEquals(t0, HaPowerSave.recordTouch(MotionEvent.ACTION_HOVER_MOVE, t0 + 5_000L, t0))
    }

    @Test fun hostTouchResetsPowerSaveIdleTimer() {
        val cfg = HaPowerSaveConfig(enabled = true, idleMinutes = 5, brightness = 0.15f)
        val t0 = 1_700_000_000_000L
        // Idle for 5 minutes -> enters power save
        assertTrue(HaPowerSave.shouldEnterPowerSave(cfg, t0 + 5 * minMs, t0, "", 12 * 60, panelOpen = false))
        // Host touch at 4 min 30 s resets timestamp -> at 5 min still bright
        val touchedAt = HaPowerSave.recordTouch(MotionEvent.ACTION_DOWN, t0 + 4 * minMs + 30_000L, t0)
        assertFalse(HaPowerSave.shouldEnterPowerSave(cfg, t0 + 5 * minMs, touchedAt, "", 12 * 60, panelOpen = false))
        // 5 minutes after the host touch -> enters power save again
        assertTrue(HaPowerSave.shouldEnterPowerSave(cfg, touchedAt + 5 * minMs, touchedAt, "", 12 * 60, panelOpen = false))
    }

    @Test fun hostTouchQuietHoursWakeGraceAndReentry() {
        val cfg = HaPowerSaveConfig(enabled = true, idleMinutes = 10, brightness = 0.12f)
        val t0 = 1_700_000_000_000L
        val quiet = "23:00-06:00"
        val quietMinute = 23 * 60 + 30
        val touchedAt = HaPowerSave.recordTouch(MotionEvent.ACTION_DOWN, t0, t0 - 10 * minMs)
        // Within 60s quiet wake grace -> stays awake
        assertFalse(HaPowerSave.shouldEnterPowerSave(cfg, touchedAt + 59_000L, touchedAt, quiet, quietMinute, panelOpen = false))
        // At 60s quiet wake grace -> re-enters power save
        assertTrue(HaPowerSave.shouldEnterPowerSave(cfg, touchedAt + 60_000L, touchedAt, quiet, quietMinute, panelOpen = false))
    }

    // ---- B. Widget follows dashboard theme & text scale ----

    @Test fun widgetStyleAllThemesHaveDistinctDrawablesAndSufficientContrast() {
        val modes = listOf(
            HaTheme.DARK_MODE,
            HaTheme.LIGHT_MODE,
            HaTheme.HIGH_CONTRAST_MODE,
            HaTheme.NIGHT_AMBER_MODE,
        )
        val drawables = HashSet<Int>()
        for (m in modes) {
            val style = HaWidgetStyle.forConcrete(m, HaTheme.TEXT_SCALE_NORMAL, followDisplay = true)
            assertEquals(m, style.themeMode)
            drawables += HaWidgetStyle.backgroundDrawableRes(m)
            val minContrast = if (m == HaTheme.HIGH_CONTRAST_MODE) 7.0 else 4.5
            assertTrue("$m primary contrast", HaTheme.contrastRatio(style.primaryTextColor, style.bgColor) >= minContrast)
            assertTrue("$m secondary contrast", HaTheme.contrastRatio(style.secondaryTextColor, style.bgColor) >= minContrast)
            assertTrue("$m accent contrast", HaTheme.contrastRatio(style.accentTextColor, style.bgColor) >= minContrast)
        }
        assertEquals(4, drawables.size)
    }

    @Test fun widgetStyleAutoFollowsSystemNightFlag() {
        val cfg = HaDashboardConfig(theme = HaTheme.AUTO, widget = HaWidgetConfig(enabled = true, privacy = false, followDisplay = true))
        val darkStyle = HaWidgetStyle.resolve(cfg, minuteOfDay = 12 * 60, systemNight = true)
        val lightStyle = HaWidgetStyle.resolve(cfg, minuteOfDay = 12 * 60, systemNight = false)
        assertEquals(HaTheme.DARK_MODE, darkStyle.themeMode)
        assertEquals(HaTheme.LIGHT_MODE, lightStyle.themeMode)
        assertNotEquals(darkStyle.bgColor, lightStyle.bgColor)
    }

    @Test fun widgetStyleNightThemeSwitchesDuringQuietHoursAndRestoresOutside() {
        val cfg = HaDashboardConfig(
            theme = HaTheme.LIGHT_MODE,
            nightTheme = HaTheme.NIGHT_AMBER_MODE,
            quietHours = "23:00-06:00",
            widget = HaWidgetConfig(enabled = true, privacy = false, followDisplay = true),
        )
        val nightStyle = HaWidgetStyle.resolve(cfg, minuteOfDay = 23 * 60 + 30, systemNight = false)
        val dayStyle = HaWidgetStyle.resolve(cfg, minuteOfDay = 10 * 60, systemNight = false)
        assertEquals(HaTheme.NIGHT_AMBER_MODE, nightStyle.themeMode)
        assertEquals(HaTheme.LIGHT_MODE, dayStyle.themeMode)
    }

    @Test fun widgetStyleTextScaleMultipliesAllFontSizes() {
        val normal = HaWidgetStyle.forConcrete(HaTheme.DARK_MODE, HaTheme.TEXT_SCALE_NORMAL)
        val large = HaWidgetStyle.forConcrete(HaTheme.DARK_MODE, HaTheme.TEXT_SCALE_LARGE)
        val extra = HaWidgetStyle.forConcrete(HaTheme.DARK_MODE, HaTheme.TEXT_SCALE_EXTRA_LARGE)

        assertEquals(14f, normal.titleSp, 1e-4f)
        assertEquals(14f * 1.3f, large.titleSp, 1e-4f)
        assertEquals(14f * 1.6f, extra.titleSp, 1e-4f)
        assertEquals(12f * 1.3f, large.statusSp, 1e-4f)
        assertEquals(12f * 1.6f, extra.appliancesSp, 1e-4f)
        assertEquals(12f * 1.6f, extra.climateSp, 1e-4f)
        assertEquals(11f * 1.6f, extra.updatedSp, 1e-4f)
    }

    @Test fun widgetStyleLargeAndExtraLargeReduceDisplayedLinesAndItems() {
        val t0 = 1_700_000_000_000L
        val snap = HaWidgetSnapshot(
            connected = true,
            appliances = listOf("洗衣機 運轉中", "洗碗機 運轉中", "烘衣機 運轉中"),
            climateSummary = "客廳 24.5°C · 臥室 23.0°C · 書房 25.0°C",
            updatedAtMs = t0,
            privacy = false,
            enabled = true,
        )
        val normalStyle = HaWidgetStyle.forConcrete(HaTheme.DARK_MODE, HaTheme.TEXT_SCALE_NORMAL)
        val largeStyle = HaWidgetStyle.forConcrete(HaTheme.DARK_MODE, HaTheme.TEXT_SCALE_LARGE)
        val extraStyle = HaWidgetStyle.forConcrete(HaTheme.DARK_MODE, HaTheme.TEXT_SCALE_EXTRA_LARGE)

        val dNormal = snap.toDisplay(t0 + 60_000L, HaLocale.ZH_TW, utc, normalStyle)
        val dLarge = snap.toDisplay(t0 + 60_000L, HaLocale.ZH_TW, utc, largeStyle)
        val dExtra = snap.toDisplay(t0 + 60_000L, HaLocale.ZH_TW, utc, extraStyle)

        assertEquals("洗衣機 運轉中 · 洗碗機 運轉中 · 烘衣機 運轉中", dNormal.appliancesText)
        assertEquals("客廳 24.5°C · 臥室 23.0°C · 書房 25.0°C", dNormal.climateText)
        assertTrue(dNormal.showClimate)

        assertEquals("洗衣機 運轉中 · 洗碗機 運轉中", dLarge.appliancesText)
        assertEquals("客廳 24.5°C · 臥室 23.0°C", dLarge.climateText)
        assertTrue(largeStyle.appliancesMaxLines < normalStyle.appliancesMaxLines)
        assertTrue(largeStyle.climateMaxLines < normalStyle.climateMaxLines)

        assertEquals("洗衣機 運轉中", dExtra.appliancesText)
        assertFalse(dExtra.showClimate)
        assertEquals("", dExtra.climateText)
    }

    @Test fun widgetStyleExtraLargeKeepsStaleIndicatorAndShowsClimateWhenNoAppliances() {
        val t0 = 1_700_000_000_000L
        val extraStyle = HaWidgetStyle.forConcrete(HaTheme.HIGH_CONTRAST_MODE, HaTheme.TEXT_SCALE_EXTRA_LARGE)
        val staleSnap = HaWidgetSnapshot(
            connected = true,
            appliances = emptyList(),
            climateSummary = "客廳 24.5°C · 臥室 23.0°C",
            updatedAtMs = t0,
            privacy = false,
            enabled = true,
        )
        val display = staleSnap.toDisplay(t0 + HaWidgetSnapshot.STALE_MS + 60_000L, HaLocale.ZH_TW, utc, extraStyle)
        assertTrue(display.statusLine.contains("過時"))
        assertTrue(display.showClimate)
        assertEquals("客廳 24.5°C", display.climateText)
    }

    @Test fun widgetStyleFollowDisplayFalseKeepsOriginalFixedAppearance() {
        val cfg = HaDashboardConfig(
            theme = HaTheme.LIGHT_MODE,
            nightTheme = HaTheme.NIGHT_AMBER_MODE,
            quietHours = "23:00-06:00",
            textScale = HaTheme.TEXT_SCALE_EXTRA_LARGE,
            widget = HaWidgetConfig(enabled = true, privacy = false, followDisplay = false),
        )
        val style = HaWidgetStyle.resolve(cfg, minuteOfDay = 23 * 60 + 30, systemNight = false)
        assertEquals(HaWidgetStyle.FIXED_DEFAULT, style)
        assertEquals(HaTheme.DARK_MODE, style.themeMode)
        assertEquals(HaTheme.TEXT_SCALE_NORMAL, style.textScale)
        assertEquals(HaWidgetStyle.BASE_TITLE_SP, style.titleSp, 1e-4f)
        assertEquals(HaWidgetSnapshot.MAX_APPLIANCES, style.maxAppliances)
    }

    @Test fun widgetSnapshotOldJsonWithoutStyleFieldsLoadsWithDefaults() {
        val oldJson = """
            {
              "version": 1,
              "connected": true,
              "appliances": ["洗衣機 運轉中"],
              "climate_summary": "客廳 24.5°C",
              "updated_at_ms": 1700000000000,
              "privacy": false,
              "enabled": true
            }
        """.trimIndent()
        val snap = HaWidgetSnapshot.fromJson(oldJson)
        assertNotNull(snap)
        assertEquals(HaTheme.DARK_MODE, snap!!.themeMode)
        assertEquals(HaTheme.TEXT_SCALE_NORMAL, snap.textScale)
        assertTrue(snap.followDisplay)
        assertEquals(listOf("洗衣機 運轉中"), snap.appliances)
    }

    @Test fun widgetSnapshotJsonRoundTripPreservesStyleFields() {
        val original = HaWidgetSnapshot(
            connected = true,
            appliances = listOf("洗碗機 已完成"),
            climateSummary = "客廳 23.0°C",
            updatedAtMs = 1_700_000_000_000L,
            privacy = false,
            enabled = true,
            themeMode = HaTheme.NIGHT_AMBER_MODE,
            textScale = HaTheme.TEXT_SCALE_LARGE,
            followDisplay = true,
        )
        val restored = HaWidgetSnapshot.fromJson(original.toJson())
        assertEquals(original, restored)
    }

    @Test fun widgetSnapshotStyleOnlyChangeTriggersPushUpdate() {
        val t0 = 1_700_000_000_000L
        val base = HaWidgetSnapshot(
            connected = true,
            appliances = listOf("洗衣機 運轉中"),
            climateSummary = "客廳 24.0°C",
            updatedAtMs = t0,
            privacy = false,
            enabled = true,
            themeMode = HaTheme.DARK_MODE,
            textScale = HaTheme.TEXT_SCALE_NORMAL,
            followDisplay = true,
        )
        val sameStyleLater = base.copy(updatedAtMs = t0 + 10_000L)
        assertTrue(base.contentEquals(sameStyleLater))
        assertFalse(HaWidgetSnapshot.shouldPushUpdate(base, sameStyleLater, t0, t0 + 10_000L, urgent = true))

        val themeChanged = base.copy(themeMode = HaTheme.LIGHT_MODE)
        assertFalse(base.contentEquals(themeChanged))
        assertTrue(HaWidgetSnapshot.shouldPushUpdate(base, themeChanged, t0, t0 + 5_000L, urgent = true))

        val scaleChanged = base.copy(textScale = HaTheme.TEXT_SCALE_LARGE)
        assertFalse(base.contentEquals(scaleChanged))
        assertTrue(HaWidgetSnapshot.shouldPushUpdate(base, scaleChanged, t0, t0 + 5_000L, urgent = true))

        val followChanged = base.copy(followDisplay = false)
        assertFalse(base.contentEquals(followChanged))
        assertTrue(HaWidgetSnapshot.shouldPushUpdate(base, followChanged, t0, t0 + 5_000L, urgent = true))
    }

    @Test fun widgetSnapshotPrivacyModeHidesHomeDataEvenWithStyleSet() {
        val cfg = HaDashboardConfig(
            appliances = listOf(HaAppliance("sensor.washer_status", "洗衣機")),
            theme = HaTheme.HIGH_CONTRAST_MODE,
            textScale = HaTheme.TEXT_SCALE_EXTRA_LARGE,
            widget = HaWidgetConfig(enabled = true, privacy = true, followDisplay = true),
        )
        val states = listOf(entity("sensor.washer_status", "running"))
        val snap = HaWidgetSnapshot.build(states, cfg, connected = true, nowMs = 1_700_000_000_000L)
        assertTrue(snap.privacy)
        assertTrue(snap.appliances.isEmpty())
        assertEquals("", snap.climateSummary)
        assertEquals(0L, snap.updatedAtMs)
        assertEquals(HaTheme.HIGH_CONTRAST_MODE, snap.themeMode)
        assertEquals(HaTheme.TEXT_SCALE_EXTRA_LARGE, snap.textScale)
        val json = snap.toJson()
        assertFalse(json.contains("洗衣機"))
        assertFalse(json.contains("running"))
        assertFalse(json.contains("sensor.washer_status"))
    }

    @Test fun widgetConfigFollowDisplayParseSaveTransferAndBadValueFallback() {
        // Missing follow_display defaults to true
        val parsedDefault = HaDashboardConfig.parse("""{"widget":{"enabled":true,"privacy":false}}""")
        assertTrue(parsedDefault.widget.followDisplay)

        // Bad type falls back to true on parse
        val parsedBad = HaDashboardConfig.parse("""{"widget":{"enabled":true,"privacy":false,"follow_display":"yes"}}""")
        assertTrue(parsedBad.widget.followDisplay)

        // HaConfigTransfer rejects non-boolean follow_display
        val badImport = HaConfigTransfer.validateAndSanitize("""{"widget":{"enabled":true,"follow_display":"no"}}""")
        assertFalse(badImport.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badImport.error)

        // Valid false round-trips through save, toJsonObject, and import while keeping unknown keys
        val file = File(tempFolder.root, "ha/dashboard.json")
        file.parentFile!!.mkdirs()
        file.writeText("""{"custom_keep":"hello"}""", Charsets.UTF_8)
        val cfg = HaDashboardConfig(widget = HaWidgetConfig(enabled = true, privacy = false, followDisplay = false))
        assertTrue(HaDashboardConfig.save(file, cfg))
        val reloaded = HaDashboardConfig.load(file)
        assertFalse(reloaded.widget.followDisplay)
        assertEquals("hello", JSONObject(file.readText(Charsets.UTF_8)).optString("custom_keep"))

        val exported = HaConfigTransfer.exportJson(cfg)
        val imported = HaConfigTransfer.validateAndSanitize(exported)
        assertTrue(imported.ok)
        assertFalse(imported.config.widget.followDisplay)
    }

    @Test fun widgetEditorSetWidgetFollowDisplayAndUndo() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        assertTrue(editor.config.widget.followDisplay)
        assertTrue(editor.setWidget(enabled = true, privacy = false, followDisplay = false))
        assertFalse(editor.config.widget.followDisplay)
        assertTrue(editor.canUndo)
        assertTrue(editor.undo())
        assertTrue(editor.config.widget.followDisplay)
    }

    // ---- C. Appliance notification "Taken out" action ----

    @Test fun takenOutActionLabelThreeLanguages() {
        assertEquals("Taken out", HaNotifier.takenOutActionLabel(HaLocale.EN))
        assertEquals("已取出", HaNotifier.takenOutActionLabel(HaLocale.ZH_TW))
        assertEquals("取り出し済み", HaNotifier.takenOutActionLabel(HaLocale.JA))
    }

    @Test fun actionPayloadValidationRejectsInvalidInputs() {
        val valid = HaApplianceActionReceiver.parsePayload(
            action = HaApplianceActionReceiver.ACTION_TAKEN_OUT,
            entityId = "sensor.washer_status",
            label = "洗衣機",
            cycleAtMs = 1_700_000_000_000L,
        )
        assertNotNull(valid)
        assertEquals("sensor.washer_status", valid!!.entityId)
        assertEquals("洗衣機", valid.label)
        assertEquals(1_700_000_000_000L, valid.cycleAtMs)

        // Wrong action
        assertNull(HaApplianceActionReceiver.parsePayload("wrong.action", "sensor.washer_status", "洗衣機", 1000L))
        // Null action
        assertNull(HaApplianceActionReceiver.parsePayload(null, "sensor.washer_status", "洗衣機", 1000L))
        // Missing / malformed entityId
        assertNull(HaApplianceActionReceiver.parsePayload(HaApplianceActionReceiver.ACTION_TAKEN_OUT, "", "洗衣機", 1000L))
        assertNull(HaApplianceActionReceiver.parsePayload(HaApplianceActionReceiver.ACTION_TAKEN_OUT, "not_an_entity", "洗衣機", 1000L))
        // Non-positive cycleAtMs
        assertNull(HaApplianceActionReceiver.parsePayload(HaApplianceActionReceiver.ACTION_TAKEN_OUT, "sensor.washer_status", "洗衣機", 0L))
        assertNull(HaApplianceActionReceiver.parsePayload(HaApplianceActionReceiver.ACTION_TAKEN_OUT, "sensor.washer_status", "洗衣機", -5L))
    }

    @Test fun actionDataUriAndRequestCodeDistinctPerAppliance() {
        val u1 = HaApplianceActionReceiver.dataUriString("sensor.washer_status")
        val u2 = HaApplianceActionReceiver.dataUriString("sensor.dishwasher_status")
        assertNotEquals(u1, u2)
        assertTrue(u1.startsWith("muserooms-ha://appliance-ack/"))
        assertNotEquals(
            HaApplianceActionReceiver.requestCodeFor("sensor.washer_status"),
            HaApplianceActionReceiver.requestCodeFor("sensor.dishwasher_status"),
        )
    }

    @Test fun ackStoreJsonAndFileRoundTripPreservesNewestCycleOnly() {
        val file = File(tempFolder.root, "ha/appliance-acks.json")
        assertTrue(HaApplianceAckStore.load(file).isEmpty())

        assertTrue(HaApplianceAckStore.record(file, "sensor.washer_status", 1_000L))
        assertTrue(HaApplianceAckStore.record(file, "sensor.dishwasher_status", 2_000L))
        // Older cycle for washer must not overwrite newer 1000L -> wait: record 500L leaves 1000L
        assertTrue(HaApplianceAckStore.record(file, "sensor.washer_status", 500L))
        assertEquals(1_000L, HaApplianceAckStore.load(file)["sensor.washer_status"])
        assertEquals(2_000L, HaApplianceAckStore.load(file)["sensor.dishwasher_status"])

        // Newer cycle updates washer without affecting dishwasher
        assertTrue(HaApplianceAckStore.record(file, "sensor.washer_status", 3_000L))
        val loaded = HaApplianceAckStore.load(file)
        assertEquals(3_000L, loaded["sensor.washer_status"])
        assertEquals(2_000L, loaded["sensor.dishwasher_status"])
    }

    @Test fun ackStoreMalformedJsonAndInvalidInputHandledSafely() {
        assertTrue(HaApplianceAckStore.fromJson("not valid json").isEmpty())
        assertTrue(HaApplianceAckStore.fromJson("""{"version":99,"acks":{"sensor.a":100}}""").isEmpty())
        val file = File(tempFolder.root, "ha/acks-bad.json")
        assertFalse(HaApplianceAckStore.record(file, "", 1000L))
        assertFalse(HaApplianceAckStore.record(file, "sensor.washer_status", 0L))
    }

    @Test fun ackStoreConcurrentRecordsAreThreadSafe() {
        val file = File(tempFolder.root, "ha/acks-concurrent.json")
        val pool = Executors.newFixedThreadPool(4)
        val latch = CountDownLatch(20)
        try {
            for (i in 1..20) {
                pool.execute {
                    try {
                        HaApplianceAckStore.record(file, "sensor.app_$i", i * 1_000L)
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        val loaded = HaApplianceAckStore.load(file)
        assertEquals(20, loaded.size)
        for (i in 1..20) {
            assertEquals(i * 1_000L, loaded["sensor.app_$i"])
        }
    }

    @Test fun reminderAckCancelsSpecifiedApplianceCurrentCycleOnly() {
        val r = HaApplianceReminder(15)
        val cfg = HaDashboardConfig(
            appliances = listOf(HaAppliance("sensor.washer_status", "洗衣機")),
            language = HaLocale.ZH_TW,
        )
        val t0 = 1_700_000_000_000L
        val finished = listOf(entity("sensor.washer_status", "finished", lastChangedMs = t0))

        // First poll starts cycle t0
        assertTrue(r.onStateEvents(finished, cfg, t0, 12 * 60).isEmpty())
        assertEquals(t0, r.currentCycleId("sensor.washer_status"))

        // User taps "Taken out" before threshold
        assertTrue(r.acknowledge("sensor.washer_status", t0))

        // After 15 minutes, reminder does NOT fire
        assertTrue(r.onStateEvents(finished, cfg, t0 + 20 * minMs, 12 * 60 + 20).isEmpty())
    }

    @Test fun reminderAckDoesNotAffectOtherAppliances() {
        val r = HaApplianceReminder(15)
        val cfg = HaDashboardConfig(
            appliances = listOf(
                HaAppliance("sensor.washer_status", "洗衣機"),
                HaAppliance("sensor.dishwasher_status", "洗碗機"),
            ),
            language = HaLocale.ZH_TW,
        )
        val t0 = 1_700_000_000_000L
        val bothFinished = listOf(
            entity("sensor.washer_status", "finished", lastChangedMs = t0),
            entity("sensor.dishwasher_status", "finished", lastChangedMs = t0),
        )
        r.onStateEvents(bothFinished, cfg, t0, 14 * 60)

        // Acknowledge washer only
        assertTrue(r.acknowledge("sensor.washer_status", t0))

        val events = r.onStateEvents(bothFinished, cfg, t0 + 15 * minMs, 14 * 60 + 15)
        assertEquals(1, events.size)
        assertEquals("sensor.dishwasher_status", events[0].entityId)
        assertEquals(t0, events[0].cycleAtMs)
    }

    @Test fun reminderAckPersistedAcrossRestartSuppressesSameCycle() {
        val ackFile = File(tempFolder.root, "ha/appliance-acks.json")
        val cfg = HaDashboardConfig(
            appliances = listOf(HaAppliance("sensor.washer_status", "洗衣機")),
            language = HaLocale.ZH_TW,
        )
        val cycleT0 = 1_700_000_000_000L
        // BroadcastReceiver persisted ack while app was backgrounded/killed
        assertTrue(HaApplianceAckStore.record(ackFile, "sensor.washer_status", cycleT0))

        // Fresh HaApplianceReminder after process restart loads persisted acks
        val restarted = HaApplianceReminder(15)
        restarted.applyAcknowledgements(HaApplianceAckStore.load(ackFile))

        val stillFinished = listOf(entity("sensor.washer_status", "finished", lastChangedMs = cycleT0))
        val restartNow = cycleT0 + 5 * minMs
        assertTrue(restarted.onStateEvents(stillFinished, cfg, restartNow, 12 * 60 + 5).isEmpty())
        assertTrue(restarted.onStateEvents(stillFinished, cfg, restartNow + 20 * minMs, 12 * 60 + 25).isEmpty())
    }

    @Test fun reminderOldCycleAckDoesNotCancelNewerCycle() {
        val r = HaApplianceReminder(15)
        val cfg = HaDashboardConfig(
            appliances = listOf(HaAppliance("sensor.washer_status", "洗衣機")),
            language = HaLocale.ZH_TW,
        )
        val cycle1 = 1_700_000_000_000L
        val cycle2 = cycle1 + 90 * minMs

        // Newer cycle is currently active
        val finished2 = listOf(entity("sensor.washer_status", "finished", lastChangedMs = cycle2))
        assertTrue(r.onStateEvents(finished2, cfg, cycle2, 15 * 60).isEmpty())

        // User taps an old notification from cycle1 -> must be rejected
        assertFalse(r.acknowledge("sensor.washer_status", cycle1))

        // Cycle2 reminder still fires on schedule
        val events = r.onStateEvents(finished2, cfg, cycle2 + 15 * minMs, 15 * 60 + 15)
        assertEquals(1, events.size)
        assertEquals(cycle2, events[0].cycleAtMs)
    }

    @Test fun reminderNewCycleAfterRunningAgainTriggersReminder() {
        val r = HaApplianceReminder(15)
        val cfg = HaDashboardConfig(
            appliances = listOf(HaAppliance("sensor.washer_status", "洗衣機")),
            language = HaLocale.ZH_TW,
        )
        val cycle1 = 1_700_000_000_000L
        val finished1 = listOf(entity("sensor.washer_status", "finished", lastChangedMs = cycle1))
        val running = listOf(entity("sensor.washer_status", "running", lastChangedMs = cycle1 + 30 * minMs))
        val cycle2 = cycle1 + 60 * minMs
        val finished2 = listOf(entity("sensor.washer_status", "finished", lastChangedMs = cycle2))

        // Cycle 1 finished and acknowledged
        r.onStateEvents(finished1, cfg, cycle1, 10 * 60)
        assertTrue(r.acknowledge("sensor.washer_status", cycle1))
        assertTrue(r.onStateEvents(finished1, cfg, cycle1 + 20 * minMs, 10 * 60 + 20).isEmpty())

        // Appliance runs again
        assertTrue(r.onStateEvents(running, cfg, cycle1 + 30 * minMs, 10 * 60 + 30).isEmpty())

        // Cycle 2 finishes -> reminds again after 15 min
        assertTrue(r.onStateEvents(finished2, cfg, cycle2, 11 * 60).isEmpty())
        val events = r.onStateEvents(finished2, cfg, cycle2 + 15 * minMs, 11 * 60 + 15)
        assertEquals(1, events.size)
        assertEquals("sensor.washer_status", events[0].entityId)
        assertEquals(cycle2, events[0].cycleAtMs)
    }

    @Test fun reminderAckWithoutLastChangedUsesFallbackTimestampAndStillAllowsNextCycle() {
        val r = HaApplianceReminder(10)
        val cfg = HaDashboardConfig(
            appliances = listOf(HaAppliance("sensor.washer_status", "洗衣機")),
            language = HaLocale.ZH_TW,
        )
        val t0 = 1_700_000_000_000L
        val finished = listOf(entity("sensor.washer_status", "finished", lastChangedMs = null))
        val idle = listOf(entity("sensor.washer_status", "idle", lastChangedMs = null))

        r.onStateEvents(finished, cfg, t0, 9 * 60)
        assertTrue(r.acknowledge("sensor.washer_status", t0))
        assertTrue(r.onStateEvents(finished, cfg, t0 + 12 * minMs, 9 * 60 + 12).isEmpty())

        // Leaves finished -> next cycle starts at t2 > t0 and reminds again
        r.onStateEvents(idle, cfg, t0 + 15 * minMs, 9 * 60 + 15)
        val t2 = t0 + 30 * minMs
        r.onStateEvents(finished, cfg, t2, 9 * 60 + 30)
        val events = r.onStateEvents(finished, cfg, t2 + 10 * minMs, 9 * 60 + 40)
        assertEquals(1, events.size)
    }
}
