package io.github.muserooms.ha

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class HaRound3Test {
    private fun sensor(
        id: String,
        state: String,
        name: String,
        unit: String = "°C",
        deviceClass: String = "temperature",
    ) = HaEntity(entityId = id, state = state, name = name, unit = unit, deviceClass = deviceClass)

    private fun entity(id: String, state: String) =
        HaEntity(entityId = id, state = state, name = id.substringAfter('.'), unit = "", deviceClass = "")

    @Test fun stateEntityParseAndSaveRoundTrip() {
        val raw = """
            {
              "buttons": [
                {
                  "label": "Watch TV",
                  "entity_id": "script.watch_tv",
                  "state_entity": "  media_player.living_room_tv  ",
                  "spoken": "Turning on TV"
                },
                {
                  "label": "Desk Lamp",
                  "entity_id": "light.desk_lamp",
                  "action": "toggle"
                }
              ]
            }
        """.trimIndent()
        val parsed = HaDashboardConfig.parse(raw)
        assertEquals(2, parsed.buttons.size)
        assertEquals("media_player.living_room_tv", parsed.buttons[0].stateEntity)
        assertEquals("", parsed.buttons[1].stateEntity)

        val dir = Files.createTempDirectory("ha_r3_state_entity").toFile()
        try {
            val file = File(dir, "dashboard.json")
            assertTrue(HaDashboardConfig.save(file, parsed))
            val savedJson = JSONObject(file.readText(Charsets.UTF_8))
            val btns = savedJson.getJSONArray("buttons")
            assertEquals("media_player.living_room_tv", btns.getJSONObject(0).getString("state_entity"))
            assertFalse(btns.getJSONObject(1).has("state_entity"))

            val reloaded = HaDashboardConfig.load(file)
            assertEquals("media_player.living_room_tv", reloaded.buttons[0].stateEntity)
            assertEquals("", reloaded.buttons[1].stateEntity)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun buttonActiveWithoutStateEntityUsesEntityId() {
        val light = HaButton("Lamp", "light.living_room")
        val cover = HaButton("Curtain", "cover.living_room")
        val script = HaButton("Movie", "script.movie_night")

        val statesOn = mapOf(
            "light.living_room" to entity("light.living_room", "on"),
            "cover.living_room" to entity("cover.living_room", "open"),
            "script.movie_night" to entity("script.movie_night", "on"),
        )
        assertTrue(HaButtonState.isActive(light, statesOn))
        assertTrue(HaButtonState.isActive(cover, statesOn))
        assertFalse(HaButtonState.isActive(script, statesOn))

        val statesOff = mapOf(
            "light.living_room" to entity("light.living_room", "off"),
            "cover.living_room" to entity("cover.living_room", "closed"),
        )
        assertFalse(HaButtonState.isActive(light, statesOff))
        assertFalse(HaButtonState.isActive(cover, statesOff))
        assertFalse(HaButtonState.isActive(light, mapOf("light.living_room" to entity("light.living_room", "unavailable"))))
    }

    @Test fun buttonActiveWithStateEntityReflectsTargetStates() {
        val tvBtn = HaButton("Movie night", "scene.movie_night", stateEntity = "media_player.living_room_tv")
        assertEquals("media_player.living_room_tv", HaButtonState.trackedEntityId(tvBtn))

        for (active in listOf("on", "ON", "playing", "open", "opening", "home")) {
            val states = mapOf("media_player.living_room_tv" to entity("media_player.living_room_tv", active))
            assertTrue("Expected active for state=$active", HaButtonState.isActive(tvBtn, states))
        }
        for (inactive in listOf("off", "idle", "paused", "standby", "unavailable", "unknown", "")) {
            val states = mapOf("media_player.living_room_tv" to entity("media_player.living_room_tv", inactive))
            assertFalse("Expected inactive for state=$inactive", HaButtonState.isActive(tvBtn, states))
        }
        assertFalse(HaButtonState.isActive(tvBtn, emptyMap()))
    }

    @Test fun buttonActiveWithStateEntityOverridesOwnEntity() {
        val btn = HaButton("Heater", "switch.heater_button", stateEntity = "binary_sensor.heater_power")
        val states = mapOf(
            "switch.heater_button" to entity("switch.heater_button", "off"),
            "binary_sensor.heater_power" to entity("binary_sensor.heater_power", "on"),
        )
        assertTrue(HaButtonState.isActive(btn, states))

        val statesReversed = mapOf(
            "switch.heater_button" to entity("switch.heater_button", "on"),
            "binary_sensor.heater_power" to entity("binary_sensor.heater_power", "off"),
        )
        assertFalse(HaButtonState.isActive(btn, statesReversed))
    }

    @Test fun roomOrderPlacesListedRoomsFirstCaseInsensitiveAndTrimmed() {
        val states = listOf(
            sensor("sensor.study_temperature", "23", "Study Temperature"),
            sensor("sensor.living_room_temperature", "25", "Living Room Temperature"),
            sensor("sensor.kitchen_temperature", "27", "Kitchen Temperature"),
            sensor("sensor.bedroom_temperature", "22", "Bedroom Temperature"),
        )
        val cfg = HaDashboardConfig(roomOrder = listOf("  bedroom ", "LIVING ROOM"))
        val parts = HaStatus.parts(states, cfg)
        assertEquals(
            listOf("Bedroom 22°C", "Living Room 25°C", "Kitchen 27°C", "Study 23°C"),
            parts,
        )
    }

    @Test fun roomAliasesByRawNameCaseInsensitive() {
        val states = listOf(
            sensor("sensor.living_room_temperature", "24.5", "Living Room Temperature"),
            sensor("sensor.living_room_humidity", "58", "Living Room Humidity", unit = "%", deviceClass = "humidity"),
            sensor("sensor.bedroom_temperature", "22", "Bedroom Temperature"),
        )
        val cfg = HaDashboardConfig(
            roomAliases = mapOf(
                "living room" to "客廳",
                "BEDROOM" to "主臥",
            ),
        )
        val parts = HaStatus.parts(states, cfg)
        assertEquals(listOf("主臥 22°C", "客廳 24.5°C 58%"), parts)
    }

    @Test fun roomAliasesByEntityIdTakesPrecedence() {
        val states = listOf(
            sensor("sensor.room_a_temperature", "24", "Sensor A Temperature"),
            sensor("sensor.room_a_humidity", "50", "Sensor A Humidity", unit = "%", deviceClass = "humidity"),
        )
        val cfg = HaDashboardConfig(
            roomAliases = mapOf(
                "sensor a" to "Fallback Room",
                "sensor.room_a_temperature" to "Nursery",
                "sensor.room_a_humidity" to "Nursery",
            ),
        )
        assertEquals("Nursery", HaStatus.roomName(states[0], cfg))
        assertEquals(listOf("Nursery 24°C 50%"), HaStatus.parts(states, cfg))
    }

    @Test fun roomOrderWorksWithAliasedRooms() {
        val states = listOf(
            sensor("sensor.living_room_temperature", "25", "Living Room Temperature"),
            sensor("sensor.bedroom_temperature", "22", "Bedroom Temperature"),
            sensor("sensor.study_temperature", "23", "Study Temperature"),
        )
        val cfg = HaDashboardConfig(
            roomAliases = mapOf(
                "living room" to "客廳",
                "bedroom" to "主臥",
            ),
            roomOrder = listOf("客廳", "主臥"),
        )
        assertEquals(listOf("客廳 25°C", "主臥 22°C", "Study 23°C"), HaStatus.parts(states, cfg))
    }

    @Test fun climateSensorsWhitelistFiltersOnlyListedSensors() {
        val states = listOf(
            sensor("sensor.living_room_temperature", "24.5", "Living Room Temperature"),
            sensor("sensor.living_room_humidity", "56", "Living Room Humidity", unit = "%", deviceClass = "humidity"),
            sensor("sensor.bedroom_temperature", "22", "Bedroom Temperature"),
            sensor("sensor.cpu_temperature", "48", "CPU Temperature"),
        )
        val cfg = HaDashboardConfig(
            climateSensors = listOf("sensor.living_room_temperature", "sensor.living_room_humidity"),
        )
        assertEquals(listOf("Living Room 24.5°C 56%"), HaStatus.parts(states, cfg))
    }

    @Test fun climateSensorsWhitelistShowsOfflineForUnavailableAndUnknown() {
        val states = listOf(
            sensor("sensor.living_room_temperature", "unavailable", "Living Room Temperature"),
            sensor("sensor.bedroom_temperature", "unknown", "Bedroom Temperature"),
        )
        val cfg = HaDashboardConfig(
            climateSensors = listOf("sensor.living_room_temperature", "sensor.bedroom_temperature"),
            roomOrder = listOf("Living Room", "Bedroom"),
        )
        assertEquals(
            listOf("Living Room offline", "Bedroom offline"),
            HaStatus.parts(states, cfg),
        )
        assertEquals(
            listOf("Living Room 離線", "Bedroom 離線"),
            HaStatus.parts(states, cfg, offlineLabel = "離線"),
        )
    }

    @Test fun climateSensorsWhitelistPartialAndDualOfflineInSameRoom() {
        val states = listOf(
            sensor("sensor.living_room_temperature", "25", "Living Room Temperature"),
            sensor("sensor.living_room_humidity", "unavailable", "Living Room Humidity", unit = "%", deviceClass = "humidity"),
            sensor("sensor.bedroom_temperature", "unavailable", "Bedroom Temperature"),
            sensor("sensor.bedroom_humidity", "unknown", "Bedroom Humidity", unit = "%", deviceClass = "humidity"),
        )
        val cfg = HaDashboardConfig(
            climateSensors = listOf(
                "sensor.living_room_temperature",
                "sensor.living_room_humidity",
                "sensor.bedroom_temperature",
                "sensor.bedroom_humidity",
            ),
            roomOrder = listOf("Living Room", "Bedroom"),
        )
        assertEquals(
            listOf("Living Room 25°C 離線", "Bedroom 離線"),
            HaStatus.parts(states, cfg, offlineLabel = "離線"),
        )
    }

    @Test fun nonWhitelistModeKeepsExistingBehaviorForUnavailableAndExcluded() {
        val states = listOf(
            sensor("sensor.living_room_temperature", "24", "Living Room Temperature"),
            sensor("sensor.bedroom_temperature", "unavailable", "Bedroom Temperature"),
            sensor("sensor.study_temperature", "unknown", "Study Temperature"),
            sensor("sensor.battery_temperature", "35", "Battery Temperature"),
        )
        val cfg = HaDashboardConfig()
        assertEquals(listOf("Living Room 24°C"), HaStatus.parts(states, cfg))
        assertEquals(listOf("Living Room 24°C"), HaStatus.parts(states, cfg, offlineLabel = "離線"))
    }

    @Test fun roomConfigParseAndSaveRoundTrip() {
        val raw = """
            {
              "room_order": ["Living Room", "Bedroom"],
              "room_aliases": {
                "Living Room": "客廳",
                "sensor.bedroom_temperature": "主臥"
              },
              "climate_sensors": [
                "sensor.living_room_temperature",
                "sensor.bedroom_temperature"
              ]
            }
        """.trimIndent()
        val parsed = HaDashboardConfig.parse(raw)
        assertEquals(listOf("Living Room", "Bedroom"), parsed.roomOrder)
        assertEquals(mapOf("living room" to "客廳", "sensor.bedroom_temperature" to "主臥"), parsed.roomAliases)
        assertEquals(listOf("sensor.living_room_temperature", "sensor.bedroom_temperature"), parsed.climateSensors)

        val dir = Files.createTempDirectory("ha_r3_rooms").toFile()
        try {
            val file = File(dir, "dashboard.json")
            assertTrue(HaDashboardConfig.save(file, parsed))
            val reloaded = HaDashboardConfig.load(file)
            assertEquals(parsed.roomOrder, reloaded.roomOrder)
            assertEquals(parsed.roomAliases, reloaded.roomAliases)
            assertEquals(parsed.climateSensors, reloaded.climateSensors)

            val exported = HaConfigTransfer.exportJson(parsed)
            val reimported = HaConfigTransfer.validateAndSanitize(exported)
            assertTrue(reimported.ok)
            assertEquals(parsed.roomOrder, reimported.config.roomOrder)
            assertEquals(parsed.roomAliases, reimported.config.roomAliases)
            assertEquals(parsed.climateSensors, reimported.config.climateSensors)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun importAcceptsValidStateEntityAndClimateRoomKeys() {
        val raw = """
            {
              "buttons": [
                {
                  "label": "Movie",
                  "entity_id": "scene.movie_night",
                  "state_entity": "media_player.living_room_tv"
                }
              ],
              "room_order": ["客廳", "主臥"],
              "room_aliases": {
                "living room": "客廳",
                "sensor.bedroom_temperature": "主臥"
              },
              "climate_sensors": ["sensor.living_room_temperature", "sensor.bedroom_temperature"]
            }
        """.trimIndent()
        val res = HaConfigTransfer.validateAndSanitize(raw)
        assertTrue(res.ok)
        assertEquals(HaImportError.NONE, res.error)
        assertEquals("media_player.living_room_tv", res.config.buttons[0].stateEntity)
        assertEquals(listOf("客廳", "主臥"), res.config.roomOrder)
        assertEquals(2, res.config.roomAliases.size)
        assertEquals(2, res.config.climateSensors.size)

        // Also valid when only the new top-level keys are present (recognized in KNOWN_TOP_KEYS).
        val onlyRooms = HaConfigTransfer.validateAndSanitize("""{"room_order":["Living Room"]}""")
        assertTrue(onlyRooms.ok)
    }

    @Test fun importRejectsInvalidStateEntityTypeAndFormat() {
        val notString = HaConfigTransfer.validateAndSanitize(
            """{"buttons":[{"label":"TV","entity_id":"script.watch_tv","state_entity":123}]}""",
        )
        assertFalse(notString.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, notString.error)
        assertTrue(notString.detail.contains("state_entity"))

        val boolVal = HaConfigTransfer.validateAndSanitize(
            """{"buttons":[{"label":"TV","entity_id":"script.watch_tv","state_entity":true}]}""",
        )
        assertFalse(boolVal.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, boolVal.error)

        val badEntity = HaConfigTransfer.validateAndSanitize(
            """{"buttons":[{"label":"TV","entity_id":"script.watch_tv","state_entity":"missing_dot"}]}""",
        )
        assertFalse(badEntity.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badEntity.error)
        assertTrue(badEntity.detail.contains("state_entity"))
    }

    @Test fun importRejectsInvalidRoomOrderAliasesAndClimateSensors() {
        val badOrderType = HaConfigTransfer.validateAndSanitize("""{"room_order":"Living Room"}""")
        assertEquals(HaImportError.INVALID_SCHEMA, badOrderType.error)
        assertTrue(badOrderType.detail.contains("room_order"))

        val badOrderItem = HaConfigTransfer.validateAndSanitize("""{"room_order":["Living Room", 42]}""")
        assertEquals(HaImportError.INVALID_SCHEMA, badOrderItem.error)
        assertTrue(badOrderItem.detail.contains("room_order"))

        val badAliasesType = HaConfigTransfer.validateAndSanitize("""{"room_aliases":["a","b"]}""")
        assertEquals(HaImportError.INVALID_SCHEMA, badAliasesType.error)
        assertTrue(badAliasesType.detail.contains("room_aliases"))

        val badAliasesVal = HaConfigTransfer.validateAndSanitize("""{"room_aliases":{"living room": 123}}""")
        assertEquals(HaImportError.INVALID_SCHEMA, badAliasesVal.error)
        assertTrue(badAliasesVal.detail.contains("room_aliases"))

        val badSensorsType = HaConfigTransfer.validateAndSanitize("""{"climate_sensors":"sensor.a"}""")
        assertEquals(HaImportError.INVALID_SCHEMA, badSensorsType.error)
        assertTrue(badSensorsType.detail.contains("climate_sensors"))

        val badSensorsItem = HaConfigTransfer.validateAndSanitize("""{"climate_sensors":["sensor.a", false]}""")
        assertEquals(HaImportError.INVALID_SCHEMA, badSensorsItem.error)
        assertTrue(badSensorsItem.detail.contains("climate_sensors"))
    }
}
