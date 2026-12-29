package io.github.muserooms.ha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HaX100Round1bTest {

    // ---- HaLiveLabel ----

    @Test fun liveLabelDecoratesLiveEnglishAndChinese() {
        assertEquals(
            "● Live ｜ Living room 24.5°C 58%",
            HaLiveLabel.decorate(
                line = "Living room 24.5°C 58%",
                live = true,
                cachedAge = null,
                livePrefix = "● Live",
                cachePrefixFormat = "Cached · %1\$s",
            ),
        )
        assertEquals(
            "● 即時 ｜ 客廳 24.5°C 58%",
            HaLiveLabel.decorate(
                line = "客廳 24.5°C 58%",
                live = true,
                cachedAge = null,
                livePrefix = "● 即時",
                cachePrefixFormat = "離線快取 · %1\$s",
            ),
        )
    }

    @Test fun liveLabelDecoratesCachedAgeEnglishAndChinese() {
        assertEquals(
            "Cached · 5 min ago ｜ Living room 24.5°C",
            HaLiveLabel.decorate(
                line = "Living room 24.5°C",
                live = false,
                cachedAge = "5 min ago",
                livePrefix = "● Live",
                cachePrefixFormat = "Cached · %1\$s",
            ),
        )
        assertEquals(
            "離線快取 · 5 分鐘前 ｜ 客廳 24.5°C",
            HaLiveLabel.decorate(
                line = "客廳 24.5°C",
                live = false,
                cachedAge = "5 分鐘前",
                livePrefix = "● 即時",
                cachePrefixFormat = "離線快取 · %1\$s",
            ),
        )
    }

    @Test fun liveLabelPrefersLiveOverCachedAge() {
        assertEquals(
            "● Live ｜ Washer Running",
            HaLiveLabel.decorate(
                line = "Washer Running",
                live = true,
                cachedAge = "2 min ago",
                livePrefix = "● Live",
                cachePrefixFormat = "Cached · %1\$s",
            ),
        )
    }

    @Test fun liveLabelReturnsPlainLineWhenNeitherLiveNorCached() {
        assertEquals(
            "Living room 24.5°C",
            HaLiveLabel.decorate(
                line = "  Living room 24.5°C  ",
                live = false,
                cachedAge = null,
                livePrefix = "● Live",
                cachePrefixFormat = "Cached · %1\$s",
            ),
        )
        assertEquals(
            "Living room 24.5°C",
            HaLiveLabel.decorate(
                line = "Living room 24.5°C",
                live = false,
                cachedAge = "   ",
                livePrefix = "● Live",
                cachePrefixFormat = "Cached · %1\$s",
            ),
        )
    }

    @Test fun liveLabelHandlesEmptyAndBlankLines() {
        assertEquals(
            "● Live",
            HaLiveLabel.decorate(
                line = "",
                live = true,
                cachedAge = null,
                livePrefix = "● Live",
                cachePrefixFormat = "Cached · %1\$s",
            ),
        )
        assertEquals(
            "Cached · just now",
            HaLiveLabel.decorate(
                line = "   ",
                live = false,
                cachedAge = "just now",
                livePrefix = "● Live",
                cachePrefixFormat = "Cached · %1\$s",
            ),
        )
        assertEquals(
            "",
            HaLiveLabel.decorate(
                line = "",
                live = false,
                cachedAge = null,
                livePrefix = "● Live",
                cachePrefixFormat = "Cached · %1\$s",
            ),
        )
    }

    // ---- HaGuardThrottle ----

    @Test fun guardThrottleAllowsFirstRunWhenNeverRunBefore() {
        assertTrue(HaGuardThrottle.shouldRun(lastRunAtMs = 0L, nowMs = 1_000L))
        assertTrue(HaGuardThrottle.shouldRun(lastRunAtMs = -100L, nowMs = 1_000L))
    }

    @Test fun guardThrottleEnforcesMinIntervalAndAllowsAtBoundary() {
        assertFalse(HaGuardThrottle.shouldRun(lastRunAtMs = 100_000L, nowMs = 159_999L))
        assertTrue(HaGuardThrottle.shouldRun(lastRunAtMs = 100_000L, nowMs = 160_000L))
        assertTrue(HaGuardThrottle.shouldRun(lastRunAtMs = 100_000L, nowMs = 200_000L))
        assertFalse(HaGuardThrottle.shouldRun(lastRunAtMs = 100_000L, nowMs = 104_999L, minIntervalMs = 5_000L))
        assertTrue(HaGuardThrottle.shouldRun(lastRunAtMs = 100_000L, nowMs = 105_000L, minIntervalMs = 5_000L))
    }

    @Test fun guardThrottleBlocksWhenClockMovesBackwards() {
        assertFalse(HaGuardThrottle.shouldRun(lastRunAtMs = 200_000L, nowMs = 150_000L))
    }

    // ---- HaWsReconnectPolicy & HaRealtimePolicy.cacheReferenceTimeMs ----

    @Test fun wsReconnectPolicySkipsStoppedAndAuthInvalidAndAllowsTransient() {
        assertFalse(HaWsReconnectPolicy.shouldReconnect("stopped"))
        assertFalse(HaWsReconnectPolicy.shouldReconnect("STOPPED"))
        assertFalse(HaWsReconnectPolicy.shouldReconnect("auth_invalid"))
        assertFalse(HaWsReconnectPolicy.shouldReconnect(" auth_invalid "))

        assertTrue(HaWsReconnectPolicy.shouldReconnect(HaApi.MSG_OFFLINE))
        assertTrue(HaWsReconnectPolicy.shouldReconnect(HaApi.MSG_TIMEOUT))
        assertTrue(HaWsReconnectPolicy.shouldReconnect("closed"))
        assertTrue(HaWsReconnectPolicy.shouldReconnect("subscribe_failed"))
    }

    @Test fun cacheReferenceTimePrefersLastSuccessOverCachedSavedAt() {
        assertEquals(200_000L, HaRealtimePolicy.cacheReferenceTimeMs(lastSuccessAtMs = 200_000L, cachedSavedAtMs = 100_000L))
        assertEquals(100_000L, HaRealtimePolicy.cacheReferenceTimeMs(lastSuccessAtMs = 0L, cachedSavedAtMs = 100_000L))
        assertEquals(0L, HaRealtimePolicy.cacheReferenceTimeMs(lastSuccessAtMs = 0L, cachedSavedAtMs = 0L))
    }

    // ---- Event-driven appliance alert via merged realtime state ----

    @Test fun eventDrivenApplianceAlertAnnouncesOnceOnMergedFinishedState() {
        val cfg = HaDashboardConfig(
            appliances = listOf(HaAppliance("sensor.washer_status", "Washer")),
            stateLabels = mapOf("finished" to "Finished"),
            quietHours = "23:00-06:00",
        )
        val tracker = HaApplianceAlertTracker()

        // Initial snapshot primes tracker (washer running)
        var states: Map<String, HaEntity> = mapOf(
            "sensor.washer_status" to HaEntity("sensor.washer_status", "running", "Washer", "", ""),
        )
        assertTrue(tracker.onPoll(states.values.toList(), cfg, ttsEnabled = true, minuteOfDay = 12 * 60).isEmpty())

        // Realtime state_changed event updates washer to finished -> immediate announcement
        val finishedEntity = HaEntity("sensor.washer_status", "finished", "Washer", "", "")
        states = HaStateMerge.apply(states, "sensor.washer_status", finishedEntity)
        assertEquals(
            listOf("Washer Finished"),
            tracker.onPoll(states.values.toList(), cfg, ttsEnabled = true, minuteOfDay = 12 * 60),
        )

        // Duplicate finished event is deduplicated
        assertTrue(tracker.onPoll(states.values.toList(), cfg, ttsEnabled = true, minuteOfDay = 12 * 60).isEmpty())
    }
}
