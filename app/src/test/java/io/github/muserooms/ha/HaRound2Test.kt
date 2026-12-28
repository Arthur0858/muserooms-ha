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
import java.time.ZoneId

class HaConfigTransferTest {
    @Test fun exportStripsSecretsAndNeverContainsTokens() {
        val cfg = HaDashboardConfig(
            buttons = listOf(HaButton("Living Light", "light.living_room", "toggle", "On", "Off")),
            appliances = listOf(HaAppliance("sensor.washer_status", "Washer", hideWhenIdle = true)),
            clockScale = 1.25f,
            batteryGuard = HaBatteryGuardConfig(
                enabled = false,
                batteryEntity = "sensor.tablet_battery",
                plugEntity = "switch.charger_plug",
                low = 35,
                high = 80,
            ),
        )
        val rawWithSecret = """
            {
              "ha_token": "eyJhbGciOiJIUzI1NiJ9.secret",
              "authorization": "Bearer abc",
              "nested": { "api_key": "k123", "safe": 42 },
              "buttons": []
            }
        """.trimIndent()
        val exported = HaConfigTransfer.exportJson(cfg, rawWithSecret)
        assertFalse(exported.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(exported.contains("ha_token"))
        assertFalse(exported.contains("authorization"))
        assertFalse(exported.contains("api_key"))
        val parsed = JSONObject(exported)
        assertEquals(42, parsed.getJSONObject("nested").getInt("safe"))
        assertEquals(1, parsed.getJSONArray("buttons").length())
        assertEquals("switch.charger_plug", parsed.getJSONObject("battery_guard").getString("plug_entity"))
    }

    @Test fun exportFromMissingFileReturnsValidDefaults() {
        val dir = Files.createTempDirectory("ha_export_missing").toFile()
        try {
            val missing = File(dir, "dashboard.json")
            val exported = HaConfigTransfer.exportFromFile(missing)
            val res = HaConfigTransfer.validateAndSanitize(exported)
            assertTrue(res.ok)
            assertEquals(0, res.config.buttons.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun importRejectsEmptyAndOversized() {
        assertEquals(HaImportError.EMPTY, HaConfigTransfer.validateAndSanitize("").error)
        assertEquals(HaImportError.EMPTY, HaConfigTransfer.validateAndSanitize("   \n ").error)
        val huge = JSONObject().put("all_idle_label", "a".repeat(HaConfigTransfer.MAX_IMPORT_BYTES + 10)).toString()
        val res = HaConfigTransfer.validateAndSanitize(huge)
        assertFalse(res.ok)
        assertEquals(HaImportError.TOO_LARGE, res.error)
    }

    @Test fun importRejectsMalformedJsonAndJsonArray() {
        val bad = HaConfigTransfer.validateAndSanitize("{not valid json")
        assertFalse(bad.ok)
        assertEquals(HaImportError.INVALID_JSON, bad.error)

        val arr = HaConfigTransfer.validateAndSanitize("""[{"label":"A","entity_id":"light.a"}]""")
        assertFalse(arr.ok)
        assertEquals(HaImportError.NOT_OBJECT, arr.error)
    }

    @Test fun importRejectsUnknownUnrelatedJson() {
        val unrelated = HaConfigTransfer.validateAndSanitize("""{"foo":"bar","count":3}""")
        assertFalse(unrelated.ok)
        assertEquals(HaImportError.UNKNOWN_CONFIG, unrelated.error)
    }

    @Test fun importRejectsInvalidButtonSchema() {
        val missingLabel = HaConfigTransfer.validateAndSanitize("""{"buttons":[{"label":"","entity_id":"light.a"}]}""")
        assertEquals(HaImportError.INVALID_SCHEMA, missingLabel.error)
        assertTrue(missingLabel.detail.contains("label"))

        val badEntity = HaConfigTransfer.validateAndSanitize("""{"buttons":[{"label":"Lamp","entity_id":"no_dot"}]}""")
        assertEquals(HaImportError.INVALID_SCHEMA, badEntity.error)
        assertTrue(badEntity.detail.contains("entity_id"))

        val notArray = HaConfigTransfer.validateAndSanitize("""{"buttons":"oops"}""")
        assertEquals(HaImportError.INVALID_SCHEMA, notArray.error)
    }

    @Test fun importRejectsInvalidClockScaleAndBatteryGuard() {
        val badScale = HaConfigTransfer.validateAndSanitize("""{"clock_scale":"big"}""")
        assertEquals(HaImportError.INVALID_SCHEMA, badScale.error)

        val badGuard = HaConfigTransfer.validateAndSanitize("""{"battery_guard":{"enabled":true,"low":85,"high":80}}""")
        assertEquals(HaImportError.INVALID_SCHEMA, badGuard.error)

        val badRooms = HaConfigTransfer.validateAndSanitize("""{"max_climate_rooms":-1}""")
        assertEquals(HaImportError.INVALID_SCHEMA, badRooms.error)
    }

    @Test fun importAcceptsValidConfigWithBomAndStripsSecrets() {
        val raw = "\uFEFF" + """
            {
              "token": "should-be-removed",
              "buttons": [
                {"label": "Desk Lamp", "entity_id": "light.desk", "action": "toggle"}
              ],
              "appliances": [
                {"entity_id": "sensor.dryer_state", "label": "Dryer", "hide_when_idle": true}
              ],
              "clock_scale": 1.2,
              "battery_guard": {"enabled": false, "battery_entity": "sensor.bat", "plug_entity": "switch.plug", "low": 30, "high": 85}
            }
        """.trimIndent()
        val res = HaConfigTransfer.validateAndSanitize(raw)
        assertTrue(res.ok)
        assertEquals(HaImportError.NONE, res.error)
        assertEquals(1, res.config.buttons.size)
        assertEquals("Desk Lamp", res.config.buttons[0].label)
        assertEquals(1, res.config.appliances.size)
        assertEquals(listOf("token"), res.strippedSecretKeys)
        assertFalse(res.sanitizedJson.contains("should-be-removed"))
    }

    @Test fun writeImportedRoundTripsAtomically() {
        val dir = Files.createTempDirectory("ha_import_write").toFile()
        try {
            val target = File(dir, "ha/dashboard.json")
            val valid = HaConfigTransfer.validateAndSanitize("""{"buttons":[{"label":"Fan","entity_id":"fan.bedroom"}],"clock_scale":1.15}""")
            assertTrue(valid.ok)
            assertTrue(HaConfigTransfer.writeImported(target, valid.sanitizedJson))
            assertTrue(target.isFile)
            assertFalse(File(target.parentFile, target.name + ".tmp").exists())
            val loaded = HaDashboardConfig.load(target)
            assertEquals(1, loaded.buttons.size)
            assertEquals("fan.bedroom", loaded.buttons[0].entityId)
            assertEquals(1.15f, loaded.clockScale, 0.001f)
        } finally {
            dir.deleteRecursively()
        }
    }
}

class HaReconnectDisplayTest {
    @Test fun remainingSecondsRoundsUpAndClampsAtZero() {
        assertEquals(5, HaReconnectDisplay.remainingSeconds(15_000L, 10_000L))
        assertEquals(5, HaReconnectDisplay.remainingSeconds(14_001L, 10_000L))
        assertEquals(1, HaReconnectDisplay.remainingSeconds(10_001L, 10_000L))
        assertEquals(0, HaReconnectDisplay.remainingSeconds(10_000L, 10_000L))
        assertEquals(0, HaReconnectDisplay.remainingSeconds(9_000L, 10_000L))
        assertEquals(0, HaReconnectDisplay.remainingSeconds(0L, 10_000L))
    }

    @Test fun formatTimeHmUsesZoneAndHandlesUnset() {
        assertEquals("", HaReconnectDisplay.formatTimeHm(0L, ZoneId.of("Asia/Taipei")))
        // 2026-12-29T00:05:00Z == 2026-12-29 08:05 Asia/Taipei
        val epoch = java.time.Instant.parse("2026-12-29T00:05:00Z").toEpochMilli()
        assertEquals("08:05", HaReconnectDisplay.formatTimeHm(epoch, ZoneId.of("Asia/Taipei")))
    }

    @Test fun formatDisconnectStatusCombinesAllParts() {
        val zh = HaReconnectDisplay.formatDisconnectStatus(
            errorText = "HA 連線逾時",
            retryInSec = 15,
            lastSuccessHm = "05:12",
            retryLabel = { s -> "重新連線中，${s} 秒後重試" },
            lastSuccessLabel = { hm -> "上次更新 $hm" },
        )
        assertEquals("HA 連線逾時 · 重新連線中，15 秒後重試 · 上次更新 05:12", zh)

        val en = HaReconnectDisplay.formatDisconnectStatus(
            errorText = "HA timed out",
            retryInSec = 5,
            lastSuccessHm = "",
            retryLabel = { s -> "Reconnecting in ${s}s" },
            lastSuccessLabel = { hm -> "Last ok $hm" },
        )
        assertEquals("HA timed out · Reconnecting in 5s", en)
    }

    @Test fun formatDisconnectStatusOmitsCountdownForNonTransientError() {
        val line = HaReconnectDisplay.formatDisconnectStatus(
            errorText = "HA 權杖無效",
            retryInSec = null,
            lastSuccessHm = "04:50",
            retryLabel = { s -> "重新連線中，${s} 秒後重試" },
            lastSuccessLabel = { hm -> "上次更新 $hm" },
        )
        assertEquals("HA 權杖無效 · 上次更新 04:50", line)
    }
}

class HaBatteryGuardStatusTest {
    private val activeCfg = HaBatteryGuardConfig(
        enabled = true,
        batteryEntity = "sensor.tablet_battery_level",
        plugEntity = "switch.charger_plug",
        low = 35,
        high = 80,
    )

    private fun entity(id: String, state: String) = HaEntity(entityId = id, state = state, name = id, deviceClass = "", unit = "")

    @Test fun inactiveGuardReturnsNullStatus() {
        val disabled = activeCfg.copy(enabled = false)
        val states = mapOf(
            "sensor.tablet_battery_level" to entity("sensor.tablet_battery_level", "50"),
            "switch.charger_plug" to entity("switch.charger_plug", "on"),
        )
        assertNull(HaBatteryGuard.status(disabled, states))
        assertNull(HaBatteryGuard.formatStatus(null, "電量", "插座開", "插座關", "插座未知"))
    }

    @Test fun activeGuardFormatsBatteryAndPlugOnOff() {
        val statesOn = mapOf(
            "sensor.tablet_battery_level" to entity("sensor.tablet_battery_level", "62.4"),
            "switch.charger_plug" to entity("switch.charger_plug", "on"),
        )
        val snapOn = HaBatteryGuard.status(activeCfg, statesOn)
        assertNotNull(snapOn)
        assertEquals(62, snapOn?.batteryPercent)
        assertEquals(true, snapOn?.plugOn)
        assertEquals(
            "電量 62% · 插座開",
            HaBatteryGuard.formatStatus(snapOn, "電量", "插座開", "插座關", "插座未知"),
        )

        val statesOff = mapOf(
            "sensor.tablet_battery_level" to entity("sensor.tablet_battery_level", "81.6"),
            "switch.charger_plug" to entity("switch.charger_plug", "off"),
        )
        val snapOff = HaBatteryGuard.status(activeCfg, statesOff)
        assertEquals(
            "Bat 82% · Plug OFF",
            HaBatteryGuard.formatStatus(snapOff, "Bat", "Plug ON", "Plug OFF", "Plug --"),
        )
    }

    @Test fun activeGuardHandlesUnavailableEntitiesGracefully() {
        val statesMissing = mapOf(
            "sensor.tablet_battery_level" to entity("sensor.tablet_battery_level", "unavailable"),
            "switch.charger_plug" to entity("switch.charger_plug", "unknown"),
        )
        val snap = HaBatteryGuard.status(activeCfg, statesMissing)
        assertNotNull(snap)
        assertNull(snap?.batteryPercent)
        assertNull(snap?.plugOn)
        assertEquals(
            "電量 -- · 插座未知",
            HaBatteryGuard.formatStatus(snap, "電量", "插座開", "插座關", "插座未知"),
        )
    }
}
