package io.github.muserooms.ha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneOffset

class HaX100Round4bTest {

    private fun entity(
        id: String,
        state: String = "on",
        name: String = id.substringAfter('.'),
        unit: String = "",
        deviceClass: String = "",
        lastChangedMillis: Long? = null,
    ) = HaEntity(
        entityId = id,
        state = state,
        name = name,
        unit = unit,
        deviceClass = deviceClass,
        lastChangedMillis = lastChangedMillis,
    )

    // ---- 1. Watchdog tests ----

    @Test
    fun watchdog_belowSilentThreshold_returnsNone() {
        val wd = HaWatchdog()
        val cfg = HaWatchdogConfig(enabled = true, silentMinutes = 15)
        val t0 = 1_000_000L
        val dec = wd.evaluate(
            cfg = cfg,
            nowMs = t0 + 14L * 60_000L,
            resumed = true,
            hasToken = true,
            realtimeEnabled = true,
            authInvalid = false,
            wsConnected = true,
            wsConnecting = false,
            wsConnectingSinceMs = 0L,
            wsReconnectScheduled = false,
            lastWsEventAtMs = t0,
            wsConnectedAtMs = t0,
            statusInFlight = false,
            statusStartedAtMs = 0L,
        )
        assertEquals(HaWatchdogAction.NONE, dec.action)
        assertEquals(0, wd.recoveryCount)
    }

    @Test
    fun watchdog_silentReached_rebuildsWsAndRefreshes() {
        val wd = HaWatchdog()
        val cfg = HaWatchdogConfig(enabled = true, silentMinutes = 15)
        val t0 = 1_000_000L
        val dec = wd.evaluate(
            cfg = cfg,
            nowMs = t0 + 15L * 60_000L,
            resumed = true,
            hasToken = true,
            realtimeEnabled = true,
            authInvalid = false,
            wsConnected = true,
            wsConnecting = false,
            wsConnectingSinceMs = 0L,
            wsReconnectScheduled = false,
            lastWsEventAtMs = t0,
            wsConnectedAtMs = t0,
            statusInFlight = false,
            statusStartedAtMs = 0L,
        )
        assertEquals(HaWatchdogAction.REBUILD_WS_AND_REFRESH, dec.action)
        assertEquals(HaWatchdog.REASON_SILENT_WS, dec.reason)
        assertEquals(1, wd.recoveryCount)
        assertEquals(30, wd.effectiveSilentMinutes(cfg))
    }

    @Test
    fun watchdog_consecutiveSilent_doublesUpTo60MinCap() {
        val wd = HaWatchdog()
        val cfg = HaWatchdogConfig(enabled = true, silentMinutes = 15)
        val t0 = 1_000_000L
        assertEquals(15, wd.effectiveSilentMinutes(cfg))

        // 1st silent rebuild at +15 min -> next threshold 30 min
        val t1 = t0 + 15L * 60_000L
        val d1 = wd.evaluate(
            cfg = cfg,
            nowMs = t1,
            resumed = true,
            hasToken = true,
            realtimeEnabled = true,
            authInvalid = false,
            wsConnected = true,
            wsConnecting = false,
            wsConnectingSinceMs = 0L,
            wsReconnectScheduled = false,
            lastWsEventAtMs = 0L,
            wsConnectedAtMs = t0,
            statusInFlight = false,
            statusStartedAtMs = 0L,
        )
        assertEquals(HaWatchdogAction.REBUILD_WS_AND_REFRESH, d1.action)
        assertEquals(30, wd.effectiveSilentMinutes(cfg))

        // At +20 min since t1 (< 30 min) -> NONE
        val dWait = wd.evaluate(
            cfg = cfg,
            nowMs = t1 + 20L * 60_000L,
            resumed = true,
            hasToken = true,
            realtimeEnabled = true,
            authInvalid = false,
            wsConnected = true,
            wsConnecting = false,
            wsConnectingSinceMs = 0L,
            wsReconnectScheduled = false,
            lastWsEventAtMs = 0L,
            wsConnectedAtMs = t1,
            statusInFlight = false,
            statusStartedAtMs = 0L,
        )
        assertEquals(HaWatchdogAction.NONE, dWait.action)

        // 2nd silent rebuild at +30 min -> next threshold 60 min
        val t2 = t1 + 30L * 60_000L
        val d2 = wd.evaluate(
            cfg = cfg,
            nowMs = t2,
            resumed = true,
            hasToken = true,
            realtimeEnabled = true,
            authInvalid = false,
            wsConnected = true,
            wsConnecting = false,
            wsConnectingSinceMs = 0L,
            wsReconnectScheduled = false,
            lastWsEventAtMs = 0L,
            wsConnectedAtMs = t1,
            statusInFlight = false,
            statusStartedAtMs = 0L,
        )
        assertEquals(HaWatchdogAction.REBUILD_WS_AND_REFRESH, d2.action)
        assertEquals(60, wd.effectiveSilentMinutes(cfg))

        // 3rd silent rebuild at +60 min -> stays capped at 60 min
        val t3 = t2 + 60L * 60_000L
        val d3 = wd.evaluate(
            cfg = cfg,
            nowMs = t3,
            resumed = true,
            hasToken = true,
            realtimeEnabled = true,
            authInvalid = false,
            wsConnected = true,
            wsConnecting = false,
            wsConnectingSinceMs = 0L,
            wsReconnectScheduled = false,
            lastWsEventAtMs = 0L,
            wsConnectedAtMs = t2,
            statusInFlight = false,
            statusStartedAtMs = 0L,
        )
        assertEquals(HaWatchdogAction.REBUILD_WS_AND_REFRESH, d3.action)
        assertEquals(60, wd.effectiveSilentMinutes(cfg))
    }

    @Test
    fun watchdog_silentCapRespectsConfiguredMinutesOver60() {
        val wd = HaWatchdog()
        val cfg = HaWatchdogConfig(enabled = true, silentMinutes = 90)
        val t0 = 1_000_000L
        assertEquals(90, wd.effectiveSilentMinutes(cfg))
        val d1 = wd.evaluate(
            cfg = cfg,
            nowMs = t0 + 90L * 60_000L,
            resumed = true,
            hasToken = true,
            realtimeEnabled = true,
            authInvalid = false,
            wsConnected = true,
            wsConnecting = false,
            wsConnectingSinceMs = 0L,
            wsReconnectScheduled = false,
            lastWsEventAtMs = 0L,
            wsConnectedAtMs = t0,
            statusInFlight = false,
            statusStartedAtMs = 0L,
        )
        assertEquals(HaWatchdogAction.REBUILD_WS_AND_REFRESH, d1.action)
        assertEquals(90, wd.effectiveSilentMinutes(cfg))
    }

    @Test
    fun watchdog_wsEventResetsSilentBackoff() {
        val wd = HaWatchdog()
        val cfg = HaWatchdogConfig(enabled = true, silentMinutes = 15)
        val t0 = 1_000_000L
        wd.evaluate(
            cfg = cfg,
            nowMs = t0 + 15L * 60_000L,
            resumed = true,
            hasToken = true,
            realtimeEnabled = true,
            authInvalid = false,
            wsConnected = true,
            wsConnecting = false,
            wsConnectingSinceMs = 0L,
            wsReconnectScheduled = false,
            lastWsEventAtMs = 0L,
            wsConnectedAtMs = t0,
            statusInFlight = false,
            statusStartedAtMs = 0L,
        )
        assertEquals(30, wd.effectiveSilentMinutes(cfg))
        wd.onWsEvent(t0 + 16L * 60_000L)
        assertEquals(15, wd.effectiveSilentMinutes(cfg))
    }

    @Test
    fun watchdog_disabled_neverTriggers() {
        val wd = HaWatchdog()
        val cfg = HaWatchdogConfig(enabled = false, silentMinutes = 2)
        val dec = wd.evaluate(
            cfg = cfg,
            nowMs = 10_000_000L,
            resumed = true,
            hasToken = true,
            realtimeEnabled = true,
            authInvalid = false,
            wsConnected = false,
            wsConnecting = false,
            wsConnectingSinceMs = 0L,
            wsReconnectScheduled = false,
            lastWsEventAtMs = 0L,
            wsConnectedAtMs = 0L,
            statusInFlight = true,
            statusStartedAtMs = 1L,
        )
        assertEquals(HaWatchdogAction.NONE, dec.action)
        assertEquals(HaWatchdog.REASON_DISABLED, dec.reason)
    }

    @Test
    fun watchdog_authInvalid_neverRebuildsWs() {
        val wd = HaWatchdog()
        val cfg = HaWatchdogConfig(enabled = true, silentMinutes = 5)
        val dec = wd.evaluate(
            cfg = cfg,
            nowMs = 1_000_000L,
            resumed = true,
            hasToken = true,
            realtimeEnabled = true,
            authInvalid = true,
            wsConnected = false,
            wsConnecting = false,
            wsConnectingSinceMs = 0L,
            wsReconnectScheduled = false,
            lastWsEventAtMs = 0L,
            wsConnectedAtMs = 0L,
            statusInFlight = false,
            statusStartedAtMs = 0L,
        )
        assertEquals(HaWatchdogAction.NONE, dec.action)
    }

    @Test
    fun watchdog_realtimeOff_neverRebuildsWs() {
        val wd = HaWatchdog()
        val cfg = HaWatchdogConfig(enabled = true, silentMinutes = 5)
        val dec = wd.evaluate(
            cfg = cfg,
            nowMs = 1_000_000L,
            resumed = true,
            hasToken = true,
            realtimeEnabled = false,
            authInvalid = false,
            wsConnected = false,
            wsConnecting = false,
            wsConnectingSinceMs = 0L,
            wsReconnectScheduled = false,
            lastWsEventAtMs = 0L,
            wsConnectedAtMs = 0L,
            statusInFlight = false,
            statusStartedAtMs = 0L,
        )
        assertEquals(HaWatchdogAction.NONE, dec.action)
    }

    @Test
    fun watchdog_pausedOrUnauthenticated_returnsNone() {
        val wd = HaWatchdog()
        val cfg = HaWatchdogConfig(enabled = true, silentMinutes = 5)
        val paused = wd.evaluate(cfg, 1_000_000L, false, true, true, false, false, false, 0L, false, 0L, 0L, true, 1L)
        val noToken = wd.evaluate(cfg, 1_000_000L, true, false, true, false, false, false, 0L, false, 0L, 0L, true, 1L)
        assertEquals(HaWatchdogAction.NONE, paused.action)
        assertEquals(HaWatchdogAction.NONE, noToken.action)
    }

    @Test
    fun watchdog_connectingStuckOver60s_rebuildsWs() {
        val wd = HaWatchdog()
        val cfg = HaWatchdogConfig(enabled = true, silentMinutes = 15)
        val t0 = 500_000L
        val under = wd.evaluate(cfg, t0 + 59_000L, true, true, true, false, false, true, t0, false, 0L, 0L, false, 0L)
        assertEquals(HaWatchdogAction.NONE, under.action)

        val over = wd.evaluate(cfg, t0 + 60_000L, true, true, true, false, false, true, t0, false, 0L, 0L, false, 0L)
        assertEquals(HaWatchdogAction.REBUILD_WS, over.action)
        assertEquals(HaWatchdog.REASON_CONNECTING_STUCK, over.reason)
    }

    @Test
    fun watchdog_disconnectedIdleRebuilds_butScheduledReconnectIsNotInterrupted() {
        val wd = HaWatchdog()
        val cfg = HaWatchdogConfig(enabled = true, silentMinutes = 15)
        val scheduled = wd.evaluate(cfg, 500_000L, true, true, true, false, false, false, 0L, true, 0L, 0L, false, 0L)
        assertEquals(HaWatchdogAction.NONE, scheduled.action)

        val idle = wd.evaluate(cfg, 500_000L, true, true, true, false, false, false, 0L, false, 0L, 0L, false, 0L)
        assertEquals(HaWatchdogAction.REBUILD_WS, idle.action)
        assertEquals(HaWatchdog.REASON_DISCONNECTED_IDLE, idle.reason)
    }

    @Test
    fun watchdog_restRefreshStuckOver2Min_resetsRefresh() {
        val wd = HaWatchdog()
        val cfg = HaWatchdogConfig(enabled = true, silentMinutes = 15)
        val t0 = 1_000_000L
        val under = wd.evaluate(cfg, t0 + 119_000L, true, true, false, false, false, false, 0L, false, 0L, 0L, true, t0)
        assertEquals(HaWatchdogAction.NONE, under.action)

        val over = wd.evaluate(cfg, t0 + 120_000L, true, true, false, false, false, false, 0L, false, 0L, 0L, true, t0)
        assertEquals(HaWatchdogAction.RESET_REFRESH, over.action)
        assertEquals(HaWatchdog.REASON_REFRESH_STUCK, over.reason)
    }

    @Test
    fun watchdog_rateLimitMax5Per10Min_andRecoversAfterWindow() {
        val wd = HaWatchdog()
        val cfg = HaWatchdogConfig(enabled = true, silentMinutes = 15)
        var now = 1_000_000L
        repeat(5) {
            val d = wd.evaluate(cfg, now, true, true, true, false, false, false, 0L, false, 0L, 0L, false, 0L)
            assertEquals(HaWatchdogAction.REBUILD_WS, d.action)
            now += 60_000L
        }
        // 6th within 10 minutes is rate-limited
        val limited = wd.evaluate(cfg, now, true, true, true, false, false, false, 0L, false, 0L, 0L, false, 0L)
        assertEquals(HaWatchdogAction.NONE, limited.action)
        assertEquals(HaWatchdog.REASON_RATE_LIMITED, limited.reason)

        // After 10 minutes from the 1st rebuild, allowed again
        val afterWindow = 1_000_000L + HaWatchdog.REBUILD_WINDOW_MS + 1L
        val allowed = wd.evaluate(cfg, afterWindow, true, true, true, false, false, false, 0L, false, 0L, 0L, false, 0L)
        assertEquals(HaWatchdogAction.REBUILD_WS, allowed.action)
    }

    @Test
    fun watchdog_eventLogCappedAt20() {
        val wd = HaWatchdog()
        for (i in 1..25) {
            wd.recordEvent(i * 1000L, "ev_$i")
        }
        val events = wd.recentEvents()
        assertEquals(HaWatchdog.MAX_EVENTS, events.size)
        assertEquals("ev_6", events.first().reason)
        assertEquals("ev_25", events.last().reason)
    }

    @Test
    fun healthDialog_formatSummary_includesMetricsAndNoSecrets() {
        val snap = HaHealthSnapshot(
            wsMode = "auto",
            wsConnected = true,
            lastEventAtMs = 1_700_000_000_000L,
            recoveryCount = 2,
            recentEvents = listOf(HaRecoveryEvent(1_700_000_000_000L, HaWatchdog.REASON_SILENT_WS)),
            retainedEntities = 120,
            historyEntities = 8,
            trimCount = 3,
            usedMemoryMb = 42,
            maxMemoryMb = 128,
            memoryPercent = 32,
        )
        val en = HaHealthDialog.formatSummary(snap, 1_700_000_010_000L, HaLocale.EN, ZoneOffset.UTC)
        assertTrue(en.contains("Connected"))
        assertTrue(en.contains("120"))
        assertTrue(en.contains("8"))
        assertTrue(en.contains("3"))
        assertTrue(en.contains("42 / 128 MB"))
        assertTrue(en.contains(HaWatchdog.REASON_SILENT_WS))
        assertFalse(en.contains("Bearer"))
        assertFalse(en.contains("http://"))

        val zh = HaHealthDialog.formatSummary(snap, 1_700_000_010_000L, HaLocale.ZH_TW, ZoneOffset.UTC)
        assertTrue(zh.contains("保留實體數：120"))
        assertTrue(zh.contains("歷史實體數：8"))
        assertTrue(zh.contains("記憶體裁剪次數：3"))
    }

    // ---- 2. Memory guard & state trimming ----

    @Test
    fun memoryGuard_trimStates_underLimitReturnsOriginalInstance() {
        val states = (1..50).associate { "light.l$it" to entity("light.l$it") }
        val cfg = HaDashboardConfig(memoryGuard = HaMemoryGuardConfig(enabled = true, maxEntities = 100))
        val result = HaMemoryGuard.trimStates(states, cfg)
        assertSame(states, result)
    }

    @Test
    fun memoryGuard_trimStates_preservesPinnedAndClimateFirst() {
        val cfg = HaDashboardConfig(
            buttons = listOf(HaButton("Lamp", "light.pinned", stateEntity = "switch.pinned_state")),
            appliances = listOf(HaAppliance("sensor.washer_status", "Washer")),
            climateSensors = listOf("sensor.pinned_climate"),
            batteryGuard = HaBatteryGuardConfig(
                enabled = true,
                batteryEntity = "sensor.dev_bat",
                plugEntity = "switch.dev_plug",
            ),
            memoryGuard = HaMemoryGuardConfig(enabled = true, maxEntities = 100),
        )
        val states = LinkedHashMap<String, HaEntity>()
        states["light.pinned"] = entity("light.pinned", lastChangedMillis = 1L)
        states["switch.pinned_state"] = entity("switch.pinned_state", lastChangedMillis = 1L)
        states["sensor.washer_status"] = entity("sensor.washer_status", state = "running", lastChangedMillis = 1L)
        states["sensor.pinned_climate"] = entity("sensor.pinned_climate", state = "24", unit = "°C", deviceClass = "temperature", lastChangedMillis = 1L)
        states["sensor.dev_bat"] = entity("sensor.dev_bat", state = "70", lastChangedMillis = 1L)
        states["switch.dev_plug"] = entity("switch.dev_plug", state = "on", lastChangedMillis = 1L)
        for (i in 1..20) {
            val id = "sensor.room_${i}_temp"
            states[id] = entity(id, state = "23", unit = "°C", deviceClass = "temperature", lastChangedMillis = 100L + i)
        }
        for (i in 1..150) {
            val id = "binary_sensor.other_$i"
            states[id] = entity(id, state = "off", lastChangedMillis = 1_000L + i)
        }

        val trimmed = HaMemoryGuard.trimStates(states, cfg, maxEntities = 100)
        assertEquals(100, trimmed.size)
        // All 6 pinned entities kept despite oldest timestamps
        assertTrue(trimmed.containsKey("light.pinned"))
        assertTrue(trimmed.containsKey("switch.pinned_state"))
        assertTrue(trimmed.containsKey("sensor.washer_status"))
        assertTrue(trimmed.containsKey("sensor.pinned_climate"))
        assertTrue(trimmed.containsKey("sensor.dev_bat"))
        assertTrue(trimmed.containsKey("switch.dev_plug"))
        // All 20 climate sensors kept ahead of non-climate entities
        for (i in 1..20) {
            assertTrue("Missing climate sensor $i", trimmed.containsKey("sensor.room_${i}_temp"))
        }
        // Most recent non-climate entity kept, oldest dropped
        assertTrue(trimmed.containsKey("binary_sensor.other_150"))
        assertFalse(trimmed.containsKey("binary_sensor.other_1"))
    }

    @Test
    fun memoryGuard_trimStates_isDeterministic() {
        val cfg = HaDashboardConfig(memoryGuard = HaMemoryGuardConfig(enabled = true, maxEntities = 100))
        val states = (1..140).associate { i ->
            val id = "switch.item_%03d".format(i)
            id to entity(id, lastChangedMillis = (i % 5).toLong() * 1000L)
        }
        val a = HaMemoryGuard.trimStates(states, cfg, maxEntities = 100)
        val b = HaMemoryGuard.trimStates(states, cfg, maxEntities = 100)
        assertEquals(a.keys.toList(), b.keys.toList())
    }

    @Test
    fun memoryGuard_trimStates_aggressiveHalvesLimit() {
        val cfg = HaDashboardConfig(memoryGuard = HaMemoryGuardConfig(enabled = true, maxEntities = 400))
        val states = (1..350).associate { i -> "switch.s$i" to entity("switch.s$i", lastChangedMillis = i.toLong()) }
        val normal = HaMemoryGuard.trimStates(states, cfg, maxEntities = 400, aggressive = false)
        assertSame(states, normal)
        val aggressive = HaMemoryGuard.trimStates(states, cfg, maxEntities = 400, aggressive = true)
        assertEquals(200, aggressive.size)
    }

    @Test
    fun memoryGuard_shouldTrimRealtime_usesOverflowThreshold() {
        val cfg = HaMemoryGuardConfig(enabled = true, maxEntities = 200)
        assertFalse(HaMemoryGuard.shouldTrimRealtime(200, cfg))
        assertFalse(HaMemoryGuard.shouldTrimRealtime(210, cfg))
        assertTrue(HaMemoryGuard.shouldTrimRealtime(221, cfg))
        assertFalse(HaMemoryGuard.shouldTrimRealtime(500, cfg.copy(enabled = false)))
    }

    @Test
    fun memoryGuard_heapUsageAndTrimLevel() {
        assertEquals(85, HaMemoryGuard.heapUsagePercent(totalBytes = 100, freeBytes = 15, maxBytes = 100))
        assertTrue(HaMemoryGuard.isHeapUnderPressure(totalBytes = 100, freeBytes = 15, maxBytes = 100))
        assertFalse(HaMemoryGuard.isHeapUnderPressure(totalBytes = 100, freeBytes = 20, maxBytes = 100))
        assertFalse(HaMemoryGuard.shouldTrimForLevel(0))
        assertTrue(HaMemoryGuard.shouldTrimForLevel(HaMemoryGuard.TRIM_LEVEL_RUNNING_MODERATE))
    }

    // ---- 3. Climate history pruning ----

    @Test
    fun climateHistory_prune_removesExpiredPointsAndEmptyEntities() {
        val hist = HaClimateHistory(windowMs = 24L * 3600_000L, bucketMs = 5L * 60_000L)
        val now = 100L * 3600_000L
        hist.add("sensor.old_only", now - 25L * 3600_000L, 21.0)
        hist.add("sensor.mixed", now - 25L * 3600_000L, 20.0)
        hist.add("sensor.mixed", now - 1L * 3600_000L, 23.5)

        val evicted = hist.prune(nowMs = now, maxEntities = 10)
        assertEquals(1, evicted)
        assertFalse("sensor.old_only" in hist.entities())
        assertTrue("sensor.mixed" in hist.entities())
        assertEquals(1, hist.series("sensor.mixed", now).size)
    }

    @Test
    fun climateHistory_prune_capsEntitiesPrioritizingPinnedClimateSensors() {
        val hist = HaClimateHistory(windowMs = 24L * 3600_000L, bucketMs = 5L * 60_000L)
        val now = 100L * 3600_000L
        hist.add("sensor.pinned_room", now - 10L * 3600_000L, 22.0)
        for (i in 1..12) {
            hist.add("sensor.extra_$i", now - (13 - i) * 60_000L, 20.0 + i)
        }

        val evicted = hist.prune(nowMs = now, maxEntities = 8, pinnedEntityIds = setOf("sensor.pinned_room"))
        assertEquals(5, evicted)
        assertEquals(8, hist.entities().size)
        assertTrue("sensor.pinned_room" in hist.entities())
        assertTrue("sensor.extra_12" in hist.entities())
        assertFalse("sensor.extra_1" in hist.entities())
    }

    // ---- 4. UI coalescer ----

    @Test
    fun uiCoalescer_visibleVsBackgroundIntervals() {
        val c = HaUiCoalescer(visibleIntervalMs = 500L, backgroundIntervalMs = 2_000L)
        assertEquals(0L, c.delayForNextDraw(10_000L, panelOpen = true, powerSaveActive = false))
        c.markDrawn(10_000L)
        assertEquals(300L, c.delayForNextDraw(10_200L, panelOpen = true, powerSaveActive = false))
        assertEquals(0L, c.delayForNextDraw(10_500L, panelOpen = true, powerSaveActive = false))

        // Panel closed or power-save uses 2000ms
        assertEquals(1_800L, c.delayForNextDraw(10_200L, panelOpen = false, powerSaveActive = false))
        assertEquals(1_800L, c.delayForNextDraw(10_200L, panelOpen = true, powerSaveActive = true))
        assertEquals(0L, c.delayForNextDraw(12_000L, panelOpen = false, powerSaveActive = false))
    }

    @Test
    fun uiCoalescer_forceImmediateAndPendingTracking() {
        val c = HaUiCoalescer(visibleIntervalMs = 500L, backgroundIntervalMs = 2_000L)
        c.markDrawn(1_000L)
        c.markPending()
        assertTrue(c.pending)
        assertEquals(0L, c.delayForNextDraw(1_100L, panelOpen = true, powerSaveActive = false, forceImmediate = true))
        c.markDrawn(1_100L)
        assertFalse(c.pending)
    }

    // ---- 5. Widget snapshot ----

    @Test
    fun widgetSnapshot_build_normalLimitsAppliancesAndIncludesClimate() {
        val cfg = HaDashboardConfig(
            appliances = listOf(
                HaAppliance("sensor.washer_status", "Washer"),
                HaAppliance("sensor.dishwasher_status", "Dishwasher"),
                HaAppliance("sensor.dryer_status", "Dryer"),
                HaAppliance("sensor.extra_status", "Extra"),
            ),
            stateLabels = mapOf("running" to "Running", "finished" to "Finished"),
            widget = HaWidgetConfig(enabled = true, privacy = false),
        )
        val states = listOf(
            entity("sensor.washer_status", state = "running"),
            entity("sensor.dishwasher_status", state = "finished"),
            entity("sensor.dryer_status", state = "running"),
            entity("sensor.extra_status", state = "running"),
            entity("sensor.living_temp", state = "24.5", name = "Living room temperature", unit = "°C", deviceClass = "temperature"),
            entity("sensor.living_hum", state = "55", name = "Living room humidity", unit = "%", deviceClass = "humidity"),
        )
        val snap = HaWidgetSnapshot.build(states, cfg, connected = true, nowMs = 1_700_000_000_000L)
        assertTrue(snap.connected)
        assertEquals(3, snap.appliances.size)
        assertTrue(snap.appliances[0].contains("Washer"))
        assertTrue(snap.climateSummary.contains("24.5°C"))
        val display = snap.toDisplay(1_700_000_000_000L, HaLocale.EN, ZoneOffset.UTC)
        assertTrue(display.showClimate)
        assertTrue(display.statusLine.contains("Connected"))
    }

    @Test
    fun widgetSnapshot_build_privacyHidesHomeStateAndNoSensitiveData() {
        val cfg = HaDashboardConfig(
            appliances = listOf(HaAppliance("sensor.washer_status", "Washer")),
            widget = HaWidgetConfig(enabled = true, privacy = true),
        )
        val states = listOf(
            entity("sensor.washer_status", state = "running"),
            entity("sensor.living_temp", state = "25", name = "Living room temperature", unit = "°C", deviceClass = "temperature"),
        )
        val snap = HaWidgetSnapshot.build(states, cfg, connected = true, nowMs = 1_700_000_000_000L)
        assertTrue(snap.privacy)
        assertTrue(snap.appliances.isEmpty())
        assertEquals("", snap.climateSummary)
        val display = snap.toDisplay(1_700_000_000_000L, HaLocale.ZH_TW, ZoneOffset.UTC)
        assertEquals("點擊開啟看板", display.statusLine)
        assertFalse(display.showClimate)
        assertEquals("", display.appliancesText)
    }

    @Test
    fun widgetSnapshot_build_disabledShowsDisabledHint() {
        val cfg = HaDashboardConfig(widget = HaWidgetConfig(enabled = false, privacy = false))
        val snap = HaWidgetSnapshot.build(emptyList(), cfg, connected = true, nowMs = 1_700_000_000_000L)
        assertFalse(snap.enabled)
        val display = snap.toDisplay(1_700_000_000_000L, HaLocale.EN, ZoneOffset.UTC)
        assertTrue(display.statusLine.contains("disabled", ignoreCase = true))
        assertFalse(display.showClimate)
    }

    @Test
    fun widgetSnapshot_staleAfter30Minutes() {
        val t0 = 1_700_000_000_000L
        val snap = HaWidgetSnapshot(connected = true, updatedAtMs = t0, privacy = false, enabled = true)
        assertFalse(snap.isStale(t0 + 29L * 60_000L))
        assertTrue(snap.isStale(t0 + 30L * 60_000L))
        val display = snap.toDisplay(t0 + 31L * 60_000L, HaLocale.EN, ZoneOffset.UTC)
        assertTrue(display.statusLine.contains("stale", ignoreCase = true))
    }

    @Test
    fun widgetSnapshot_jsonRoundTrip_andContainsNoSecretsOrEntityIds() {
        val orig = HaWidgetSnapshot(
            connected = true,
            appliances = listOf("Washer Running", "Dishwasher Finished"),
            climateSummary = "Living room 24.5°C 55%",
            updatedAtMs = 1_700_000_000_000L,
            privacy = false,
            enabled = true,
        )
        val json = orig.toJson()
        assertFalse(json.contains("token"))
        assertFalse(json.contains("http://"))
        assertFalse(json.contains("sensor."))
        val parsed = HaWidgetSnapshot.fromJson(json)
        assertEquals(orig, parsed)
        assertNull(HaWidgetSnapshot.fromJson("{bad json"))
    }

    @Test
    fun widgetSnapshot_fileSaveLoadAndDelete() {
        val dir = java.nio.file.Files.createTempDirectory("ha_widget_test_").toFile()
        try {
            val file = File(dir, "ha/widget-snapshot.json")
            val snap = HaWidgetSnapshot(
                connected = true,
                appliances = listOf("Washer Finished"),
                climateSummary = "Living room 24°C",
                updatedAtMs = 1_700_000_000_000L,
                privacy = false,
                enabled = true,
            )
            assertTrue(HaWidgetSnapshot.save(file, snap))
            assertEquals(snap, HaWidgetSnapshot.load(file))
            assertTrue(HaWidgetSnapshot.delete(file))
            assertNull(HaWidgetSnapshot.load(file))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun widgetSnapshot_throttleSkipsUnchangedAndAllowsUrgent() {
        val t0 = 1_000_000L
        val a = HaWidgetSnapshot(connected = true, appliances = listOf("Washer Running"), updatedAtMs = t0, privacy = false, enabled = true)
        val aLater = a.copy(updatedAtMs = t0 + 120_000L)
        val b = a.copy(appliances = listOf("Washer Finished"), updatedAtMs = t0 + 5_000L)

        // Content unchanged -> never push
        assertFalse(HaWidgetSnapshot.shouldPushUpdate(a, aLater, t0, t0 + 120_000L, urgent = true))
        // Changed within 60s -> blocked when non-urgent, allowed when urgent
        assertFalse(HaWidgetSnapshot.shouldPushUpdate(a, b, t0, t0 + 5_000L, urgent = false))
        assertTrue(HaWidgetSnapshot.shouldPushUpdate(a, b, t0, t0 + 5_000L, urgent = true))
        // Changed after 60s -> allowed when non-urgent
        assertTrue(HaWidgetSnapshot.shouldPushUpdate(a, b, t0, t0 + 60_000L, urgent = false))
    }

    // ---- 6. Quick access & shortcuts ----

    @Test
    fun quickAccess_parseAction_openPanelAndValidButtonIndex() {
        val cfg = HaDashboardConfig(
            buttons = listOf(
                HaButton("Lamp", "light.living"),
                HaButton("Fan", "fan.bedroom"),
            ),
        )
        assertEquals(HaQuickAction.OpenPanel, HaQuickAccess.parseAction(HaQuickAccess.ACTION_OPEN_PANEL, -1, cfg))
        val btnAction = HaQuickAccess.parseAction(HaQuickAccess.ACTION_RUN_BUTTON, 1, cfg)
        assertTrue(btnAction is HaQuickAction.ConfirmButton)
        assertEquals(1, (btnAction as HaQuickAction.ConfirmButton).index)
        assertEquals("Fan", btnAction.button.label)
    }

    @Test
    fun quickAccess_parseAction_rejectsInvalidOrOutOfRangeInput() {
        val cfg = HaDashboardConfig(buttons = listOf(HaButton("Lamp", "light.living")))
        assertNull(HaQuickAccess.parseAction(null, 0, cfg))
        assertNull(HaQuickAccess.parseAction("", 0, cfg))
        assertNull(HaQuickAccess.parseAction("execute_script", 0, cfg))
        assertNull(HaQuickAccess.parseAction(HaQuickAccess.ACTION_RUN_BUTTON, -1, cfg))
        assertNull(HaQuickAccess.parseAction(HaQuickAccess.ACTION_RUN_BUTTON, 1, cfg))
        assertNull(HaQuickAccess.parseAction(HaQuickAccess.ACTION_RUN_BUTTON, 99, cfg))
    }

    @Test
    fun quickAccess_launcherShortcuts_preservesNonHaIdsAndCapsAt3() {
        val desired = HaQuickAccess.desiredShortcutIds(buttonCount = 5)
        assertEquals(listOf("ha_open_panel", "ha_button_0", "ha_button_1"), desired)

        val existing = listOf("other_app_shortcut", "ha_open_panel", "ha_button_0", "ha_button_1", "ha_obsolete")
        val desiredSmall = HaQuickAccess.desiredShortcutIds(buttonCount = 1)
        val toRemove = HaQuickAccess.shortcutIdsToRemove(existing, desiredSmall)
        assertEquals(listOf("ha_button_1", "ha_obsolete"), toRemove)
        assertFalse("other_app_shortcut" in toRemove)
    }

    @Test
    fun quickAccess_publicNotificationBody_containsNoPrivateDetails() {
        val en = HaQuickAccess.publicNotificationBody(HaLocale.EN)
        val zh = HaQuickAccess.publicNotificationBody(HaLocale.ZH_TW)
        val ja = HaQuickAccess.publicNotificationBody(HaLocale.JA)
        assertTrue(en.isNotBlank())
        assertTrue(zh.isNotBlank())
        assertTrue(ja.isNotBlank())
        assertFalse(en.contains("sensor."))
    }

    // ---- 7. Config defaults, parsing, clamping, transfer round-trip ----

    @Test
    fun config_newFieldsDefaults() {
        val cfg = HaDashboardConfig.parse("{}")
        assertEquals(HaWatchdogConfig(enabled = true, silentMinutes = 15), cfg.watchdog)
        assertEquals(HaMemoryGuardConfig(enabled = true, maxEntities = 600, maxHistoryEntities = 64), cfg.memoryGuard)
        assertEquals(HaWidgetConfig(enabled = true, privacy = true), cfg.widget)
        assertFalse(cfg.lockScreenShortcuts)
    }

    @Test
    fun config_newFieldsClampingAndBadValueFallback() {
        val raw = """
            {
              "watchdog": { "enabled": "yes", "silent_minutes": 999 },
              "memory_guard": { "enabled": false, "max_entities": 10, "max_history_entities": 999 },
              "widget": { "enabled": "bad", "privacy": false },
              "lock_screen_shortcuts": "nope"
            }
        """.trimIndent()
        val cfg = HaDashboardConfig.parse(raw)
        assertTrue(cfg.watchdog.enabled)
        assertEquals(240, cfg.watchdog.silentMinutes)
        assertFalse(cfg.memoryGuard.enabled)
        assertEquals(100, cfg.memoryGuard.maxEntities)
        assertEquals(512, cfg.memoryGuard.maxHistoryEntities)
        assertTrue(cfg.widget.enabled)
        assertFalse(cfg.widget.privacy)
        assertFalse(cfg.lockScreenShortcuts)
    }

    @Test
    fun configTransfer_roundTripAndUnknownFieldPreservation() {
        val raw = """
            {
              "custom_extra": "keep_me",
              "watchdog": { "enabled": false, "silent_minutes": 30 },
              "memory_guard": { "enabled": true, "max_entities": 450, "max_history_entities": 32 },
              "widget": { "enabled": true, "privacy": false },
              "lock_screen_shortcuts": true
            }
        """.trimIndent()
        val imp = HaConfigTransfer.validateAndSanitize(raw)
        assertTrue(imp.ok)
        assertFalse(imp.config.watchdog.enabled)
        assertEquals(30, imp.config.watchdog.silentMinutes)
        assertEquals(450, imp.config.memoryGuard.maxEntities)
        assertEquals(32, imp.config.memoryGuard.maxHistoryEntities)
        assertFalse(imp.config.widget.privacy)
        assertTrue(imp.config.lockScreenShortcuts)

        val exported = HaConfigTransfer.exportJson(imp.config, raw)
        assertTrue(exported.contains("\"custom_extra\""))
        val reparsed = HaDashboardConfig.parse(exported)
        assertEquals(imp.config.watchdog, reparsed.watchdog)
        assertEquals(imp.config.memoryGuard, reparsed.memoryGuard)
        assertEquals(imp.config.widget, reparsed.widget)
        assertEquals(imp.config.lockScreenShortcuts, reparsed.lockScreenShortcuts)
    }

    @Test
    fun configTransfer_rejectsOutOfRangeNewFields() {
        assertFalse(HaConfigTransfer.validateAndSanitize("""{"watchdog":{"silent_minutes":1}}""").ok)
        assertFalse(HaConfigTransfer.validateAndSanitize("""{"watchdog":{"silent_minutes":241}}""").ok)
        assertFalse(HaConfigTransfer.validateAndSanitize("""{"memory_guard":{"max_entities":50}}""").ok)
        assertFalse(HaConfigTransfer.validateAndSanitize("""{"memory_guard":{"max_history_entities":4}}""").ok)
        assertFalse(HaConfigTransfer.validateAndSanitize("""{"widget":{"privacy":"yes"}}""").ok)
        assertFalse(HaConfigTransfer.validateAndSanitize("""{"lock_screen_shortcuts":1}""").ok)
    }

    // ---- 8. Editor & undo ----

    @Test
    fun editor_newSettingsValidationAndUndo() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        assertFalse(editor.setWatchdog(true, silentMinutes = 1))
        assertTrue(editor.setWatchdog(false, silentMinutes = 45))
        assertFalse(editor.config.watchdog.enabled)
        assertEquals(45, editor.config.watchdog.silentMinutes)

        assertFalse(editor.setMemoryGuard(true, maxEntities = 50, maxHistoryEntities = 64))
        assertFalse(editor.setMemoryGuard(true, maxEntities = 600, maxHistoryEntities = 4))
        assertTrue(editor.setMemoryGuard(true, maxEntities = 300, maxHistoryEntities = 24))
        assertEquals(300, editor.config.memoryGuard.maxEntities)
        assertEquals(24, editor.config.memoryGuard.maxHistoryEntities)

        assertTrue(editor.setWidget(enabled = true, privacy = false))
        assertFalse(editor.config.widget.privacy)

        assertTrue(editor.setLockScreenShortcuts(true))
        assertTrue(editor.config.lockScreenShortcuts)
        assertTrue(editor.validate().isEmpty())

        assertTrue(editor.undo())
        assertFalse(editor.config.lockScreenShortcuts)
        assertTrue(editor.undo())
        assertTrue(editor.config.widget.privacy)
        assertTrue(editor.undo())
        assertEquals(600, editor.config.memoryGuard.maxEntities)
        assertTrue(editor.undo())
        assertTrue(editor.config.watchdog.enabled)
        assertNotNull(editor.toJson())
    }
}
