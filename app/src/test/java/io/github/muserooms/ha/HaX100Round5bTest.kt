package io.github.muserooms.ha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Acceptance tests for Round 5 part 2: About/upgrade notice and version/CHANGELOG alignment. */
class HaX100Round5bTest {

    @Test
    fun upgradeDecision_freshInstall_doesNotNotifyAndStoresVersion() {
        val dNull = HaAbout.evaluateUpgrade(null, "0.2.0-beta")
        assertFalse(dNull.shouldNotify)
        assertEquals("0.2.0-beta", dNull.versionToStore)

        val dBlank = HaAbout.evaluateUpgrade("   ", "0.2.0-beta")
        assertFalse(dBlank.shouldNotify)
        assertEquals("0.2.0-beta", dBlank.versionToStore)
    }

    @Test
    fun upgradeDecision_sameVersion_doesNotNotifyOrRewrite() {
        val d = HaAbout.evaluateUpgrade("0.2.0-beta", "0.2.0-beta")
        assertFalse(d.shouldNotify)
        assertNull(d.versionToStore)
    }

    @Test
    fun upgradeDecision_newVersion_notifiesOnceAndStoresNewVersion() {
        val d = HaAbout.evaluateUpgrade("0.1.0-beta", "0.2.0-beta")
        assertTrue(d.shouldNotify)
        assertEquals("0.2.0-beta", d.versionToStore)
    }

    @Test
    fun upgradeDecision_blankCurrentVersion_doesNothing() {
        val d = HaAbout.evaluateUpgrade("0.1.0-beta", "  ")
        assertFalse(d.shouldNotify)
        assertNull(d.versionToStore)
    }

    @Test
    fun highlights_allThreeLanguages_nonEmptyAndDistinct() {
        val en = HaAbout.highlights(HaLocale.EN)
        val zh = HaAbout.highlights(HaLocale.ZH_TW)
        val ja = HaAbout.highlights(HaLocale.JA)

        assertTrue(en.size >= 4)
        assertTrue(zh.size >= 4)
        assertTrue(ja.size >= 4)
        assertTrue(en.all { it.isNotBlank() })
        assertTrue(zh.all { it.isNotBlank() })
        assertTrue(ja.all { it.isNotBlank() })
        assertNotEquals(en.first(), zh.first())
        assertNotEquals(zh.first(), ja.first())
        assertNotEquals(en.first(), ja.first())
    }

    @Test
    fun formatAboutText_debuggableShowsDebugNoticeAndReleaseDoesNot() {
        val debugInfo = HaVersionInfo("0.2.0-beta", 11L, debuggable = true)
        val releaseInfo = HaVersionInfo("0.2.0-beta", 11L, debuggable = false)

        val enDebug = HaAbout.formatAboutText(debugInfo, HaLocale.EN)
        assertTrue(enDebug.contains("0.2.0-beta"))
        assertTrue(enDebug.contains("11"))
        assertTrue(enDebug.contains("debug-signed"))

        val zhDebug = HaAbout.formatAboutText(debugInfo, HaLocale.ZH_TW)
        assertTrue(zhDebug.contains("debug 簽章"))

        val jaDebug = HaAbout.formatAboutText(debugInfo, HaLocale.JA)
        assertTrue(jaDebug.contains("デバッグ署名"))

        val enRelease = HaAbout.formatAboutText(releaseInfo, HaLocale.EN)
        assertTrue(enRelease.contains("Release"))
        assertFalse(enRelease.contains("debug-signed"))
    }

    @Test
    fun formatUpgradeMessage_includesVersionInAllThreeLanguages() {
        val info = HaVersionInfo("0.2.0-beta", 11L, debuggable = false)
        assertTrue(HaAbout.formatUpgradeMessage(info, HaLocale.EN).contains("0.2.0-beta"))
        assertTrue(HaAbout.formatUpgradeMessage(info, HaLocale.ZH_TW).contains("0.2.0-beta"))
        assertTrue(HaAbout.formatUpgradeMessage(info, HaLocale.JA).contains("0.2.0-beta"))
    }

    @Test
    fun repoVersionAndChangelog_areAligned() {
        val root = findRepoRoot()
        val gradleFile = File(root, "app/build.gradle.kts")
        val changelogFile = File(root, "CHANGELOG.md")
        assertTrue("app/build.gradle.kts not found at ${gradleFile.absolutePath}", gradleFile.isFile)
        assertTrue("CHANGELOG.md not found at ${changelogFile.absolutePath}", changelogFile.isFile)

        val gradleLines = gradleFile.readLines(Charsets.UTF_8)
        val nameRegex = Regex("""^\s*versionName\s*=\s*"([^"]+)"\s*$""")
        val codeRegex = Regex("""^\s*versionCode\s*=\s*(\d+)\s*$""")
        val names = gradleLines.mapNotNull { nameRegex.matchEntire(it.substringBefore("//"))?.groupValues?.get(1) }
        val codes = gradleLines.mapNotNull { codeRegex.matchEntire(it.substringBefore("//"))?.groupValues?.get(1)?.toInt() }

        assertEquals(listOf("0.2.0-beta"), names)
        assertEquals(listOf(11), codes)

        val version = names.single()
        val changelogText = changelogFile.readText(Charsets.UTF_8)
        assertTrue(
            "CHANGELOG.md should link to Arthur0858/muserooms-ha/releases",
            changelogText.contains("https://github.com/Arthur0858/muserooms-ha/releases"),
        )

        val section = extractExactChangelogSection(changelogText, version)
        assertTrue("Section for $version must be non-empty", section.isNotBlank())
        assertTrue("0.2.0-beta section must include ### English", section.contains("### English"))
        assertTrue("0.2.0-beta section must include ### 繁體中文", section.contains("### 繁體中文"))
    }

    @Test
    fun changelogExactHeadingMatch_doesNotConfusePrefixVersions() {
        val sample = """
            # Changelog

            ## [0.2.0-beta] - 2026-12-30

            - Beta item.

            ## [0.2.0] - 2026-12-29

            - Stable item.
        """.trimIndent()

        val beta = extractExactChangelogSection(sample, "0.2.0-beta")
        val stable = extractExactChangelogSection(sample, "0.2.0")
        assertTrue(beta.contains("Beta item."))
        assertFalse(beta.contains("Stable item."))
        assertTrue(stable.contains("Stable item."))
        assertFalse(stable.contains("Beta item."))
    }

    private fun extractExactChangelogSection(changelogText: String, version: String): String {
        val headingRegex = Regex("""^## \[([^\]]+)\](?:\s.*)?$""")
        val lines = changelogText.lines()
        val matches = lines.indices.filter { idx ->
            headingRegex.matchEntire(lines[idx])?.groupValues?.get(1) == version
        }
        assertEquals("Expected exactly one ## [$version] section", 1, matches.size)
        val start = matches.single() + 1
        val body = ArrayList<String>()
        for (i in start until lines.size) {
            if (lines[i].startsWith("## ")) break
            body += lines[i]
        }
        return body.joinToString("\n").trim()
    }

    private fun findRepoRoot(): File {
        var cur: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (cur != null) {
            if (File(cur, "app/build.gradle.kts").isFile && File(cur, "CHANGELOG.md").isFile) {
                return cur
            }
            cur = cur.parentFile
        }
        throw AssertionError("Could not locate repository root from ${System.getProperty("user.dir")}")
    }
}
