package io.github.muserooms.ha

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class HaRound5Test {
    private fun entity(id: String, state: String) = HaEntity(
        entityId = id,
        state = state,
        name = id.substringAfter('.'),
        unit = "",
        deviceClass = "",
    )

    // ---- Goal A: night_mode config, transfer validation, and HaNightMode.resolve ----

    @Test fun nightModeDefaultsWhenMissing() {
        val cfg = HaDashboardConfig.parse("{}")
        assertEquals(HaNightModeConfig(), cfg.nightMode)
        assertFalse(cfg.nightMode.enabled)
        assertEquals(0.35f, cfg.nightMode.dimAlpha, 0.0001f)
        assertFalse(cfg.nightMode.hideHaStrip)
        assertNull(cfg.nightMode.brightness)
    }

    @Test fun nightModeParseSaveAndExportRoundTrip() {
        val raw = """
            {
              "quiet_hours": "23:00-06:00",
              "night_mode": {
                "enabled": true,
                "dim_alpha": 0.25,
                "hide_ha_strip": true,
                "brightness": 0.15
              }
            }
        """.trimIndent()
        val parsed = HaDashboardConfig.parse(raw)
        assertTrue(parsed.nightMode.enabled)
        assertEquals(0.25f, parsed.nightMode.dimAlpha, 0.0001f)
        assertTrue(parsed.nightMode.hideHaStrip)
        assertEquals(0.15f, parsed.nightMode.brightness!!, 0.0001f)

        val dir = Files.createTempDirectory("ha_r5_night").toFile()
        try {
            val file = File(dir, "dashboard.json")
            assertTrue(HaDashboardConfig.save(file, parsed))
            val savedRoot = JSONObject(file.readText(Charsets.UTF_8))
            assertTrue(savedRoot.has("night_mode"))
            val savedNm = savedRoot.getJSONObject("night_mode")
            assertTrue(savedNm.getBoolean("enabled"))
            assertEquals(0.25, savedNm.getDouble("dim_alpha"), 0.0001)
            assertTrue(savedNm.getBoolean("hide_ha_strip"))
            assertEquals(0.15, savedNm.getDouble("brightness"), 0.0001)

            val reloaded = HaDashboardConfig.load(file)
            assertEquals(parsed.nightMode, reloaded.nightMode)

            val exported = JSONObject(HaConfigTransfer.exportJson(parsed))
            assertTrue(exported.has("night_mode"))
            assertEquals(0.15, exported.getJSONObject("night_mode").getDouble("brightness"), 0.0001)

            // Resetting to default removes night_mode on save and omits it on export
            val reset = parsed.copy(nightMode = HaNightModeConfig())
            assertTrue(HaDashboardConfig.save(file, reset))
            assertFalse(JSONObject(file.readText(Charsets.UTF_8)).has("night_mode"))
            assertFalse(JSONObject(HaConfigTransfer.exportJson(reset)).has("night_mode"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun nightModeParseClampsOutOfRangeValues() {
        val low = HaDashboardConfig.parse(
            """{"night_mode":{"enabled":true,"dim_alpha":0.01,"brightness":0.0}}""",
        )
        assertEquals(0.1f, low.nightMode.dimAlpha, 0.0001f)
        assertEquals(0.01f, low.nightMode.brightness!!, 0.0001f)

        val high = HaDashboardConfig.parse(
            """{"night_mode":{"enabled":true,"dim_alpha":2.5,"brightness":5.0}}""",
        )
        assertEquals(1.0f, high.nightMode.dimAlpha, 0.0001f)
        assertEquals(1.0f, high.nightMode.brightness!!, 0.0001f)

        val nullBrightness = HaDashboardConfig.parse(
            """{"night_mode":{"enabled":true,"brightness":null}}""",
        )
        assertNull(nullBrightness.nightMode.brightness)
    }

    @Test fun importValidatesNightModeAcceptsValidConfigs() {
        val full = HaConfigTransfer.validateAndSanitize(
            """{"night_mode":{"enabled":true,"dim_alpha":0.4,"hide_ha_strip":false,"brightness":0.1}}""",
        )
        assertTrue(full.ok)
        assertTrue(full.config.nightMode.enabled)
        assertEquals(0.4f, full.config.nightMode.dimAlpha, 0.0001f)
        assertEquals(0.1f, full.config.nightMode.brightness!!, 0.0001f)

        val minimal = HaConfigTransfer.validateAndSanitize("""{"night_mode":{"enabled":false}}""")
        assertTrue(minimal.ok)
        assertFalse(minimal.config.nightMode.enabled)

        val boundaries = HaConfigTransfer.validateAndSanitize(
            """{"night_mode":{"enabled":true,"dim_alpha":0,"brightness":1}}""",
        )
        assertTrue(boundaries.ok)

        val nullBrightness = HaConfigTransfer.validateAndSanitize(
            """{"night_mode":{"enabled":true,"brightness":null}}""",
        )
        assertTrue(nullBrightness.ok)
        assertNull(nullBrightness.config.nightMode.brightness)
    }

    @Test fun importValidatesNightModeRejectsInvalidTypesAndRanges() {
        val notObj = HaConfigTransfer.validateAndSanitize("""{"night_mode":true}""")
        assertFalse(notObj.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, notObj.error)
        assertTrue(notObj.detail.contains("night_mode"))

        val badEnabled = HaConfigTransfer.validateAndSanitize("""{"night_mode":{"enabled":"yes"}}""")
        assertFalse(badEnabled.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badEnabled.error)
        assertTrue(badEnabled.detail.contains("enabled"))

        val badHide = HaConfigTransfer.validateAndSanitize("""{"night_mode":{"hide_ha_strip":1}}""")
        assertFalse(badHide.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badHide.error)
        assertTrue(badHide.detail.contains("hide_ha_strip"))

        val badAlphaType = HaConfigTransfer.validateAndSanitize("""{"night_mode":{"dim_alpha":"0.3"}}""")
        assertFalse(badAlphaType.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badAlphaType.error)
        assertTrue(badAlphaType.detail.contains("dim_alpha"))

        val badAlphaNeg = HaConfigTransfer.validateAndSanitize("""{"night_mode":{"dim_alpha":-0.1}}""")
        assertFalse(badAlphaNeg.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badAlphaNeg.error)
        assertTrue(badAlphaNeg.detail.contains("dim_alpha"))

        val badAlphaOver = HaConfigTransfer.validateAndSanitize("""{"night_mode":{"dim_alpha":1.2}}""")
        assertFalse(badAlphaOver.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badAlphaOver.error)
        assertTrue(badAlphaOver.detail.contains("dim_alpha"))

        val badBrightType = HaConfigTransfer.validateAndSanitize("""{"night_mode":{"brightness":"low"}}""")
        assertFalse(badBrightType.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badBrightType.error)
        assertTrue(badBrightType.detail.contains("brightness"))

        val badBrightRange = HaConfigTransfer.validateAndSanitize("""{"night_mode":{"brightness":1.5}}""")
        assertFalse(badBrightRange.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badBrightRange.error)
        assertTrue(badBrightRange.detail.contains("brightness"))
    }

    @Test fun nightModeResolveDisabledOrInvalidQuietHours() {
        val disabled = HaNightModeConfig(enabled = false, dimAlpha = 0.2f, hideHaStrip = true, brightness = 0.1f)
        val s1 = HaNightMode.resolve(disabled, "23:00-06:00", 23 * 60 + 30)
        assertFalse(s1.active)
        assertEquals(1.0f, s1.stripAlpha, 0.0001f)
        assertTrue(s1.stripVisible)
        assertNull(s1.windowBrightness)

        val enabled = HaNightModeConfig(enabled = true, dimAlpha = 0.2f, hideHaStrip = true, brightness = 0.1f)
        for (qh in listOf("", "   ", "invalid", "23:00-23:00")) {
            val s = HaNightMode.resolve(enabled, qh, 23 * 60 + 30)
            assertFalse("Expected inactive for quietHours='$qh'", s.active)
            assertEquals(1.0f, s.stripAlpha, 0.0001f)
            assertTrue(s.stripVisible)
            assertNull(s.windowBrightness)
        }
    }

    @Test fun nightModeResolveSameDayQuietHours() {
        val cfg = HaNightModeConfig(enabled = true, dimAlpha = 0.4f, hideHaStrip = false, brightness = 0.2f)
        val before = HaNightMode.resolve(cfg, "13:00-15:00", 12 * 60 + 59)
        assertFalse(before.active)
        assertEquals(1.0f, before.stripAlpha, 0.0001f)
        assertNull(before.windowBrightness)

        val start = HaNightMode.resolve(cfg, "13:00-15:00", 13 * 60)
        assertTrue(start.active)
        assertEquals(0.4f, start.stripAlpha, 0.0001f)
        assertTrue(start.stripVisible)
        assertEquals(0.2f, start.windowBrightness!!, 0.0001f)

        val end = HaNightMode.resolve(cfg, "13:00-15:00", 15 * 60)
        assertFalse(end.active)
        assertNull(end.windowBrightness)
    }

    @Test fun nightModeResolveCrossMidnightQuietHours() {
        val cfg = HaNightModeConfig(enabled = true, dimAlpha = 0.35f, hideHaStrip = false, brightness = null)
        assertFalse(HaNightMode.resolve(cfg, "23:00-06:00", 22 * 60 + 59).active)
        assertTrue(HaNightMode.resolve(cfg, "23:00-06:00", 23 * 60).active)
        assertTrue(HaNightMode.resolve(cfg, "23:00-06:00", 0).active)
        assertTrue(HaNightMode.resolve(cfg, "23:00-06:00", 5 * 60 + 59).active)
        assertFalse(HaNightMode.resolve(cfg, "23:00-06:00", 6 * 60).active)
        assertNull(HaNightMode.resolve(cfg, "23:00-06:00", 2 * 60).windowBrightness)
    }

    @Test fun nightModeResolveHideHaStripAndClamping() {
        val low = HaNightModeConfig(enabled = true, dimAlpha = 0.02f, hideHaStrip = true, brightness = 0.0f)
        val sLow = HaNightMode.resolve(low, "23:00-06:00", 1 * 60)
        assertTrue(sLow.active)
        assertEquals(0.1f, sLow.stripAlpha, 0.0001f)
        assertFalse(sLow.stripVisible)
        assertEquals(0.01f, sLow.windowBrightness!!, 0.0001f)

        val high = HaNightModeConfig(enabled = true, dimAlpha = 2.0f, hideHaStrip = false, brightness = 3.0f)
        val sHigh = HaNightMode.resolve(high, "23:00-06:00", 1 * 60)
        assertTrue(sHigh.active)
        assertEquals(1.0f, sHigh.stripAlpha, 0.0001f)
        assertTrue(sHigh.stripVisible)
        assertEquals(1.0f, sHigh.windowBrightness!!, 0.0001f)
    }

    // ---- Goal B: vacuum & climate domains ----

    @Test fun supportedDomainsToggleableAndPickerIncludeVacuumAndClimate() {
        assertTrue("vacuum" in HaApi.SUPPORTED_DOMAINS)
        assertTrue("climate" in HaApi.SUPPORTED_DOMAINS)
        assertTrue(HaApi.isToggleable("vacuum.robot"))
        assertTrue(HaApi.isToggleable("climate.living_room"))
        assertTrue("vacuum" in HaButtonPicker.DOMAINS)
        assertTrue("climate" in HaButtonPicker.DOMAINS)

        val choices = HaButtonPicker.choices(
            states = listOf(
                entity("vacuum.robot", "docked"),
                entity("climate.living_room", "cool"),
                entity("sensor.temperature", "24"),
            ),
            current = emptyList(),
        )
        assertEquals(setOf("vacuum.robot", "climate.living_room"), choices.map { it.entityId }.toSet())
    }

    @Test fun serviceForVacuumAutoAndToggle() {
        assertEquals(HaServiceCall("vacuum", "return_to_base"), HaApi.serviceFor("vacuum.robot", "auto", "cleaning"))
        assertEquals(HaServiceCall("vacuum", "return_to_base"), HaApi.serviceFor("vacuum.robot", "toggle", " CLEANING "))
        assertEquals(HaServiceCall("vacuum", "start"), HaApi.serviceFor("vacuum.robot", "auto", "docked"))
        assertEquals(HaServiceCall("vacuum", "start"), HaApi.serviceFor("vacuum.robot", "toggle", "idle"))
        assertEquals(HaServiceCall("vacuum", "start"), HaApi.serviceFor("vacuum.robot", "auto", "paused"))
        assertEquals(HaServiceCall("vacuum", "start"), HaApi.serviceFor("vacuum.robot", "auto", null))
    }

    @Test fun serviceForVacuumExplicitActions() {
        assertEquals(HaServiceCall("vacuum", "start"), HaApi.serviceFor("vacuum.robot", "start", "cleaning"))
        assertEquals(HaServiceCall("vacuum", "return_to_base"), HaApi.serviceFor("vacuum.robot", "return_to_base", "docked"))
        assertEquals(HaServiceCall("vacuum", "return_to_base"), HaApi.serviceFor("vacuum.robot", "dock", "idle"))
        assertEquals(HaServiceCall("vacuum", "pause"), HaApi.serviceFor("vacuum.robot", "pause", "cleaning"))
        assertEquals(HaServiceCall("vacuum", "stop"), HaApi.serviceFor("vacuum.robot", "stop", "cleaning"))
        assertNull(HaApi.serviceFor("vacuum.robot", "turn_on", "docked"))
    }

    @Test fun serviceForClimateAutoAndToggle() {
        assertEquals(HaServiceCall("climate", "turn_on"), HaApi.serviceFor("climate.living_room", "auto", "off"))
        assertEquals(HaServiceCall("climate", "turn_on"), HaApi.serviceFor("climate.living_room", "toggle", " OFF "))
        assertEquals(HaServiceCall("climate", "turn_off"), HaApi.serviceFor("climate.living_room", "auto", "cool"))
        assertEquals(HaServiceCall("climate", "turn_off"), HaApi.serviceFor("climate.living_room", "toggle", "heat"))
        assertEquals(HaServiceCall("climate", "turn_off"), HaApi.serviceFor("climate.living_room", "auto", null))
    }

    @Test fun serviceForClimateExplicitActions() {
        assertEquals(HaServiceCall("climate", "turn_on"), HaApi.serviceFor("climate.living_room", "turn_on", "cool"))
        assertEquals(HaServiceCall("climate", "turn_off"), HaApi.serviceFor("climate.living_room", "turn_off", "off"))
        assertNull(HaApi.serviceFor("climate.living_room", "open", "off"))
    }

    @Test fun vacuumActiveStateHighlighting() {
        val btn = HaButton(label = "Robot vacuum", entityId = "vacuum.robot")
        assertTrue(HaApi.isActiveState("cleaning"))
        assertTrue(HaButtonState.isActive(btn, mapOf("vacuum.robot" to entity("vacuum.robot", "cleaning"))))

        for (inactive in listOf("docked", "idle", "paused", "returning", "error", "off", "unavailable", "unknown")) {
            assertFalse("Expected $inactive inactive", HaApi.isActiveState(inactive))
            assertFalse(
                "Expected $inactive button inactive",
                HaButtonState.isActive(btn, mapOf("vacuum.robot" to entity("vacuum.robot", inactive))),
            )
        }
    }

    @Test fun climateActiveStateHighlighting() {
        val btn = HaButton(label = "Living AC", entityId = "climate.living_room")
        for (mode in listOf("heat", "cool", "heat_cool", "auto", "dry", "fan_only")) {
            assertTrue("Expected $mode active in HaApi", HaApi.isActiveState(mode))
            assertTrue(
                "Expected $mode active in HaButtonState",
                HaButtonState.isActive(btn, mapOf("climate.living_room" to entity("climate.living_room", mode))),
            )
        }
        for (inactive in listOf("off", "unavailable", "unknown", "")) {
            assertFalse("Expected '$inactive' inactive in HaApi", HaApi.isActiveState(inactive))
            assertFalse(
                "Expected '$inactive' inactive in HaButtonState",
                HaButtonState.isActive(btn, mapOf("climate.living_room" to entity("climate.living_room", inactive))),
            )
        }
    }

    @Test fun dashboardConfigParsesVacuumActions() {
        val raw = """
            {
              "buttons": [
                {"label": "Start", "entity_id": "vacuum.robot", "action": "start"},
                {"label": "Dock", "entity_id": "vacuum.robot", "action": "dock"},
                {"label": "Return", "entity_id": "vacuum.robot", "action": "return_to_base"},
                {"label": "Pause", "entity_id": "vacuum.robot", "action": "pause"},
                {"label": "Stop", "entity_id": "vacuum.robot", "action": "stop"}
              ]
            }
        """.trimIndent()
        val cfg = HaDashboardConfig.parse(raw)
        assertEquals(listOf("start", "dock", "return_to_base", "pause", "stop"), cfg.buttons.map { it.action })
    }

    @Test fun lockConfirmDefaultUnchangedForNewDomains() {
        assertTrue(HaButtonState.needsConfirm(HaButton(label = "Front door", entityId = "lock.front_door")))
        assertFalse(HaButtonState.needsConfirm(HaButton(label = "Robot vacuum", entityId = "vacuum.robot")))
        assertFalse(HaButtonState.needsConfirm(HaButton(label = "Living AC", entityId = "climate.living_room")))
    }
}
