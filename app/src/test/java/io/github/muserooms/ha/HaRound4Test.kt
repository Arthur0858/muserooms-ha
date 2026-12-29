package io.github.muserooms.ha

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant

class HaRound4Test {
    private fun entity(
        id: String,
        state: String,
        lastChangedMillis: Long? = null,
    ) = HaEntity(
        entityId = id,
        state = state,
        name = id.substringAfter('.'),
        unit = "",
        deviceClass = "",
        lastChangedMillis = lastChangedMillis,
    )

    // ---- Goal A: battery_guard.announce ----

    @Test fun batteryGuardAnnounceDefaultsToFalse() {
        val cfg = HaDashboardConfig.parse(
            """
            {
              "battery_guard": {
                "enabled": true,
                "battery_entity": "sensor.tablet_battery_level",
                "plug_entity": "switch.charger_plug",
                "low": 30,
                "high": 85
              }
            }
            """.trimIndent(),
        )
        assertFalse(cfg.batteryGuard.announce)
        assertFalse(HaDashboardConfig.parse("{}").batteryGuard.announce)
    }

    @Test fun batteryGuardAnnounceParseSaveAndExportRoundTrip() {
        val withAnnounce = HaDashboardConfig.parse(
            """
            {
              "battery_guard": {
                "enabled": true,
                "battery_entity": "sensor.tablet_battery_level",
                "plug_entity": "switch.charger_plug",
                "low": 35,
                "high": 80,
                "announce": true
              }
            }
            """.trimIndent(),
        )
        assertTrue(withAnnounce.batteryGuard.announce)

        val dir = Files.createTempDirectory("ha_r4_announce").toFile()
        try {
            val file = File(dir, "dashboard.json")
            assertTrue(HaDashboardConfig.save(file, withAnnounce))
            val savedTrue = JSONObject(file.readText(Charsets.UTF_8)).getJSONObject("battery_guard")
            assertTrue(savedTrue.has("announce"))
            assertTrue(savedTrue.getBoolean("announce"))
            assertTrue(HaDashboardConfig.load(file).batteryGuard.announce)

            val exportedTrue = JSONObject(HaConfigTransfer.exportJson(withAnnounce)).getJSONObject("battery_guard")
            assertTrue(exportedTrue.has("announce"))
            assertTrue(exportedTrue.getBoolean("announce"))

            val withoutAnnounce = withAnnounce.copy(batteryGuard = withAnnounce.batteryGuard.copy(announce = false))
            assertTrue(HaDashboardConfig.save(file, withoutAnnounce))
            val savedFalse = JSONObject(file.readText(Charsets.UTF_8)).getJSONObject("battery_guard")
            assertFalse(savedFalse.has("announce"))
            assertFalse(HaDashboardConfig.load(file).batteryGuard.announce)

            val exportedFalse = JSONObject(HaConfigTransfer.exportJson(withoutAnnounce)).getJSONObject("battery_guard")
            assertFalse(exportedFalse.has("announce"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun importValidatesBatteryGuardAnnounceBoolean() {
        val okTrue = HaConfigTransfer.validateAndSanitize(
            """{"battery_guard":{"enabled":true,"battery_entity":"sensor.bat","plug_entity":"switch.plug","announce":true}}""",
        )
        assertTrue(okTrue.ok)
        assertTrue(okTrue.config.batteryGuard.announce)

        val okFalse = HaConfigTransfer.validateAndSanitize(
            """{"battery_guard":{"enabled":false,"announce":false}}""",
        )
        assertTrue(okFalse.ok)
        assertFalse(okFalse.config.batteryGuard.announce)

        val badString = HaConfigTransfer.validateAndSanitize(
            """{"battery_guard":{"enabled":true,"announce":"yes"}}""",
        )
        assertFalse(badString.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badString.error)
        assertTrue(badString.detail.contains("announce"))

        val badInt = HaConfigTransfer.validateAndSanitize(
            """{"battery_guard":{"enabled":true,"announce":1}}""",
        )
        assertFalse(badInt.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badInt.error)
        assertTrue(badInt.detail.contains("announce"))
    }

    @Test fun batteryGuardAnnouncementTurnOnAndTurnOff() {
        assertEquals(
            "開始充電，目前電量 32%",
            HaBatteryGuard.announcement(HaGuardAction.TURN_ON, 32, quiet = false, zh = true),
        )
        assertEquals(
            "Charging started, battery 32%",
            HaBatteryGuard.announcement(HaGuardAction.TURN_ON, 32, quiet = false, zh = false),
        )
        assertEquals(
            "充電已停止，目前電量 82%",
            HaBatteryGuard.announcement(HaGuardAction.TURN_OFF, 82, quiet = false, zh = true),
        )
        assertEquals(
            "Charging stopped, battery 82%",
            HaBatteryGuard.announcement(HaGuardAction.TURN_OFF, 82, quiet = false, zh = false),
        )
    }

    @Test fun batteryGuardAnnouncementUnknownBattery() {
        assertEquals(
            "開始充電",
            HaBatteryGuard.announcement(HaGuardAction.TURN_ON, null, quiet = false, zh = true),
        )
        assertEquals(
            "Charging started",
            HaBatteryGuard.announcement(HaGuardAction.TURN_ON, null, quiet = false, zh = false),
        )
        assertEquals(
            "充電已停止",
            HaBatteryGuard.announcement(HaGuardAction.TURN_OFF, null, quiet = false, zh = true),
        )
        assertEquals(
            "Charging stopped",
            HaBatteryGuard.announcement(HaGuardAction.TURN_OFF, null, quiet = false, zh = false),
        )
    }

    @Test fun batteryGuardAnnouncementReturnsNullOnNoneOrQuiet() {
        assertNull(HaBatteryGuard.announcement(HaGuardAction.NONE, 50, quiet = false, zh = true))
        assertNull(HaBatteryGuard.announcement(HaGuardAction.NONE, 50, quiet = false, zh = false))
        assertNull(HaBatteryGuard.announcement(HaGuardAction.TURN_ON, 30, quiet = true, zh = true))
        assertNull(HaBatteryGuard.announcement(HaGuardAction.TURN_OFF, 85, quiet = true, zh = false))
    }

    // ---- Goal B: ISO parsing, lastChangedMillis, HaButtonDetails ----

    @Test fun parseIsoMillisValidAndInvalid() {
        val expected = Instant.parse("2026-12-29T03:00:00.123Z").toEpochMilli()
        assertEquals(expected, HaApi.parseIsoMillis("2026-12-29T03:00:00.123456+00:00"))
        assertEquals(expected, HaApi.parseIsoMillis("  2026-12-29T11:00:00.123456+08:00  "))
        assertEquals(Instant.parse("2026-12-29T03:00:00Z").toEpochMilli(), HaApi.parseIsoMillis("2026-12-29T03:00:00Z"))

        assertNull(HaApi.parseIsoMillis(null))
        assertNull(HaApi.parseIsoMillis(""))
        assertNull(HaApi.parseIsoMillis("   "))
        assertNull(HaApi.parseIsoMillis("not-a-timestamp"))
        assertNull(HaApi.parseIsoMillis("2026-12-29 03:00:00"))
    }

    @Test fun parseStatesPopulatesLastChangedMillis() {
        val body = """
            [
              {
                "entity_id": "light.living_room",
                "state": "on",
                "last_changed": "2026-12-29T03:00:00.123456+00:00",
                "attributes": { "friendly_name": "Living Room Lamp" }
              },
              {
                "entity_id": "switch.fan",
                "state": "off",
                "last_changed": "invalid",
                "attributes": { "friendly_name": "Fan" }
              },
              {
                "entity_id": "lock.front_door",
                "state": "locked",
                "attributes": { "friendly_name": "Front Door" }
              }
            ]
        """.trimIndent()
        val states = HaApi.parseStates(body)
        assertEquals(3, states.size)
        assertEquals(Instant.parse("2026-12-29T03:00:00.123Z").toEpochMilli(), states[0].lastChangedMillis)
        assertNull(states[1].lastChangedMillis)
        assertNull(states[2].lastChangedMillis)
    }

    @Test fun buttonDetailsWithoutStateEntityAndUnknownState() {
        val now = 1_700_000_000_000L
        val btn = HaButton(label = "Living Lamp", entityId = "light.living_room")
        val states = mapOf("light.living_room" to entity("light.living_room", "on", now - 5 * 60_000L))

        val zhText = HaButtonDetails.format(btn, states, now, zh = true)
        assertTrue(zhText.contains("Living Lamp"))
        assertTrue(zhText.contains("light.living_room"))
        assertTrue(zhText.contains("on"))
        assertTrue(zhText.contains("5 分鐘前"))
        assertFalse(zhText.contains("狀態來源"))

        val enText = HaButtonDetails.format(btn, states, now, zh = false)
        assertTrue(enText.contains("Living Lamp"))
        assertTrue(enText.contains("light.living_room"))
        assertTrue(enText.contains("on"))
        assertTrue(enText.contains("5 min ago"))
        assertFalse(enText.contains("State entity"))

        val missingZh = HaButtonDetails.format(btn, emptyMap(), now, zh = true)
        assertTrue(missingZh.contains("未知"))
        assertFalse(missingZh.contains("最後變更"))

        val missingEn = HaButtonDetails.format(btn, emptyMap(), now, zh = false)
        assertTrue(missingEn.contains("unknown"))
        assertFalse(missingEn.contains("Last changed"))
    }

    @Test fun buttonDetailsWithStateEntity() {
        val now = 1_700_000_000_000L
        val btn = HaButton(
            label = "Movie Night",
            entityId = "scene.movie_night",
            stateEntity = "media_player.living_room_tv",
        )
        val states = mapOf(
            "scene.movie_night" to entity("scene.movie_night", "scening", now - 2 * 3_600_000L),
            "media_player.living_room_tv" to entity("media_player.living_room_tv", "playing", now - 10 * 60_000L),
        )

        val zhText = HaButtonDetails.format(btn, states, now, zh = true)
        assertTrue(zhText.contains("scene.movie_night"))
        assertTrue(zhText.contains("media_player.living_room_tv"))
        assertTrue(zhText.contains("playing"))
        assertTrue(zhText.contains("2 小時前"))

        val enText = HaButtonDetails.format(btn, states, now, zh = false)
        assertTrue(enText.contains("media_player.living_room_tv"))
        assertTrue(enText.contains("playing"))
        assertTrue(enText.contains("2 h ago"))
    }

    @Test fun buttonDetailsRelativeTimeBucketsAndOmission() {
        val now = 1_700_000_000_000L
        val btn = HaButton(label = "Desk Lamp", entityId = "light.desk_lamp")

        val justNowStates = mapOf("light.desk_lamp" to entity("light.desk_lamp", "on", now - 30_000L))
        assertTrue(HaButtonDetails.format(btn, justNowStates, now, zh = true).contains("剛剛"))
        assertTrue(HaButtonDetails.format(btn, justNowStates, now, zh = false).contains("just now"))

        val minStates = mapOf("light.desk_lamp" to entity("light.desk_lamp", "on", now - 59 * 60_000L))
        assertTrue(HaButtonDetails.format(btn, minStates, now, zh = true).contains("59 分鐘前"))
        assertTrue(HaButtonDetails.format(btn, minStates, now, zh = false).contains("59 min ago"))

        val hourStates = mapOf("light.desk_lamp" to entity("light.desk_lamp", "on", now - 60 * 60_000L))
        assertTrue(HaButtonDetails.format(btn, hourStates, now, zh = true).contains("1 小時前"))
        assertTrue(HaButtonDetails.format(btn, hourStates, now, zh = false).contains("1 h ago"))

        val noTimeStates = mapOf("light.desk_lamp" to entity("light.desk_lamp", "off", null))
        assertFalse(HaButtonDetails.format(btn, noTimeStates, now, zh = true).contains("最後變更"))
        assertFalse(HaButtonDetails.format(btn, noTimeStates, now, zh = false).contains("Last changed"))
    }

    // ---- Goal C: media_player, lock, confirm ----

    @Test fun supportedDomainsAndPickerIncludeMediaPlayerAndLock() {
        assertTrue("media_player" in HaApi.SUPPORTED_DOMAINS)
        assertTrue("lock" in HaApi.SUPPORTED_DOMAINS)
        assertTrue("media_player" in HaButtonPicker.DOMAINS)
        assertTrue("lock" in HaButtonPicker.DOMAINS)
        assertTrue(HaApi.isActiveState("playing"))
        assertTrue(HaApi.isActiveState("unlocked"))
        assertFalse(HaApi.isActiveState("locked"))
        assertFalse(HaApi.isActiveState("paused"))
    }

    @Test fun serviceForMediaPlayerActions() {
        assertEquals(HaServiceCall("media_player", "media_play_pause"), HaApi.serviceFor("media_player.tv", "auto"))
        assertEquals(HaServiceCall("media_player", "media_play_pause"), HaApi.serviceFor("media_player.tv", "toggle"))
        assertEquals(HaServiceCall("media_player", "turn_on"), HaApi.serviceFor("media_player.tv", "turn_on"))
        assertEquals(HaServiceCall("media_player", "turn_off"), HaApi.serviceFor("media_player.tv", "turn_off"))
        assertNull(HaApi.serviceFor("media_player.tv", "open"))
    }

    @Test fun serviceForLockActionsWithAndWithoutCurrentState() {
        // 2-arg overload defaults lock auto/toggle to lock.lock when state is unknown
        assertEquals(HaServiceCall("lock", "lock"), HaApi.serviceFor("lock.front_door", "auto"))
        assertEquals(HaServiceCall("lock", "lock"), HaApi.serviceFor("lock.front_door", "toggle"))

        // 3-arg overload uses currentState for auto/toggle
        assertEquals(HaServiceCall("lock", "unlock"), HaApi.serviceFor("lock.front_door", "auto", "locked"))
        assertEquals(HaServiceCall("lock", "unlock"), HaApi.serviceFor("lock.front_door", "toggle", "LOCKED"))
        assertEquals(HaServiceCall("lock", "lock"), HaApi.serviceFor("lock.front_door", "auto", "unlocked"))
        assertEquals(HaServiceCall("lock", "lock"), HaApi.serviceFor("lock.front_door", "toggle", null))

        // Explicit lock / unlock ignore currentState
        assertEquals(HaServiceCall("lock", "lock"), HaApi.serviceFor("lock.front_door", "lock", "locked"))
        assertEquals(HaServiceCall("lock", "unlock"), HaApi.serviceFor("lock.front_door", "unlock", "unlocked"))
        assertNull(HaApi.serviceFor("lock.front_door", "turn_on", "locked"))
    }

    @Test fun needsConfirmDefaultAndOverrides() {
        val lockDefault = HaButton(label = "Front Door", entityId = "lock.front_door")
        val lockSkipConfirm = HaButton(label = "Front Door", entityId = "lock.front_door", confirm = false)
        val lightDefault = HaButton(label = "Lamp", entityId = "light.living_room")
        val lightWithConfirm = HaButton(label = "Lamp", entityId = "light.living_room", confirm = true)

        assertTrue(HaButtonState.needsConfirm(lockDefault))
        assertFalse(HaButtonState.needsConfirm(lockSkipConfirm))
        assertFalse(HaButtonState.needsConfirm(lightDefault))
        assertTrue(HaButtonState.needsConfirm(lightWithConfirm))
    }

    @Test fun buttonConfirmParseSaveAndImportValidation() {
        val raw = """
            {
              "buttons": [
                {
                  "label": "Front door",
                  "entity_id": "lock.front_door",
                  "action": "unlock",
                  "confirm": true
                },
                {
                  "label": "Desk lamp",
                  "entity_id": "light.desk_lamp"
                }
              ]
            }
        """.trimIndent()
        val parsed = HaDashboardConfig.parse(raw)
        assertEquals(2, parsed.buttons.size)
        assertEquals("unlock", parsed.buttons[0].action)
        assertEquals(true, parsed.buttons[0].confirm)
        assertNull(parsed.buttons[1].confirm)

        val dir = Files.createTempDirectory("ha_r4_confirm").toFile()
        try {
            val file = File(dir, "dashboard.json")
            assertTrue(HaDashboardConfig.save(file, parsed))
            val btns = JSONObject(file.readText(Charsets.UTF_8)).getJSONArray("buttons")
            assertTrue(btns.getJSONObject(0).has("confirm"))
            assertTrue(btns.getJSONObject(0).getBoolean("confirm"))
            assertFalse(btns.getJSONObject(1).has("confirm"))

            val reloaded = HaDashboardConfig.load(file)
            assertEquals(true, reloaded.buttons[0].confirm)
            assertNull(reloaded.buttons[1].confirm)
        } finally {
            dir.deleteRecursively()
        }

        val okImport = HaConfigTransfer.validateAndSanitize(raw)
        assertTrue(okImport.ok)
        assertNotNull(okImport.config.buttons[0].confirm)
        assertEquals(true, okImport.config.buttons[0].confirm)

        val badConfirmStr = HaConfigTransfer.validateAndSanitize(
            """{"buttons":[{"label":"Front door","entity_id":"lock.front_door","confirm":"true"}]}""",
        )
        assertFalse(badConfirmStr.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badConfirmStr.error)
        assertTrue(badConfirmStr.detail.contains("confirm"))

        val badConfirmInt = HaConfigTransfer.validateAndSanitize(
            """{"buttons":[{"label":"Front door","entity_id":"lock.front_door","confirm":1}]}""",
        )
        assertFalse(badConfirmInt.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badConfirmInt.error)
        assertTrue(badConfirmInt.detail.contains("confirm"))
    }
}
