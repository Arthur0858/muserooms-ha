package io.github.muserooms.ha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HaUpgradeConfigTest {
    @Test fun clockScaleDefaultsAndClamps() {
        assertEquals(1.0f, HaDashboardConfig.parse("{}").clockScale, 0f)
        assertEquals(1.22f, HaDashboardConfig.parse("""{"clock_scale": 1.22}""").clockScale, 0.0001f)
        assertEquals(0.8f, HaDashboardConfig.parse("""{"clock_scale": 0.3}""").clockScale, 0f)
        assertEquals(1.6f, HaDashboardConfig.parse("""{"clock_scale": 4}""").clockScale, 0f)
        assertEquals(1.0f, HaDashboardConfig.parse("""{"clock_scale": "big"}""").clockScale, 0f)
        assertEquals(0.8f, HaDashboardConfig.clampClockScale(-5.0), 0f)
        assertEquals(1.6f, HaDashboardConfig.clampClockScale(Double.POSITIVE_INFINITY), 0f)
        assertEquals(1.0f, HaDashboardConfig.clampClockScale(Double.NaN), 0f)
    }

    @Test fun newFieldDefaults() {
        val c = HaDashboardConfig.parse("{}")
        assertTrue(c.burnInShift)
        assertTrue(c.announceOnFinish)
        assertEquals(setOf("finished", "complete", "done"), c.announceStates)
        assertEquals("", c.quietHours)
        val d = HaDashboardConfig.parse("""{"burn_in_shift": false, "announce_on_finish": false,
            "announce_states": ["Finished", "End"], "quiet_hours": "23:00-06:00"}""")
        assertFalse(d.burnInShift)
        assertFalse(d.announceOnFinish)
        assertEquals(setOf("finished", "end"), d.announceStates)
        assertEquals("23:00-06:00", d.quietHours)
        assertEquals("", HaDashboardConfig.parse("""{"quiet_hours": "25:00-06:00"}""").quietHours)
    }

    @Test fun saveRoundTrip() {
        val dir = File.createTempFile("ha-save", "").let { it.delete(); it.mkdirs(); it }
        try {
            val f = File(dir, "ha/dashboard.json")
            val originalJson = """{
              "buttons": [
                {"label": "Lamp", "entity_id": "light.living_room", "action": "toggle", "spoken": "Lamp", "spoken_off": "Lamp off"},
                {"label": "Movie", "entity_id": "scene.movie_night"}
              ],
              "appliances": [{"entity_id": "sensor.washer_status", "label": "Washer", "hide_when_idle": true}],
              "state_labels": {"finished": "Done"},
              "idle_states": ["off"],
              "all_idle_label": "Idle",
              "exclude_sensors": ["battery"],
              "group_climate_by_room": false,
              "max_climate_rooms": 4,
              "clock_scale": 1.22,
              "burn_in_shift": false,
              "announce_on_finish": false,
              "announce_states": ["finished"],
              "quiet_hours": "23:00-06:00",
              "custom_note": "kept"
            }"""
            val original = HaDashboardConfig.parse(originalJson)
            f.parentFile.mkdirs()
            f.writeText(originalJson)
            assertTrue(HaDashboardConfig.save(f, original))
            assertTrue(f.isFile)
            assertEquals(original, HaDashboardConfig.load(f))
            assertTrue(f.readText().contains("custom_note"))
            assertFalse(File(dir, "ha/dashboard.json.tmp").exists())

            val changed = original.withButtons(original.buttons + HaButton("Plug", "switch.plug"))
            assertTrue(HaDashboardConfig.save(f, changed))
            val back = HaDashboardConfig.load(f)
            assertEquals(changed, back)
            assertEquals(3, back.buttons.size)
            assertEquals("Lamp off", back.buttons[0].spokenOff)
        } finally {
            dir.deleteRecursively()
        }
    }
}

class HaQuietHoursTest {
    private fun at(h: Int, m: Int = 0) = h * 60 + m

    @Test fun overnightRangeWrapsPastMidnight() {
        val q = "23:00-06:00"
        assertTrue(HaQuietHours.isQuiet(q, at(23)))
        assertTrue(HaQuietHours.isQuiet(q, at(23, 30)))
        assertTrue(HaQuietHours.isQuiet(q, at(0)))
        assertTrue(HaQuietHours.isQuiet(q, at(5, 59)))
        assertFalse(HaQuietHours.isQuiet(q, at(6)))
        assertFalse(HaQuietHours.isQuiet(q, at(12)))
        assertFalse(HaQuietHours.isQuiet(q, at(22, 59)))
    }

    @Test fun daytimeRangeAndInvalid() {
        assertTrue(HaQuietHours.isQuiet("13:00-14:30", at(13)))
        assertTrue(HaQuietHours.isQuiet("13:00-14:30", at(14, 29)))
        assertFalse(HaQuietHours.isQuiet("13:00-14:30", at(14, 30)))
        assertFalse(HaQuietHours.isQuiet("13:00-14:30", at(2)))
        assertFalse(HaQuietHours.isQuiet("", at(2)))
        assertFalse(HaQuietHours.isQuiet(null, at(2)))
        assertFalse(HaQuietHours.isQuiet("night", at(2)))
        assertFalse(HaQuietHours.isQuiet("08:00-08:00", at(8)))
    }
}

class HaApplianceAlertTrackerTest {
    private val cfg = HaDashboardConfig.parse("""{
      "appliances": [
        {"entity_id": "sensor.washer", "label": "Washer"},
        {"entity_id": "sensor.dryer", "label": "Dryer"}
      ],
      "state_labels": {"finished": "Finished"}
    }""")

    private fun st(washer: String, dryer: String = "off") = HaApi.parseStates("""[
      {"entity_id":"sensor.washer","state":"$washer","attributes":{}},
      {"entity_id":"sensor.dryer","state":"$dryer","attributes":{}}
    ]""")

    private val noon = 12 * 60

    @Test fun coldStartNeverAnnounces() {
        val t = HaApplianceAlertTracker()
        assertTrue(t.onPoll(st("finished"), cfg, true, noon).isEmpty())
        assertTrue(t.onPoll(st("finished"), cfg, true, noon).isEmpty())
    }

    @Test fun announcesRunningToFinishedOnce() {
        val t = HaApplianceAlertTracker()
        t.onPoll(st("off"), cfg, true, noon)
        assertTrue(t.onPoll(st("running"), cfg, true, noon).isEmpty())
        assertEquals(listOf("Washer Finished"), t.onPoll(st("finished"), cfg, true, noon))
        assertTrue(t.onPoll(st("finished"), cfg, true, noon).isEmpty())
        assertTrue(t.onPoll(st("complete"), cfg, true, noon).isEmpty())
    }

    @Test fun pausedCountsAsActiveAndIdleDoesNot() {
        val t = HaApplianceAlertTracker()
        t.onPoll(st("paused"), cfg, true, noon)
        assertEquals(listOf("Washer done"), t.onPoll(st("done"), cfg, true, noon))
        t.onPoll(st("off"), cfg, true, noon)
        assertTrue(t.onPoll(st("finished"), cfg, true, noon).isEmpty())
    }

    @Test fun announcesAgainOnNextCycle() {
        val t = HaApplianceAlertTracker()
        t.onPoll(st("running"), cfg, true, noon)
        assertEquals(1, t.onPoll(st("finished"), cfg, true, noon).size)
        t.onPoll(st("running"), cfg, true, noon)
        assertEquals(1, t.onPoll(st("finished"), cfg, true, noon).size)
    }

    @Test fun dropoutKeepsPreviousState() {
        val t = HaApplianceAlertTracker()
        t.onPoll(st("washing"), cfg, true, noon)
        assertTrue(t.onPoll(st("unavailable"), cfg, true, noon).isEmpty())
        assertEquals(listOf("Washer Finished"), t.onPoll(st("finished"), cfg, true, noon))
    }

    @Test fun suppressedByQuietHoursTtsAndFlag() {
        fun run(c: HaDashboardConfig, tts: Boolean, minute: Int): List<String> {
            val t = HaApplianceAlertTracker()
            t.onPoll(st("running"), c, tts, minute)
            return t.onPoll(st("finished"), c, tts, minute)
        }
        val quiet = cfg.copy(quietHours = "23:00-06:00")
        assertTrue(run(quiet, true, 2 * 60).isEmpty())
        assertEquals(1, run(quiet, true, noon).size)
        assertTrue(run(cfg, false, noon).isEmpty())
        assertTrue(run(cfg.copy(announceOnFinish = false), true, noon).isEmpty())
    }

    @Test fun suppressedFinishIsNotAnnouncedLater() {
        val quiet = cfg.copy(quietHours = "23:00-06:00")
        val t = HaApplianceAlertTracker()
        t.onPoll(st("running"), quiet, true, 60)
        assertTrue(t.onPoll(st("finished"), quiet, true, 2 * 60).isEmpty())
        assertTrue(t.onPoll(st("finished"), quiet, true, noon).isEmpty())
    }

    @Test fun tracksEachApplianceSeparately() {
        val t = HaApplianceAlertTracker()
        t.onPoll(st("running", "drying"), cfg, true, noon)
        assertEquals(listOf("Washer Finished", "Dryer Finished"), t.onPoll(st("finished", "finished"), cfg, true, noon))
    }

    @Test fun cjkPhraseHasNoSpace() {
        assertEquals("滾筒已完成", HaApplianceAlertTracker.phrase("滾筒", "已完成"))
        assertEquals("Washer Finished", HaApplianceAlertTracker.phrase("Washer", "Finished"))
    }
}

class HaButtonPickerTest {
    private val states = HaApi.parseStates("""[
      {"entity_id":"sensor.washer_status","state":"off","attributes":{"friendly_name":"Washer"}},
      {"entity_id":"switch.coffee_maker","state":"off","attributes":{"friendly_name":"Coffee maker"}},
      {"entity_id":"light.living_room","state":"on","attributes":{"friendly_name":"Living room lamp"}},
      {"entity_id":"light.desk","state":"off","attributes":{"friendly_name":"Desk lamp"}},
      {"entity_id":"cover.living_room_curtain","state":"closed","attributes":{"friendly_name":"Curtain"}},
      {"entity_id":"scene.movie_night","state":"unknown","attributes":{"friendly_name":"Movie night"}},
      {"entity_id":"script.bedtime","state":"off","attributes":{}},
      {"entity_id":"climate.ac","state":"off","attributes":{}}
    ]""")

    private val current = listOf(
        HaButton("Lamp", "light.living_room", "toggle", "Lamp on", "Lamp off"),
        HaButton("Old", "switch.removed_plug"),
    )

    @Test fun listsControllableDomainsSortedAndPrechecks() {
        val c = HaButtonPicker.choices(states, current)
        assertFalse(c.any { it.entityId.startsWith("sensor.") || it.entityId.startsWith("climate.") })
        assertEquals(listOf("light", "light", "switch", "switch", "cover", "scene", "script"), c.map { it.domain })
        assertEquals(listOf("Desk lamp", "Living room lamp"), c.filter { it.domain == "light" }.map { it.name })
        assertTrue(c.first { it.entityId == "light.living_room" }.checked)
        assertTrue(c.first { it.entityId == "switch.removed_plug" }.checked)
        assertFalse(c.first { it.entityId == "switch.coffee_maker" }.checked)
        assertEquals("bedtime", c.first { it.entityId == "script.bedtime" }.name)
    }

    @Test fun mergeKeepsCustomFieldsAndAppendsNew() {
        val c = HaButtonPicker.choices(states, current)
        val merged = HaButtonPicker.merge(current, c, setOf("light.living_room", "switch.coffee_maker", "scene.movie_night"))
        assertEquals(HaButton("Lamp", "light.living_room", "toggle", "Lamp on", "Lamp off"), merged[0])
        assertEquals(listOf("light.living_room", "switch.coffee_maker", "scene.movie_night"), merged.map { it.entityId })
        assertEquals(HaButton("Coffee maker", "switch.coffee_maker", "auto"), merged[1])
        assertEquals("Movie night", merged[2].label)
    }
}
