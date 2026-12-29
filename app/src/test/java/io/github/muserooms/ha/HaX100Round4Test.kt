package io.github.muserooms.ha

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class HaX100Round4Test {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val minMs = 60_000L
    private val utc = ZoneId.of("UTC")

    private fun applianceEntity(id: String, state: String) =
        HaEntity(entityId = id, state = state, name = id.substringAfter('.'), unit = "", deviceClass = "")

    private fun washerConfig(
        quietHours: String = "23:00-06:00",
        language: String = HaLocale.ZH_TW,
        announceOnFinish: Boolean = true,
    ) = HaDashboardConfig(
        appliances = listOf(HaAppliance("sensor.washer_status", "洗衣機")),
        stateLabels = mapOf("finished" to "已完成", "running" to "運轉中"),
        announceOnFinish = announceOnFinish,
        quietHours = quietHours,
        language = language,
    )

    // ---- 1. HaNotifier: channels, IDs, localized text ----

    @Test fun notifierChannelSelectionNormalAndQuiet() {
        assertEquals("ha_appliance", HaNotifier.channelId(quiet = false))
        assertEquals("ha_appliance_quiet", HaNotifier.channelId(quiet = true))
    }

    @Test fun notifierIdsStableAndDistinctBetweenFinishedAndReminder() {
        val id1 = HaNotifier.finishedNotificationId("洗衣機")
        val id2 = HaNotifier.finishedNotificationId("洗衣機")
        val remId = HaNotifier.reminderNotificationId("洗衣機")
        val otherId = HaNotifier.finishedNotificationId("洗碗機")

        assertEquals(id1, id2)
        assertTrue(id1 > 0)
        assertTrue(remId > 0)
        assertNotEquals(id1, remId)
        assertNotEquals(id1, otherId)
    }

    @Test fun notifierFinishedAndPublicTextEnglish() {
        val atMs = ZonedDateTime.of(2026, 12, 30, 14, 5, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals("Washer finished", HaNotifier.finishedTitle("Washer", HaLocale.EN))
        assertEquals("Washer completed at 14:05", HaNotifier.finishedBody("Washer", atMs, HaLocale.EN, utc))
        assertEquals("Washer reminder", HaNotifier.reminderTitle("Washer", HaLocale.EN))
        assertFalse(HaNotifier.publicTitle(HaLocale.EN).contains("Washer"))
        assertFalse(HaNotifier.publicBody(HaLocale.EN).contains("Washer"))
    }

    @Test fun notifierFinishedAndPublicTextTraditionalChinese() {
        val atMs = ZonedDateTime.of(2026, 12, 30, 9, 30, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals("洗衣機已完成", HaNotifier.finishedTitle("洗衣機", HaLocale.ZH_TW))
        assertEquals("洗衣機於 09:30 完成", HaNotifier.finishedBody("洗衣機", atMs, HaLocale.ZH_TW, utc))
        assertEquals("洗衣機未取出提醒", HaNotifier.reminderTitle("洗衣機", HaLocale.ZH_TW))
        assertFalse(HaNotifier.publicTitle(HaLocale.ZH_TW).contains("洗衣機"))
        assertFalse(HaNotifier.publicBody(HaLocale.ZH_TW).contains("洗衣機"))
    }

    @Test fun notifierFinishedAndPublicTextJapanese() {
        val atMs = ZonedDateTime.of(2026, 12, 30, 18, 45, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals("洗濯機が完了しました", HaNotifier.finishedTitle("洗濯機", HaLocale.JA))
        assertEquals("洗濯機が18:45に完了しました", HaNotifier.finishedBody("洗濯機", atMs, HaLocale.JA, utc))
        assertEquals("洗濯機の取り出しリマインダー", HaNotifier.reminderTitle("洗濯機", HaLocale.JA))
        assertFalse(HaNotifier.publicTitle(HaLocale.JA).contains("洗濯機"))
        assertFalse(HaNotifier.publicBody(HaLocale.JA).contains("洗濯機"))
    }

    // ---- 2. HaApplianceAlertTracker: notification events when TTS off or quiet ----

    @Test fun trackerEmitsSingleEventWhenTtsDisabled() {
        val tracker = HaApplianceAlertTracker()
        val cfg = washerConfig()
        val running = listOf(applianceEntity("sensor.washer_status", "running"))
        val finished = listOf(applianceEntity("sensor.washer_status", "finished"))

        assertTrue(tracker.onPollEvents(running, cfg, ttsEnabled = false, minuteOfDay = 12 * 60).isEmpty())
        val first = tracker.onPollEvents(finished, cfg, ttsEnabled = false, minuteOfDay = 12 * 60)
        assertEquals(1, first.size)
        assertEquals("洗衣機", first[0].label)
        assertFalse(first[0].shouldSpeak)
        assertFalse(first[0].quiet)

        // Repeated poll in finished state must not fire again
        assertTrue(tracker.onPollEvents(finished, cfg, ttsEnabled = false, minuteOfDay = 12 * 60 + 1).isEmpty())
    }

    @Test fun trackerEmitsSingleQuietEventDuringQuietHoursAndOnPollStaysSilent() {
        val tracker = HaApplianceAlertTracker()
        val cfg = washerConfig(quietHours = "23:00-06:00")
        val running = listOf(applianceEntity("sensor.washer_status", "running"))
        val finished = listOf(applianceEntity("sensor.washer_status", "finished"))

        tracker.onPollEvents(running, cfg, ttsEnabled = true, minuteOfDay = 23 * 60 + 10)
        val events = tracker.onPollEvents(finished, cfg, ttsEnabled = true, minuteOfDay = 23 * 60 + 30)
        assertEquals(1, events.size)
        assertTrue(events[0].quiet)
        assertFalse(events[0].shouldSpeak)

        // Second poll does not duplicate
        assertTrue(tracker.onPollEvents(finished, cfg, ttsEnabled = true, minuteOfDay = 23 * 60 + 35).isEmpty())

        // Backward-compatible onPoll returns empty during quiet hours
        val tracker2 = HaApplianceAlertTracker()
        tracker2.onPoll(running, cfg, ttsEnabled = true, minuteOfDay = 23 * 60 + 10)
        assertTrue(tracker2.onPoll(finished, cfg, ttsEnabled = true, minuteOfDay = 23 * 60 + 30).isEmpty())
    }

    @Test fun trackerSpeaksOutsideQuietHoursWhenTtsEnabled() {
        val tracker = HaApplianceAlertTracker()
        val cfg = washerConfig(quietHours = "23:00-06:00")
        tracker.onPoll(listOf(applianceEntity("sensor.washer_status", "running")), cfg, true, 10 * 60)
        val spoken = tracker.onPoll(listOf(applianceEntity("sensor.washer_status", "finished")), cfg, true, 10 * 60 + 5)
        assertEquals(listOf("洗衣機已完成"), spoken)
    }

    // ---- 3. HaApplianceReminder: all branches ----

    @Test fun reminderDisabledWhenAfterMinutesZeroOrNegative() {
        val r0 = HaApplianceReminder(0)
        val rNeg = HaApplianceReminder(-10)
        val cfg = washerConfig()
        val finished = listOf(applianceEntity("sensor.washer_status", "finished"))
        val t0 = 1_700_000_000_000L

        assertTrue(r0.onStates(finished, cfg, t0, 12 * 60).isEmpty())
        assertTrue(r0.onStates(finished, cfg, t0 + 60 * minMs, 13 * 60).isEmpty())
        assertTrue(rNeg.onStates(finished, cfg, t0 + 60 * minMs, 13 * 60).isEmpty())
    }

    @Test fun reminderDoesNotFireBeforeThresholdAndFiresOnceAtThreshold() {
        val r = HaApplianceReminder(30)
        val cfg = washerConfig()
        val finished = listOf(applianceEntity("sensor.washer_status", "finished"))
        val t0 = 1_700_000_000_000L

        assertTrue(r.onStates(finished, cfg, t0, 12 * 60).isEmpty())
        assertTrue(r.onStates(finished, cfg, t0 + 29 * minMs, 12 * 60 + 29).isEmpty())

        val due = r.onStates(finished, cfg, t0 + 30 * minMs, 12 * 60 + 30)
        assertEquals(listOf("洗衣機已完成 30 分鐘，記得取出"), due)

        // Does not repeat on subsequent checks
        assertTrue(r.onStates(finished, cfg, t0 + 45 * minMs, 12 * 60 + 45).isEmpty())
    }

    @Test fun reminderResetsAfterLeavingFinishedState() {
        val r = HaApplianceReminder(20)
        val cfg = washerConfig()
        val finished = listOf(applianceEntity("sensor.washer_status", "finished"))
        val idle = listOf(applianceEntity("sensor.washer_status", "idle"))
        val t0 = 1_700_000_000_000L

        r.onStates(finished, cfg, t0, 10 * 60)
        assertEquals(1, r.onStates(finished, cfg, t0 + 20 * minMs, 10 * 60 + 20).size)

        // Leaves finished -> resets
        assertTrue(r.onStates(idle, cfg, t0 + 25 * minMs, 10 * 60 + 25).isEmpty())

        // New finished cycle triggers again after 20 min
        assertTrue(r.onStates(finished, cfg, t0 + 30 * minMs, 10 * 60 + 30).isEmpty())
        assertEquals(1, r.onStates(finished, cfg, t0 + 50 * minMs, 10 * 60 + 50).size)
    }

    @Test fun reminderDeferredDuringQuietHoursAndFiresAfterWithElapsedMinutes() {
        val r = HaApplianceReminder(30)
        val cfg = washerConfig(quietHours = "23:00-06:00")
        val finished = listOf(applianceEntity("sensor.washer_status", "finished"))
        val t0 = 1_700_000_000_000L // corresponds to 23:10 in test

        assertTrue(r.onStates(finished, cfg, t0, 23 * 60 + 10).isEmpty())
        // 40 minutes later, still in quiet hours (23:50) -> suppressed
        assertTrue(r.onStates(finished, cfg, t0 + 40 * minMs, 23 * 60 + 50).isEmpty())
        // After quiet hours end (06:05, 415 minutes later) -> fires with total elapsed minutes
        val afterQuiet = r.onStates(finished, cfg, t0 + 415 * minMs, 6 * 60 + 5)
        assertEquals(listOf("洗衣機已完成 415 分鐘，記得取出"), afterQuiet)
    }

    @Test fun reminderDishwasherDetectionAndThreeLanguages() {
        assertTrue(HaApplianceReminder.isDishwasher("洗碗機"))
        assertTrue(HaApplianceReminder.isDishwasher("Kitchen Dishwasher"))
        assertTrue(HaApplianceReminder.isDishwasher("食洗機"))
        assertFalse(HaApplianceReminder.isDishwasher("洗衣機"))
        assertFalse(HaApplianceReminder.isDishwasher("Washer"))

        val zh = HaApplianceReminder.formatMessage("洗碗機", 30, HaLocale.ZH_TW)
        assertEquals("洗碗機已完成 30 分鐘，記得開門晾乾", zh)

        val en = HaApplianceReminder.formatMessage("Dishwasher", 25, HaLocale.EN)
        assertTrue(en.contains("25") && en.contains("open the door"))

        val ja = HaApplianceReminder.formatMessage("食洗機", 15, HaLocale.JA)
        assertTrue(ja.contains("15") && ja.contains("ドアを開けて"))

        val enWasher = HaApplianceReminder.formatMessage("Washer", 30, HaLocale.EN)
        assertTrue(enWasher.contains("30") && enWasher.contains("unload"))

        val jaWasher = HaApplianceReminder.formatMessage("洗濯機", 30, HaLocale.JA)
        assertTrue(jaWasher.contains("30") && jaWasher.contains("取り出して"))
    }

    @Test fun reminderTracksMultipleAppliancesIndependently() {
        val r = HaApplianceReminder(15)
        val cfg = HaDashboardConfig(
            appliances = listOf(
                HaAppliance("sensor.washer_status", "洗衣機"),
                HaAppliance("sensor.dishwasher_status", "洗碗機"),
            ),
            language = HaLocale.ZH_TW,
        )
        val t0 = 1_700_000_000_000L

        // Washer finishes at t0, dishwasher still running
        r.onStates(
            listOf(
                applianceEntity("sensor.washer_status", "finished"),
                applianceEntity("sensor.dishwasher_status", "running"),
            ),
            cfg,
            t0,
            14 * 60,
        )
        // Dishwasher finishes at t0 + 10 min
        assertTrue(
            r.onStates(
                listOf(
                    applianceEntity("sensor.washer_status", "finished"),
                    applianceEntity("sensor.dishwasher_status", "finished"),
                ),
                cfg,
                t0 + 10 * minMs,
                14 * 60 + 10,
            ).isEmpty(),
        )
        // At t0 + 15 min: only washer triggers
        val first = r.onStates(
            listOf(
                applianceEntity("sensor.washer_status", "finished"),
                applianceEntity("sensor.dishwasher_status", "finished"),
            ),
            cfg,
            t0 + 15 * minMs,
            14 * 60 + 15,
        )
        assertEquals(listOf("洗衣機已完成 15 分鐘，記得取出"), first)

        // At t0 + 25 min: dishwasher triggers
        val second = r.onStates(
            listOf(
                applianceEntity("sensor.washer_status", "finished"),
                applianceEntity("sensor.dishwasher_status", "finished"),
            ),
            cfg,
            t0 + 25 * minMs,
            14 * 60 + 25,
        )
        assertEquals(listOf("洗碗機已完成 15 分鐘，記得開門晾乾"), second)
    }

    // ---- 4. Accessibility text scale & night_amber / night_theme ----

    @Test fun textScaleMultipliersAndValidation() {
        assertEquals(1.0f, HaTheme.textScaleMultiplier("normal"), 1e-4f)
        assertEquals(1.3f, HaTheme.textScaleMultiplier("large"), 1e-4f)
        assertEquals(1.6f, HaTheme.textScaleMultiplier("extra_large"), 1e-4f)
        assertEquals(1.0f, HaTheme.textScaleMultiplier("unknown"), 1e-4f)
        assertEquals("normal", HaTheme.normalizeTextScale("bad"))
        assertTrue(HaTheme.isValidTextScale("large"))
        assertFalse(HaTheme.isValidTextScale("huge"))
    }

    @Test fun textScaleTouchTargetsAndButtonColumns() {
        assertEquals(48, HaTheme.minButtonHeightDp("normal"))
        assertEquals(64, HaTheme.minButtonHeightDp("large"))
        assertEquals(80, HaTheme.minButtonHeightDp("extra_large"))

        // Normal: 1..3 -> 1, 4..8 -> 2, 9+ -> 3
        assertEquals(2, HaTheme.buttonColumns(6, "normal"))
        assertEquals(3, HaTheme.buttonColumns(9, "normal"))
        // Large: reduces columns (<=4 -> 1, >4 -> 2)
        assertEquals(1, HaTheme.buttonColumns(4, "large"))
        assertEquals(2, HaTheme.buttonColumns(9, "large"))
        // Extra large: always 1 column
        assertEquals(1, HaTheme.buttonColumns(9, "extra_large"))
    }

    @Test fun accessibilityModeAndButtonContentDescription() {
        assertFalse(HaTheme.isAccessibleMode("dark", "normal"))
        assertTrue(HaTheme.isAccessibleMode("dark", "large"))
        assertTrue(HaTheme.isAccessibleMode("high_contrast", "normal"))
        assertEquals("Living room lamp, On", HaTheme.buttonContentDescription("Living room lamp", "On"))
        assertEquals("Living room lamp", HaTheme.buttonContentDescription("Living room lamp", ""))
    }

    @Test fun nightAmberPaletteContrastAndResolve() {
        val p = HaTheme.resolve("night_amber", systemNight = false)
        assertEquals(HaTheme.NIGHT_AMBER, p)
        assertEquals(0xFF000000.toInt(), p.panelBg)
        assertTrue(HaTheme.contrastRatio(p.text, p.panelBg) >= 4.5)
        assertTrue(HaTheme.contrastRatio(p.text, p.idle) >= 4.5)
        assertTrue(HaTheme.contrastRatio(p.textMuted, p.panelBg) >= 4.5)
        assertTrue(HaTheme.isValid("night_amber"))
    }

    @Test fun nightThemeSwitchesInQuietHoursAndRestoresOutside() {
        val quiet = "23:00-06:00"
        assertEquals(
            "night_amber",
            HaTheme.effectiveMode("light", "night_amber", quiet, minuteOfDay = 23 * 60 + 30),
        )
        assertEquals(
            "light",
            HaTheme.effectiveMode("light", "night_amber", quiet, minuteOfDay = 10 * 60),
        )
        assertEquals(
            "light",
            HaTheme.effectiveMode("light", "off", quiet, minuteOfDay = 23 * 60 + 30),
        )
        assertEquals(
            HaTheme.NIGHT_AMBER,
            HaTheme.resolveEffective("light", "night_amber", quiet, 23 * 60 + 30, systemNight = false),
        )
        assertEquals(
            HaTheme.LIGHT,
            HaTheme.resolveEffective("light", "night_amber", quiet, 10 * 60, systemNight = false),
        )
    }

    @Test fun existingThemesPreserveBehavior() {
        assertEquals(HaTheme.DARK, HaTheme.resolve("auto", systemNight = true))
        assertEquals(HaTheme.LIGHT, HaTheme.resolve("auto", systemNight = false))
        assertEquals(HaTheme.DARK, HaTheme.resolve("dark", systemNight = false))
        assertEquals(HaTheme.LIGHT, HaTheme.resolve("light", systemNight = true))
        assertEquals(HaTheme.HIGH_CONTRAST, HaTheme.resolve("high_contrast", systemNight = false))
    }

    // ---- 5. HaPowerSave: idle, quiet, battery halving, wake, brightness priority ----

    @Test fun powerSaveDisabledOrPanelOpenNeverEnters() {
        val t0 = 1_700_000_000_000L
        assertFalse(
            HaPowerSave.shouldEnterPowerSave(
                cfg = HaPowerSaveConfig(enabled = false, idleMinutes = 1),
                nowMs = t0 + 10 * minMs,
                lastInteractionMs = t0,
                quietHours = "",
                minuteOfDay = 12 * 60,
                panelOpen = false,
            ),
        )
        assertFalse(
            HaPowerSave.shouldEnterPowerSave(
                cfg = HaPowerSaveConfig(enabled = true, idleMinutes = 1),
                nowMs = t0 + 10 * minMs,
                lastInteractionMs = t0,
                quietHours = "23:00-06:00",
                minuteOfDay = 23 * 60 + 30,
                panelOpen = true,
            ),
        )
    }

    @Test fun powerSaveEntersAfterIdleTimeout() {
        val cfg = HaPowerSaveConfig(enabled = true, idleMinutes = 5)
        val t0 = 1_700_000_000_000L
        assertFalse(
            HaPowerSave.shouldEnterPowerSave(cfg, t0 + 4 * minMs, t0, "", 12 * 60, panelOpen = false),
        )
        assertTrue(
            HaPowerSave.shouldEnterPowerSave(cfg, t0 + 5 * minMs, t0, "", 12 * 60, panelOpen = false),
        )
    }

    @Test fun powerSaveEntersDuringQuietHoursUnlessRecentlyInteracted() {
        val cfg = HaPowerSaveConfig(enabled = true, idleMinutes = 10)
        val t0 = 1_700_000_000_000L
        // Recently tapped to wake (10s ago) -> stay awake briefly
        assertFalse(
            HaPowerSave.shouldEnterPowerSave(cfg, t0 + 10_000L, t0, "23:00-06:00", 23 * 60 + 30, panelOpen = false),
        )
        // Uninteracted for 2 min in quiet hours (< 10 min normal idle) -> enters power save
        assertTrue(
            HaPowerSave.shouldEnterPowerSave(cfg, t0 + 2 * minMs, t0, "23:00-06:00", 23 * 60 + 30, panelOpen = false),
        )
    }

    @Test fun powerSaveHalvesIdleTimeOnLowUnpluggedBattery() {
        val cfg6 = HaPowerSaveConfig(enabled = true, idleMinutes = 6)
        assertEquals(3, HaPowerSave.effectiveIdleMinutes(cfg6, batteryPercent = 39, charging = false))
        assertEquals(6, HaPowerSave.effectiveIdleMinutes(cfg6, batteryPercent = 40, charging = false))
        assertEquals(6, HaPowerSave.effectiveIdleMinutes(cfg6, batteryPercent = 20, charging = true))

        // Minimum 1 minute even when halved from 1
        val cfg1 = HaPowerSaveConfig(enabled = true, idleMinutes = 1)
        assertEquals(1, HaPowerSave.effectiveIdleMinutes(cfg1, batteryPercent = 15, charging = false))
    }

    @Test fun powerSaveWakeOnEventRespectsQuietHours() {
        assertTrue(HaPowerSave.shouldWakeOnEvent("23:00-06:00", 12 * 60))
        assertFalse(HaPowerSave.shouldWakeOnEvent("23:00-06:00", 23 * 60 + 30))
        assertTrue(HaPowerSave.shouldWakeOnEvent("", 23 * 60 + 30))
    }

    @Test fun powerSaveBrightnessPriorityOrder() {
        // Interaction wins over everything -> system default (-1f)
        assertEquals(
            HaPowerSave.SYSTEM_DEFAULT_BRIGHTNESS,
            HaPowerSave.resolveBrightness(
                interacting = true,
                powerSaveActive = true,
                powerSaveBrightness = 0.10f,
                nightModeActive = true,
                nightModeBrightness = 0.25f,
            ),
            1e-4f,
        )
        // Power save wins over night mode
        assertEquals(
            0.12f,
            HaPowerSave.resolveBrightness(
                interacting = false,
                powerSaveActive = true,
                powerSaveBrightness = 0.12f,
                nightModeActive = true,
                nightModeBrightness = 0.30f,
            ),
            1e-4f,
        )
        // Night mode wins over system default
        assertEquals(
            0.30f,
            HaPowerSave.resolveBrightness(
                interacting = false,
                powerSaveActive = false,
                powerSaveBrightness = 0.12f,
                nightModeActive = true,
                nightModeBrightness = 0.30f,
            ),
            1e-4f,
        )
        // Otherwise system default
        assertEquals(
            HaPowerSave.SYSTEM_DEFAULT_BRIGHTNESS,
            HaPowerSave.resolveBrightness(
                interacting = false,
                powerSaveActive = false,
                powerSaveBrightness = 0.12f,
                nightModeActive = false,
                nightModeBrightness = null,
            ),
            1e-4f,
        )
    }

    // ---- 6. HaBurnIn: per-theme offsets, intervals, panel shift, disabled ----

    @Test fun burnInDisabledZeroesAllOffsets() {
        val plan = HaBurnIn.compute(enabled = false, effectiveTheme = "light", powerSaveActive = true, epochMinute = 5)
        assertEquals(0, plan.maxOffsetDp)
        assertEquals(0 to 0, plan.cornerOffsetDp)
        assertEquals(0 to 0, plan.panelOffsetDp)
    }

    @Test fun burnInLightThemeRangeAndPanelShift() {
        assertEquals(8, HaBurnIn.maxOffsetDp("light", enabled = true))
        assertEquals(1, HaBurnIn.intervalMinutes("light", powerSaveActive = false))
        assertTrue(HaBurnIn.shouldShiftPanel("light", powerSaveActive = false, enabled = true))
        for (m in 0L..10L) {
            val p = HaBurnIn.compute(true, "light", false, m)
            assertTrue(p.cornerOffsetDp.first in -8..8)
            assertTrue(p.cornerOffsetDp.second in -8..8)
        }
        val nonZero = HaBurnIn.compute(true, "light", false, 3)
        assertTrue(nonZero.panelOffsetDp.first != 0 || nonZero.panelOffsetDp.second != 0)
    }

    @Test fun burnInHighContrastRangeNoTextDimAndPanelShift() {
        assertEquals(6, HaBurnIn.maxOffsetDp("high_contrast", enabled = true))
        val p = HaBurnIn.compute(true, "high_contrast", false, 3)
        assertFalse(p.dimTextAlpha)
        assertTrue(p.cornerOffsetDp.first in -6..6)
        assertTrue(p.cornerOffsetDp.second in -6..6)
        assertTrue(p.panelOffsetDp.first != 0 || p.panelOffsetDp.second != 0)
    }

    @Test fun burnInDarkThemeAndPowerSaveInterval() {
        assertEquals(4, HaBurnIn.maxOffsetDp("dark", enabled = true))
        assertEquals(1, HaBurnIn.intervalMinutes("dark", powerSaveActive = false))
        assertFalse(HaBurnIn.shouldShiftPanel("dark", powerSaveActive = false, enabled = true))

        val darkNormal = HaBurnIn.compute(true, "dark", false, 2)
        assertEquals(0 to 0, darkNormal.panelOffsetDp)
        assertTrue(darkNormal.cornerOffsetDp.first in -4..4)
        assertTrue(darkNormal.cornerOffsetDp.second in -4..4)

        // Power save switches to 2-minute cadence and enables panel shift
        assertEquals(2, HaBurnIn.intervalMinutes("dark", powerSaveActive = true))
        assertTrue(HaBurnIn.shouldShiftPanel("dark", powerSaveActive = true, enabled = true))
        val m2 = HaBurnIn.compute(true, "dark", true, 2)
        val m3 = HaBurnIn.compute(true, "dark", true, 3)
        assertEquals(m2.cornerOffsetDp, m3.cornerOffsetDp)
    }

    @Test fun burnInNightAmberMovesEveryTwoMinutesAndShiftsPanel() {
        assertEquals(2, HaBurnIn.intervalMinutes("night_amber", powerSaveActive = false))
        val m4 = HaBurnIn.compute(true, "night_amber", false, 4)
        val m5 = HaBurnIn.compute(true, "night_amber", false, 5)
        val m6 = HaBurnIn.compute(true, "night_amber", false, 6)
        assertEquals(m4.cornerOffsetDp, m5.cornerOffsetDp)
        assertNotEquals(m4.cornerOffsetDp, m6.cornerOffsetDp)
        assertTrue(m4.panelOffsetDp.first != 0 || m4.panelOffsetDp.second != 0)
    }

    // ---- 7. Config defaults, parsing, bounds, transfer round-trip ----

    @Test fun configDefaultsForRound4Fields() {
        val cfg = HaDashboardConfig.EMPTY
        assertFalse(cfg.applianceNotify)
        assertEquals(0, cfg.applianceReminderMinutes)
        assertEquals("normal", cfg.textScale)
        assertEquals("off", cfg.nightTheme)
        assertEquals(HaPowerSaveConfig(enabled = false, idleMinutes = 5, brightness = 0.15f), cfg.powerSave)
    }

    @Test fun configParseClampsAndFallsBackOnBadValues() {
        val clamped = HaDashboardConfig.parse(
            """
            {
              "appliance_notify": true,
              "appliance_reminder_minutes": 999,
              "text_scale": "extra_large",
              "night_theme": "night_amber",
              "power_save": { "enabled": true, "idle_minutes": 500, "brightness": 0.001 }
            }
            """.trimIndent(),
        )
        assertTrue(clamped.applianceNotify)
        assertEquals(240, clamped.applianceReminderMinutes)
        assertEquals("extra_large", clamped.textScale)
        assertEquals("night_amber", clamped.nightTheme)
        assertTrue(clamped.powerSave.enabled)
        assertEquals(120, clamped.powerSave.idleMinutes)
        assertEquals(0.02f, clamped.powerSave.brightness, 1e-4f)

        val bad = HaDashboardConfig.parse(
            """
            {
              "appliance_notify": "yes",
              "appliance_reminder_minutes": "bad",
              "text_scale": "giant",
              "night_theme": "neon",
              "power_save": { "enabled": 1, "idle_minutes": "x", "brightness": "low" }
            }
            """.trimIndent(),
        )
        assertFalse(bad.applianceNotify)
        assertEquals(0, bad.applianceReminderMinutes)
        assertEquals("normal", bad.textScale)
        assertEquals("off", bad.nightTheme)
        assertEquals(HaPowerSaveConfig(), bad.powerSave)
    }

    @Test fun configTransferRoundTripAndUnknownFieldPreservation() {
        val cfg = HaDashboardConfig(
            applianceNotify = true,
            applianceReminderMinutes = 30,
            textScale = "large",
            nightTheme = "night_amber",
            powerSave = HaPowerSaveConfig(enabled = true, idleMinutes = 10, brightness = 0.2f),
        )
        val existing = """{"custom_extra_flag": 42}"""
        val exported = HaConfigTransfer.exportJson(cfg, existing)
        val obj = JSONObject(exported)
        assertEquals(42, obj.getInt("custom_extra_flag"))
        assertTrue(obj.getBoolean("appliance_notify"))
        assertEquals(30, obj.getInt("appliance_reminder_minutes"))
        assertEquals("large", obj.getString("text_scale"))
        assertEquals("night_amber", obj.getString("night_theme"))

        val imported = HaConfigTransfer.validateAndSanitize(exported)
        assertTrue(imported.ok)
        assertTrue(imported.config.applianceNotify)
        assertEquals(30, imported.config.applianceReminderMinutes)
        assertEquals("large", imported.config.textScale)
        assertEquals("night_amber", imported.config.nightTheme)
        assertEquals(cfg.powerSave, imported.config.powerSave)
    }

    @Test fun configTransferRejectsInvalidSchemaForRound4Fields() {
        assertEquals(
            HaImportError.INVALID_SCHEMA,
            HaConfigTransfer.validateAndSanitize("""{"appliance_notify": "true"}""").error,
        )
        assertEquals(
            HaImportError.INVALID_SCHEMA,
            HaConfigTransfer.validateAndSanitize("""{"appliance_reminder_minutes": 241}""").error,
        )
        assertEquals(
            HaImportError.INVALID_SCHEMA,
            HaConfigTransfer.validateAndSanitize("""{"appliance_reminder_minutes": -1}""").error,
        )
        assertEquals(
            HaImportError.INVALID_SCHEMA,
            HaConfigTransfer.validateAndSanitize("""{"power_save": {"idle_minutes": 0}}""").error,
        )
        assertEquals(
            HaImportError.INVALID_SCHEMA,
            HaConfigTransfer.validateAndSanitize("""{"power_save": {"brightness": 0.01}}""").error,
        )
    }

    @Test fun configSaveAndLoadRoundTripRound4Fields() {
        val file = File(tempFolder.root, "ha/dashboard.json")
        val cfg = HaDashboardConfig(
            applianceNotify = true,
            applianceReminderMinutes = 45,
            textScale = "extra_large",
            nightTheme = "night_amber",
            powerSave = HaPowerSaveConfig(enabled = true, idleMinutes = 8, brightness = 0.25f),
        )
        assertTrue(HaDashboardConfig.save(file, cfg))
        val loaded = HaDashboardConfig.load(file)
        assertTrue(loaded.applianceNotify)
        assertEquals(45, loaded.applianceReminderMinutes)
        assertEquals("extra_large", loaded.textScale)
        assertEquals("night_amber", loaded.nightTheme)
        assertEquals(cfg.powerSave, loaded.powerSave)
    }

    // ---- 8. HaDashboardEditor setters & undo ----

    @Test fun editorSetApplianceNotifyAndReminderMinutesWithUndo() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        assertFalse(editor.setApplianceReminderMinutes(-1))
        assertFalse(editor.setApplianceReminderMinutes(241))
        assertFalse(editor.dirty)

        assertTrue(editor.setApplianceNotify(true))
        assertTrue(editor.setApplianceReminderMinutes(30))
        assertTrue(editor.config.applianceNotify)
        assertEquals(30, editor.config.applianceReminderMinutes)
        assertTrue(editor.validate().isEmpty())

        assertTrue(editor.undo())
        assertEquals(0, editor.config.applianceReminderMinutes)
        assertTrue(editor.undo())
        assertFalse(editor.config.applianceNotify)
    }

    @Test fun editorSetTextScaleNightThemeAndPowerSaveWithUndo() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        assertFalse(editor.setTextScale("huge"))
        assertFalse(editor.setNightTheme("invalid"))
        assertFalse(editor.setPowerSave(true, idleMinutes = 0, brightness = 0.15f))
        assertFalse(editor.setPowerSave(true, idleMinutes = 121, brightness = 0.15f))
        assertFalse(editor.setPowerSave(true, idleMinutes = 5, brightness = 0.01f))
        assertFalse(editor.setPowerSave(true, idleMinutes = 5, brightness = 1.5f))

        assertTrue(editor.setTextScale("large"))
        assertTrue(editor.setNightTheme("night_amber"))
        assertTrue(editor.setPowerSave(enabled = true, idleMinutes = 12, brightness = 0.2f))

        assertEquals("large", editor.config.textScale)
        assertEquals("night_amber", editor.config.nightTheme)
        assertEquals(HaPowerSaveConfig(true, 12, 0.2f), editor.config.powerSave)
        assertTrue(editor.validate().isEmpty())

        assertTrue(editor.undo())
        assertEquals(HaPowerSaveConfig(), editor.config.powerSave)
        assertTrue(editor.undo())
        assertEquals("off", editor.config.nightTheme)
        assertTrue(editor.undo())
        assertEquals("normal", editor.config.textScale)
    }
}
