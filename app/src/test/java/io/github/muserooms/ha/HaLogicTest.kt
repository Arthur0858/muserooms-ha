package io.github.muserooms.ha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HaLogicTest {
    @Test fun urlNormalization() {
        assertEquals("http://127.0.0.1:8123", HaConfig.normalizeUrl(" http://127.0.0.1:8123/ "))
        assertEquals("http://127.0.0.1:8123", HaConfig.normalizeUrl("127.0.0.1:8123"))
        assertEquals("https://ha.example", HaConfig.normalizeUrl("https://ha.example//"))
        assertNull(HaConfig.normalizeUrl(""))
        assertNull(HaConfig.normalizeUrl("ftp://x"))
        assertNull(HaConfig.normalizeUrl("http://"))
    }

    @Test fun scriptRequestShape() {
        assertEquals("http://127.0.0.1:8123/api/services/script/turn_on", HaApi.scriptTurnOnUrl("http://127.0.0.1:8123/"))
        assertEquals("http://127.0.0.1:8123/api/states", HaApi.statesUrl("http://127.0.0.1:8123"))
        assertEquals("http://ha.local:8123/api/", HaApi.apiUrl("http://ha.local:8123/"))
        assertEquals("{\"entity_id\":\"script.example\"}", HaApi.scriptBody("script.example"))
        assertEquals(HaApi.MSG_AUTH, HaApi.describe(401))
    }

    private val states = """[
      {"entity_id":"sensor.washer_status","state":"washing","attributes":{"friendly_name":"Washer"}},
      {"entity_id":"sensor.dryer_status","state":"unavailable","attributes":{}},
      {"entity_id":"sensor.dishwasher_status","state":"finished","attributes":{}},
      {"entity_id":"sensor.living_temperature","state":"25.04","attributes":{"friendly_name":"Living room Temperature","unit_of_measurement":"°C","device_class":"temperature"}},
      {"entity_id":"sensor.living_humidity","state":"61","attributes":{"friendly_name":"Living room Humidity","unit_of_measurement":"%","device_class":"humidity"}},
      {"entity_id":"sensor.bedroom_temp","state":"23","attributes":{"friendly_name":"Bedroom","unit_of_measurement":"°C"}},
      {"entity_id":"light.tv","state":"on","attributes":{}}
    ]"""

    private val generic = HaDashboardConfig.parse("""{
      "appliances": [
        {"entity_id": "sensor.washer_status", "label": "Washer"},
        {"entity_id": "sensor.dryer_status", "label": "Dryer"},
        {"entity_id": "sensor.dishwasher_status", "label": "Dishwasher"}
      ],
      "group_climate_by_room": false
    }""")

    @Test fun statusLineShowsAppliancesAndClimate() {
        val list = HaApi.parseStates(states)
        assertEquals(7, list.size)
        assertEquals(
            "Washer washing ｜ Dishwasher finished ｜ Bedroom 23°C ｜ Living room 25°C ｜ Living room 61%",
            HaStatus.line(list, generic),
        )
    }

    @Test fun statusHidesClimateWhenNoneAndHandlesGarbage() {
        val only = HaApi.parseStates("""[{"entity_id":"sensor.dishwasher_status","state":"unknown","attributes":{}}]""")
        assertEquals("", HaStatus.line(only, generic))
        assertTrue(HaApi.parseStates("not json").isEmpty())
        assertFalse(HaStatus.isHumidity(HaEntity("sensor.battery", "50", "b", "%", "battery")))
    }
}

class HaDashboardConfigTest {
    private val full = """{
      "buttons": [
        {"label": "Lamp", "entity_id": "light.living_room", "action": "toggle", "spoken": "Lamp on", "spoken_off": "Lamp off"},
        {"label": "Movie", "entity_id": "scene.movie_night"},
        {"entity_id": "switch.coffee_maker", "action": "bogus"},
        {"label": "broken"}
      ],
      "appliances": [
        {"entity_id": "sensor.washer_status", "label": "Washer", "hide_when_idle": true}
      ],
      "state_labels": {"POWER_OFF": "Standby", "running": "Running"},
      "idle_states": ["Power_Off", "off"],
      "all_idle_label": "All idle",
      "exclude_sensors": ["Battery", "cpu"],
      "group_climate_by_room": false,
      "max_climate_rooms": 3
    }"""

    @Test fun parsesAllFields() {
        val c = HaDashboardConfig.parse(full)
        assertEquals(3, c.buttons.size)
        assertEquals(HaButton("Lamp", "light.living_room", "toggle", "Lamp on", "Lamp off"), c.buttons[0])
        assertEquals("auto", c.buttons[1].action)
        assertEquals("coffee_maker", c.buttons[2].label)
        assertEquals("auto", c.buttons[2].action)
        assertEquals(listOf(HaAppliance("sensor.washer_status", "Washer", true)), c.appliances)
        assertEquals("Standby", c.stateLabels["power_off"])
        assertEquals(setOf("power_off", "off"), c.idleStates)
        assertEquals("All idle", c.allIdleLabel)
        assertEquals(listOf("battery", "cpu"), c.excludeSensors)
        assertFalse(c.groupClimateByRoom)
        assertEquals(3, c.maxClimateRooms)
    }

    @Test fun defaultsWhenFieldsMissing() {
        val c = HaDashboardConfig.parse("{}")
        assertTrue(c.buttons.isEmpty())
        assertTrue(c.appliances.isEmpty())
        assertEquals(HaDashboardConfig.DEFAULT_IDLE_STATES, c.idleStates)
        assertEquals(HaDashboardConfig.DEFAULT_EXCLUDE_SENSORS, c.excludeSensors)
        assertTrue(c.groupClimateByRoom)
        assertEquals(6, c.maxClimateRooms)
        assertEquals("", c.allIdleLabel)
    }

    @Test fun invalidOrMissingFallsBackToEmptyGenericConfig() {
        assertEquals(HaDashboardConfig.EMPTY, HaDashboardConfig.parse("{not json"))
        assertEquals(HaDashboardConfig.EMPTY, HaDashboardConfig.parse(""))
        assertEquals(HaDashboardConfig.EMPTY, HaDashboardConfig.parse("[1,2]"))
        val missing = File.createTempFile("ha-missing", ".json").also { it.delete() }
        assertEquals(HaDashboardConfig.EMPTY, HaDashboardConfig.load(missing))
        val f = File.createTempFile("ha-dash", ".json")
        try {
            f.writeText(full)
            assertEquals(3, HaDashboardConfig.load(f).buttons.size)
            f.writeText("{oops")
            assertEquals(HaDashboardConfig.EMPTY, HaDashboardConfig.load(f))
        } finally {
            f.delete()
        }
        // The fallback never carries personal buttons or appliances.
        assertTrue(HaDashboardConfig.EMPTY.buttons.isEmpty() && HaDashboardConfig.EMPTY.appliances.isEmpty())
    }
}

class HaServiceRoutingTest {
    private fun path(id: String, action: String = "auto") = HaApi.serviceFor(id, action)?.path

    @Test fun routesEachDomain() {
        assertEquals("/api/services/script/turn_on", path("script.movie_time"))
        assertEquals("/api/services/scene/turn_on", path("scene.movie_night"))
        for (d in listOf("switch", "light", "input_boolean", "fan")) {
            assertEquals("/api/services/$d/toggle", path("$d.x"))
            assertEquals("/api/services/$d/turn_on", path("$d.x", "turn_on"))
            assertEquals("/api/services/$d/turn_off", path("$d.x", "turn_off"))
            assertEquals("/api/services/$d/toggle", path("$d.x", "toggle"))
        }
        assertEquals("/api/services/cover/toggle", path("cover.curtain"))
        assertEquals("/api/services/cover/open_cover", path("cover.curtain", "open"))
        assertEquals("/api/services/cover/close_cover", path("cover.curtain", "close"))
    }

    @Test fun rejectsUnsupported() {
        assertNull(path("sensor.temperature"))
        assertNull(path("camera.front"))
        assertNull(path("nodomain"))
        assertNull(path("light.x", "open"))
        assertNull(path("script.x", "toggle"))
        val r = HaApi.callButton("http://127.0.0.1:8123", "token", "sensor.x", "auto")
        assertFalse(r.ok)
        assertEquals(HaApi.MSG_UNSUPPORTED, r.message)
    }

    @Test fun activeStatesAndToggleable() {
        assertTrue(HaApi.isActiveState("on"))
        assertTrue(HaApi.isActiveState("Open"))
        assertTrue(HaApi.isActiveState("opening"))
        assertFalse(HaApi.isActiveState("off"))
        assertFalse(HaApi.isActiveState("closed"))
        assertFalse(HaApi.isActiveState(null))
        assertTrue(HaApi.isToggleable("light.x"))
        assertTrue(HaApi.isToggleable("cover.x"))
        assertFalse(HaApi.isToggleable("script.x"))
        assertFalse(HaApi.isToggleable("scene.x"))
    }
}

class HaStatusConfigTest {
    private val zh = HaDashboardConfig.parse("""{
      "appliances": [
        {"entity_id": "sensor.washer", "label": "Washer", "hide_when_idle": true},
        {"entity_id": "sensor.mini", "label": "Mini", "hide_when_idle": true},
        {"entity_id": "sensor.dish", "label": "Dish", "hide_when_idle": true}
      ],
      "state_labels": {"power_off": "Standby", "off": "Standby", "idle": "Standby", "standby": "Standby", "running": "Running", "finished": "Done", "washing": "Washing"},
      "all_idle_label": "Appliances idle",
      "exclude_sensors": ["battery", "thermal", "cpu", "soc", "電池", "主機電池"],
      "group_climate_by_room": true,
      "max_climate_rooms": 6
    }""")

    private fun states(washer: String, mini: String, dish: String, extra: String = "") = HaApi.parseStates("""[
      {"entity_id":"sensor.washer","state":"$washer","attributes":{}},
      {"entity_id":"sensor.mini","state":"$mini","attributes":{}},
      {"entity_id":"sensor.dish","state":"$dish","attributes":{}}$extra
    ]""")

    @Test fun mapsStateLabels() {
        assertEquals("Running", HaStatus.stateLabel("running", zh))
        assertEquals("Running", HaStatus.stateLabel(" Running ", zh))
        assertEquals("Done", HaStatus.stateLabel("FINISHED", zh))
        assertEquals("drying", HaStatus.stateLabel("drying", zh))
        assertEquals("Washer Washing ｜ Dish Done", HaStatus.line(states("washing", "power_off", "finished"), zh))
    }

    @Test fun hidesIdleAndShowsAllIdleLabel() {
        assertEquals("Appliances idle", HaStatus.line(states("power_off", "off", "standby"), zh))
        assertEquals("Washer Running", HaStatus.line(states("running", "power_off", "idle"), zh))
        // Unavailable appliances are not shown and do not block the all-idle label.
        assertEquals("Appliances idle", HaStatus.line(states("power_off", "unavailable", "off"), zh))
    }

    @Test fun allIdleOmittedWhenLabelBlank() {
        val blank = zh.copy(allIdleLabel = "")
        assertEquals("", HaStatus.line(states("power_off", "off", "idle"), blank))
    }

    @Test fun idleShownWhenNotHidden() {
        val shown = zh.copy(appliances = zh.appliances.map { it.copy(hideWhenIdle = false) })
        assertEquals("Washer Standby ｜ Mini Standby ｜ Dish Standby", HaStatus.line(states("power_off", "off", "idle"), shown))
    }

    private val climate = """,
      {"entity_id":"sensor.phone_battery_temperature","state":"30.1","attributes":{"friendly_name":"主機電池","unit_of_measurement":"°C","device_class":"temperature"}},
      {"entity_id":"sensor.cpu_temp","state":"55","attributes":{"friendly_name":"CPU","unit_of_measurement":"°C","device_class":"temperature"}},
      {"entity_id":"sensor.living_temperature","state":"24.46","attributes":{"friendly_name":"客廳 溫度","unit_of_measurement":"°C","device_class":"temperature"}},
      {"entity_id":"sensor.living_humidity","state":"58","attributes":{"friendly_name":"客廳 濕度","unit_of_measurement":"%","device_class":"humidity"}},
      {"entity_id":"sensor.bedroom_temperature","state":"23","attributes":{"friendly_name":"臥室 Temperature","unit_of_measurement":"°C","device_class":"temperature"}},
      {"entity_id":"sensor.bedroom_humidity","state":"60.2","attributes":{"friendly_name":"臥室 Humidity","unit_of_measurement":"%","device_class":"humidity"}},
      {"entity_id":"sensor.study_humidity","state":"50","attributes":{"friendly_name":"書房 濕度","unit_of_measurement":"%","device_class":"humidity"}}"""

    @Test fun excludesBatterySensors() {
        val list = states("running", "off", "off", climate)
        val battery = list.first { it.entityId == "sensor.phone_battery_temperature" }
        assertTrue(HaStatus.isExcluded(battery, zh.excludeSensors))
        val line = HaStatus.line(list, zh)
        assertFalse(line.contains("電池"))
        assertFalse(line.contains("CPU"))
    }

    @Test fun groupsTemperatureAndHumidityByRoom() {
        val line = HaStatus.line(states("running", "off", "off", climate), zh)
        assertEquals("Washer Running ｜ 客廳 24.5°C 58% ｜ 書房 50% ｜ 臥室 23°C 60.2%", line)
    }

    @Test fun ungroupedKeepsSeparateChips() {
        val line = HaStatus.line(states("off", "off", "off", climate), zh.copy(groupClimateByRoom = false))
        assertEquals("Appliances idle ｜ 客廳 24.5°C ｜ 客廳 58% ｜ 書房 50% ｜ 臥室 23°C ｜ 臥室 60.2%", line)
    }

    @Test fun limitsRooms() {
        val line = HaStatus.line(states("off", "off", "off", climate), zh.copy(maxClimateRooms = 2))
        assertEquals("Appliances idle ｜ 客廳 24.5°C 58% ｜ 書房 50%", line)
    }

    @Test fun emptyConfigShowsOnlyClimate() {
        val line = HaStatus.line(states("running", "off", "off", climate), HaDashboardConfig.EMPTY)
        assertFalse(line.contains("Washer"))
        assertTrue(line.startsWith("客廳 24.5°C 58%"))
    }
}
