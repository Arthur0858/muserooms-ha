package io.github.muserooms.ha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HaX100Round2bTest {

    private fun txt(vararg pairs: Pair<String, String?>): Map<String, ByteArray?> =
        pairs.associate { (k, v) -> k to v?.toByteArray(Charsets.UTF_8) }

    // ---- HaDiscoveryParser.fromTxt ----

    @Test fun fromTxtPrefersInternalUrlOverBaseUrlAndHost() {
        val result = HaDiscoveryParser.fromTxt(
            serviceName = "Home",
            host = "192.168.1.50",
            port = 8123,
            txt = txt(
                "internal_url" to "http://192.168.1.10:8123",
                "base_url" to "https://ha.example.com",
                "location_name" to "My Home",
                "version" to "2025.4.1",
            ),
        )
        assertEquals(
            HaDiscovered(
                name = "My Home",
                url = "http://192.168.1.10:8123",
                version = "2025.4.1",
                source = HaDiscoveryParser.SOURCE_MDNS,
            ),
            result,
        )
    }

    @Test fun fromTxtFallsBackToBaseUrlWhenInternalUrlMissingOrBlank() {
        val result = HaDiscoveryParser.fromTxt(
            serviceName = "Home",
            host = "192.168.1.50",
            port = 8123,
            txt = txt(
                "internal_url" to "   ",
                "base_url" to "https://ha.example.com:8123",
                "version" to "2025.3.0",
            ),
        )
        assertEquals("https://ha.example.com:8123", result?.url)
        assertEquals("Home", result?.name)
        assertEquals("2025.3.0", result?.version)
    }

    @Test fun fromTxtFallsBackToHostAndPortWhenNoTxtUrls() {
        val result = HaDiscoveryParser.fromTxt(
            serviceName = "LivingHA",
            host = "192.168.1.42",
            port = 8123,
            txt = emptyMap(),
        )
        assertEquals(
            HaDiscovered(
                name = "LivingHA",
                url = "http://192.168.1.42:8123",
                version = "",
                source = HaDiscoveryParser.SOURCE_MDNS,
            ),
            result,
        )
    }

    @Test fun fromTxtBracketsIpv6Host() {
        val result = HaDiscoveryParser.fromTxt(
            serviceName = "IPv6HA",
            host = "fe80::1234:5678",
            port = 8123,
            txt = emptyMap(),
        )
        assertEquals("http://[fe80::1234:5678]:8123", result?.url)
    }

    @Test fun fromTxtDoesNotDoubleBracketIpv6HostAndStripsZoneId() {
        val bracketed = HaDiscoveryParser.fromTxt(
            serviceName = "IPv6Bracket",
            host = "[fd00::1]",
            port = 8123,
            txt = emptyMap(),
        )
        assertEquals("http://[fd00::1]:8123", bracketed?.url)

        val withZone = HaDiscoveryParser.fromTxt(
            serviceName = "IPv6Zone",
            host = "fe80::1%wlan0",
            port = 8123,
            txt = emptyMap(),
        )
        assertEquals("http://[fe80::1]:8123", withZone?.url)
    }

    @Test fun fromTxtReturnsNullWhenHostIsNullAndNoTxtUrls() {
        assertNull(HaDiscoveryParser.fromTxt("Home", null, 8123, emptyMap()))
        assertNull(HaDiscoveryParser.fromTxt("Home", "   ", 8123, emptyMap()))
    }

    @Test fun fromTxtRejectsNonHttpSchemes() {
        assertNull(
            HaDiscoveryParser.fromTxt(
                serviceName = "Bad",
                host = null,
                port = 8123,
                txt = txt("internal_url" to "ftp://192.168.1.10:8123"),
            ),
        )
        assertNull(
            HaDiscoveryParser.fromTxt(
                serviceName = "Bad",
                host = "192.168.1.10",
                port = 8123,
                txt = txt("internal_url" to "javascript:alert(1)"),
            ),
        )
        assertNull(
            HaDiscoveryParser.fromTxt(
                serviceName = "Bad",
                host = null,
                port = 8123,
                txt = txt("base_url" to "ws://192.168.1.10:8123"),
            ),
        )
    }

    @Test fun fromTxtStripsTrailingSlashes() {
        val result = HaDiscoveryParser.fromTxt(
            serviceName = "Home",
            host = null,
            port = 8123,
            txt = txt("internal_url" to "https://ha.local:8123///"),
        )
        assertEquals("https://ha.local:8123", result?.url)
    }

    @Test fun fromTxtUsesLocationNameOrFallsBackToServiceName() {
        val withLocation = HaDiscoveryParser.fromTxt(
            serviceName = "service-name",
            host = "10.0.0.5",
            port = 8123,
            txt = txt("location_name" to "  Taipei Home  "),
        )
        assertEquals("Taipei Home", withLocation?.name)

        val withoutLocation = HaDiscoveryParser.fromTxt(
            serviceName = "  service-name  ",
            host = "10.0.0.5",
            port = 8123,
            txt = txt("location_name" to null),
        )
        assertEquals("service-name", withoutLocation?.name)
    }

    @Test fun fromTxtRejectsInvalidPortWhenUsingHostFallback() {
        assertNull(HaDiscoveryParser.fromTxt("Home", "192.168.1.10", 0, emptyMap()))
        assertNull(HaDiscoveryParser.fromTxt("Home", "192.168.1.10", -1, emptyMap()))
        assertNull(HaDiscoveryParser.fromTxt("Home", "192.168.1.10", 70000, emptyMap()))
    }

    // ---- HaDiscoveryParser.dedupe ----

    @Test fun dedupeMergesSameUrlKeepingFirstAndSortsByName() {
        val items = listOf(
            HaDiscovered("Zeta", "http://192.168.1.20:8123", "2025.4.0", "mdns"),
            HaDiscovered("Alpha First", "http://192.168.1.10:8123/", "2025.4.1", "mdns"),
            HaDiscovered("Alpha Duplicate", "HTTP://192.168.1.10:8123", "2025.3.0", "mdns"),
            HaDiscovered("Beta", "http://192.168.1.30:8123", "2025.4.1", "mdns"),
        )
        val result = HaDiscoveryParser.dedupe(items)
        assertEquals(3, result.size)
        assertEquals(listOf("Alpha First", "Beta", "Zeta"), result.map { it.name })
        assertEquals("2025.4.1", result[0].version)
    }

    // ---- HaDiscoveryParser.manualCandidates ----

    @Test fun manualCandidatesIncludesGatewayWhenValidIpv4() {
        assertEquals(
            listOf("http://homeassistant.local:8123", "http://192.168.1.1:8123"),
            HaDiscoveryParser.manualCandidates("192.168.1.1"),
        )
        assertEquals(
            listOf("http://homeassistant.local:8123", "http://10.0.0.1:8123"),
            HaDiscoveryParser.manualCandidates("  10.0.0.1  "),
        )
    }

    @Test fun manualCandidatesReturnsOnlyMdnsDefaultWhenGatewayInvalid() {
        val expected = listOf("http://homeassistant.local:8123")
        assertEquals(expected, HaDiscoveryParser.manualCandidates(null))
        assertEquals(expected, HaDiscoveryParser.manualCandidates(""))
        assertEquals(expected, HaDiscoveryParser.manualCandidates("0.0.0.0"))
        assertEquals(expected, HaDiscoveryParser.manualCandidates("256.1.1.1"))
        assertEquals(expected, HaDiscoveryParser.manualCandidates("192.168.1"))
        assertEquals(expected, HaDiscoveryParser.manualCandidates("fe80::1"))
        assertEquals(expected, HaDiscoveryParser.manualCandidates("not-an-ip"))
    }

    // ---- HaWizardLogic.realtimeDecision ----

    @Test fun realtimeDecisionSwitchesToOffWhenWebSocketFails() {
        assertEquals("off", HaWizardLogic.realtimeDecision(wsOk = false, currentMode = "auto"))
        assertEquals("off", HaWizardLogic.realtimeDecision(wsOk = false, currentMode = "off"))
        assertEquals("off", HaWizardLogic.realtimeDecision(wsOk = false, currentMode = ""))
    }

    @Test fun realtimeDecisionReturnsAutoOrPreservesExplicitOffWhenWebSocketSucceeds() {
        assertEquals("auto", HaWizardLogic.realtimeDecision(wsOk = true, currentMode = "auto"))
        assertEquals("auto", HaWizardLogic.realtimeDecision(wsOk = true, currentMode = "  auto  "))
        assertEquals("auto", HaWizardLogic.realtimeDecision(wsOk = true, currentMode = ""))
        assertEquals("off", HaWizardLogic.realtimeDecision(wsOk = true, currentMode = "off"))
        assertEquals("off", HaWizardLogic.realtimeDecision(wsOk = true, currentMode = "OFF"))
    }
}
