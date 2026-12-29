package io.github.muserooms.ha

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class HaX100Round3bTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    // ---- HaTheme ----

    @Test fun themeResolveAllModesAndUnknownFallback() {
        assertEquals(HaTheme.DARK, HaTheme.resolve("auto", systemNight = true))
        assertEquals(HaTheme.LIGHT, HaTheme.resolve("auto", systemNight = false))
        assertEquals(HaTheme.DARK, HaTheme.resolve("dark", systemNight = false))
        assertEquals(HaTheme.LIGHT, HaTheme.resolve("light", systemNight = true))
        assertEquals(HaTheme.HIGH_CONTRAST, HaTheme.resolve("high_contrast", systemNight = false))
        assertEquals(HaTheme.HIGH_CONTRAST, HaTheme.resolve(" HIGH_CONTRAST ", systemNight = true))
        // Unknown values fall back to auto
        assertEquals(HaTheme.DARK, HaTheme.resolve("neon", systemNight = true))
        assertEquals(HaTheme.LIGHT, HaTheme.resolve("", systemNight = false))
    }

    @Test fun themeHighContrastMeetsWcadAAA() {
        val hc = HaTheme.HIGH_CONTRAST
        assertTrue(HaTheme.contrastRatio(hc.text, hc.panelBg) >= 7.0)
        assertTrue(HaTheme.contrastRatio(hc.textMuted, hc.panelBg) >= 7.0)
        assertTrue(HaTheme.contrastRatio(HaTheme.textOn(hc.active, hc), hc.active) >= 7.0)
        assertTrue(HaTheme.contrastRatio(HaTheme.textOn(hc.idle, hc), hc.idle) >= 7.0)
    }

    @Test fun themeLightAndDarkMeetWcagAA() {
        assertTrue(HaTheme.contrastRatio(HaTheme.DARK.text, HaTheme.DARK.panelBg) >= 4.5)
        assertTrue(HaTheme.contrastRatio(HaTheme.DARK.textMuted, HaTheme.DARK.panelBg) >= 4.5)
        assertTrue(HaTheme.contrastRatio(HaTheme.LIGHT.text, HaTheme.LIGHT.panelBg) >= 4.5)
        assertTrue(HaTheme.contrastRatio(HaTheme.LIGHT.textMuted, HaTheme.LIGHT.panelBg) >= 4.5)
    }

    @Test fun themeContrastRatioKnownValues() {
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        assertEquals(21.0, HaTheme.contrastRatio(white, black), 0.01)
        assertEquals(21.0, HaTheme.contrastRatio(black, white), 0.01)
        assertEquals(1.0, HaTheme.contrastRatio(white, white), 0.001)
        assertEquals(1.0, HaTheme.contrastRatio(black, black), 0.001)
    }

    @Test fun themeWithAlphaAndTextOn() {
        val tinted = HaTheme.withAlpha(0xFF112233.toInt(), 0x80)
        assertEquals(0x80112233.toInt(), tinted)
        // Bright yellow background should pick black text
        assertEquals(0xFF000000.toInt(), HaTheme.textOn(HaTheme.HIGH_CONTRAST.active, HaTheme.HIGH_CONTRAST))
        // Dark panel background should keep white text
        assertEquals(HaTheme.DARK.text, HaTheme.textOn(HaTheme.DARK.panelBg, HaTheme.DARK))
    }

    // ---- HaLocale ----

    @Test fun localePickAutoAllBranches() {
        assertEquals("zh-TW", HaLocale.pick("auto", Locale.forLanguageTag("zh-TW")))
        assertEquals("zh-TW", HaLocale.pick("auto", Locale.forLanguageTag("zh-Hant")))
        assertEquals("zh-TW", HaLocale.pick("auto", Locale.forLanguageTag("zh-HK")))
        assertEquals("ja", HaLocale.pick("auto", Locale.forLanguageTag("ja")))
        assertEquals("ja", HaLocale.pick("auto", Locale.forLanguageTag("ja-JP")))
        assertEquals("en", HaLocale.pick("auto", Locale.forLanguageTag("en-US")))
        assertEquals("en", HaLocale.pick("auto", Locale.forLanguageTag("fr-FR")))
        assertEquals("en", HaLocale.pick("auto", Locale.forLanguageTag("zh-CN")))
    }

    @Test fun localePickExplicitOverridesAndInvalidFallback() {
        val jaLocale = Locale.forLanguageTag("ja-JP")
        assertEquals("en", HaLocale.pick("en", jaLocale))
        assertEquals("zh-TW", HaLocale.pick("zh-TW", jaLocale))
        assertEquals("zh-TW", HaLocale.pick("zh-tw", Locale.US))
        assertEquals("ja", HaLocale.pick("ja", Locale.US))
        // Unsupported explicit values fall back to system
        assertEquals("ja", HaLocale.pick("de", jaLocale))
        assertEquals("en", HaLocale.pick("zh-CN", Locale.US))
    }

    @Test fun localeIsChineseHelper() {
        assertTrue(HaLocale.isChinese("zh-TW"))
        assertTrue(HaLocale.isChinese("zh"))
        assertTrue(HaLocale.isChinese("zh-Hant"))
        assertTrue(HaLocale.isChinese("zh_TW"))
        assertFalse(HaLocale.isChinese("en"))
        assertFalse(HaLocale.isChinese("ja"))
        assertFalse(HaLocale.isChinese(""))
    }

    // ---- Tri-lingual strings.xml parity ----

    private fun resolveResFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.isFile) return direct
        val fromRoot = File("app/$relativePath")
        if (fromRoot.isFile) return fromRoot
        throw AssertionError("Could not locate resource file: $relativePath (cwd=${File(".").absolutePath})")
    }

    private fun loadHaStrings(relativePath: String): Map<String, String> {
        val file = resolveResFile(relativePath)
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val out = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i)
            val name = el.attributes?.getNamedItem("name")?.nodeValue ?: continue
            if (name.startsWith("ha_")) {
                out[name] = el.textContent ?: ""
            }
        }
        return out
    }

    private fun formatSpecifiers(value: String): List<String> {
        val withoutEscapedPercent = value.replace("%%", "")
        val regex = Regex("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z]")
        return regex.findAll(withoutEscapedPercent).map { it.value }.sorted().toList()
    }

    @Test fun stringsXmlHaKeysMatchAcrossEnZhTwAndJa() {
        val en = loadHaStrings("src/main/res/values/strings.xml")
        val zh = loadHaStrings("src/main/res/values-zh-rTW/strings.xml")
        val ja = loadHaStrings("src/main/res/values-ja/strings.xml")

        assertTrue("Expected non-empty ha_ strings in en", en.size >= 160)
        assertEquals("zh-TW ha_ keys must match en", en.keys, zh.keys)
        assertEquals("ja ha_ keys must match en", en.keys, ja.keys)
    }

    @Test fun stringsXmlHaFormatPlaceholdersMatchAcrossAllThreeLocales() {
        val en = loadHaStrings("src/main/res/values/strings.xml")
        val zh = loadHaStrings("src/main/res/values-zh-rTW/strings.xml")
        val ja = loadHaStrings("src/main/res/values-ja/strings.xml")

        for ((key, enVal) in en) {
            val expected = formatSpecifiers(enVal)
            assertEquals("Format placeholders mismatch in zh-TW for $key", expected, formatSpecifiers(zh.getValue(key)))
            assertEquals("Format placeholders mismatch in ja for $key", expected, formatSpecifiers(ja.getValue(key)))
        }
    }

    // ---- Climate target temperature ----

    @Test fun apiSetTemperatureCallBuildsServiceAndJsonBody() {
        val (call, body) = HaApi.setTemperatureCall("climate.living_room", 24.5)
        assertEquals(HaServiceCall("climate", "set_temperature"), call)
        assertEquals("/api/services/climate/set_temperature", call.path)
        val obj = JSONObject(body)
        assertEquals("climate.living_room", obj.getString("entity_id"))
        assertEquals(24.5, obj.getDouble("temperature"), 1e-6)
    }

    @Test fun apiAdjustTargetHalfDegreeStep() {
        assertEquals(24.5, HaApi.adjustTarget(24.0, 0.5, +1)!!, 1e-6)
        assertEquals(23.5, HaApi.adjustTarget(24.0, 0.5, -1)!!, 1e-6)
        // Rounds off-grid value to nearest 0.5 step
        assertEquals(24.5, HaApi.adjustTarget(24.2, 0.5, +1)!!, 1e-6)
    }

    @Test fun apiAdjustTargetOneDegreeStep() {
        assertEquals(25.0, HaApi.adjustTarget(24.0, 1.0, +1)!!, 1e-6)
        assertEquals(22.0, HaApi.adjustTarget(24.0, 1.0, -2)!!, 1e-6)
    }

    @Test fun apiAdjustTargetClampsToRange() {
        assertEquals(35.0, HaApi.adjustTarget(35.0, 1.0, +1)!!, 1e-6)
        assertEquals(35.0, HaApi.adjustTarget(34.5, 1.0, +2)!!, 1e-6)
        assertEquals(7.0, HaApi.adjustTarget(7.0, 0.5, -1)!!, 1e-6)
        assertEquals(16.0, HaApi.adjustTarget(16.0, 1.0, -1, min = 16.0, max = 30.0)!!, 1e-6)
        assertEquals(30.0, HaApi.adjustTarget(30.0, 0.5, +1, min = 16.0, max = 30.0)!!, 1e-6)
    }

    @Test fun apiAdjustTargetNullAndNonFiniteReturnsNull() {
        assertNull(HaApi.adjustTarget(null, 0.5, +1))
        assertNull(HaApi.adjustTarget(Double.NaN, 0.5, +1))
        assertNull(HaApi.adjustTarget(Double.POSITIVE_INFINITY, 1.0, -1))
    }

    @Test fun apiParseEntityObjectReadsTargetTempAndStep() {
        val raw = """
            {
              "entity_id": "climate.bedroom_ac",
              "state": "cool",
              "attributes": {
                "friendly_name": "Bedroom AC",
                "temperature": 25.5,
                "target_temp_step": 0.5
              }
            }
        """.trimIndent()
        val e = HaApi.parseEntity(raw)
        assertNotNull(e)
        assertEquals("climate.bedroom_ac", e!!.entityId)
        assertEquals("cool", e.state)
        assertEquals(25.5, e.targetTemp!!, 1e-6)
        assertEquals(0.5, e.targetStep!!, 1e-6)
    }

    @Test fun apiParseEntityObjectDefaultsTargetTempToNullWhenAbsent() {
        val raw = """
            {
              "entity_id": "light.hall",
              "state": "on",
              "attributes": {"friendly_name": "Hall"}
            }
        """.trimIndent()
        val e = HaApi.parseEntity(raw)
        assertNotNull(e)
        assertNull(e!!.targetTemp)
        assertNull(e.targetStep)
    }

    @Test fun buttonDetailsIncludesTargetTempForClimate() {
        val btn = HaButton(label = "AC", entityId = "climate.living_room")
        val entity = HaEntity(
            entityId = "climate.living_room",
            state = "cool",
            name = "AC",
            unit = "°C",
            deviceClass = "",
            targetTemp = 24.5,
            targetStep = 0.5,
        )
        val enDetails = HaButtonDetails.format(btn, mapOf(entity.entityId to entity), 1_700_000_000_000L, zh = false)
        assertTrue(enDetails.contains("Target temperature: 24.5°C"))
        val zhDetails = HaButtonDetails.format(btn, mapOf(entity.entityId to entity), 1_700_000_000_000L, zh = true)
        assertTrue(zhDetails.contains("目標溫度：24.5°C"))
        assertEquals("24°C", HaButtonDetails.formatTargetTemp(24.0))
        assertEquals("--", HaButtonDetails.formatTargetTemp(null))
    }

    // ---- Config, Transfer & Editor ----

    @Test fun configDefaultsForThemeAndLanguage() {
        val cfg = HaDashboardConfig.EMPTY
        assertEquals("auto", cfg.theme)
        assertEquals("auto", cfg.language)
    }

    @Test fun configParseThemeAndLanguageWithFallback() {
        val valid = HaDashboardConfig.parse("""{"theme": "high_contrast", "language": "ja"}""")
        assertEquals("high_contrast", valid.theme)
        assertEquals("ja", valid.language)

        val unknown = HaDashboardConfig.parse("""{"theme": "rainbow", "language": "fr"}""")
        assertEquals("auto", unknown.theme)
        assertEquals("auto", unknown.language)
    }

    @Test fun configTransferRoundTripAndValidationForThemeAndLanguage() {
        val cfg = HaDashboardConfig(theme = "light", language = "zh-TW")
        val exported = HaConfigTransfer.exportJson(cfg)
        val obj = JSONObject(exported)
        assertEquals("light", obj.getString("theme"))
        assertEquals("zh-TW", obj.getString("language"))

        val imported = HaConfigTransfer.validateAndSanitize(exported)
        assertTrue(imported.ok)
        assertEquals("light", imported.config.theme)
        assertEquals("zh-TW", imported.config.language)

        val badTheme = HaConfigTransfer.validateAndSanitize("""{"theme": 123}""")
        assertFalse(badTheme.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badTheme.error)

        val badLang = HaConfigTransfer.validateAndSanitize("""{"language": true}""")
        assertFalse(badLang.ok)
        assertEquals(HaImportError.INVALID_SCHEMA, badLang.error)
    }

    @Test fun configSaveAndLoadPreservesThemeAndLanguage() {
        val file = File(tempFolder.root, "ha/dashboard.json")
        val cfg = HaDashboardConfig(theme = "dark", language = "en")
        assertTrue(HaDashboardConfig.save(file, cfg))
        val loaded = HaDashboardConfig.load(file)
        assertEquals("dark", loaded.theme)
        assertEquals("en", loaded.language)
    }

    @Test fun editorSetThemeValidatesAndSupportsUndo() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        assertEquals("auto", editor.config.theme)
        assertFalse(editor.setTheme("unknown"))
        assertFalse(editor.setTheme(""))
        assertFalse(editor.dirty)

        assertTrue(editor.setTheme("high_contrast"))
        assertEquals("high_contrast", editor.config.theme)
        assertTrue(editor.dirty)
        assertTrue(editor.canUndo)
        assertTrue(editor.validate().isEmpty())

        assertFalse(editor.setTheme("HIGH_CONTRAST")) // no-op when unchanged

        assertTrue(editor.undo())
        assertEquals("auto", editor.config.theme)
    }
}
