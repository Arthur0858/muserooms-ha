package io.github.muserooms.ha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class HaErrorClassifierTest {
    @Test fun classifiesNetworkFailures() {
        assertEquals(HaApi.MSG_TIMEOUT, HaErrorClassifier.classify(SocketTimeoutException("timeout")))
        assertEquals(HaApi.MSG_HOST_NOT_FOUND, HaErrorClassifier.classify(UnknownHostException("nope.invalid")))
        assertEquals(HaApi.MSG_REFUSED, HaErrorClassifier.classify(ConnectException("Connection refused")))
        assertEquals(HaApi.MSG_SSL, HaErrorClassifier.classify(SSLHandshakeException("Chain validation failed")))
        assertEquals(HaApi.MSG_BAD_URL, HaErrorClassifier.classify(MalformedURLException("no protocol")))
        assertEquals(HaApi.MSG_CLEARTEXT, HaErrorClassifier.classify(IOException("CLEARTEXT communication to 192.0.2.1 not permitted by network security policy")))
        assertEquals(HaApi.MSG_PROTOCOL, HaErrorClassifier.classify(IOException("unexpected end of stream on http://...")))
        assertEquals(HaApi.MSG_OFFLINE, HaErrorClassifier.classify(IOException("socket closed")))
        assertEquals(HaApi.MSG_FAILED, HaErrorClassifier.classify(IllegalStateException("x")))
        assertEquals(HaApi.MSG_FAILED, HaErrorClassifier.classify(null))
    }

    @Test fun looksThroughCauseChain() {
        val wrapped = IOException("wrapper", SSLHandshakeException("bad cert"))
        assertEquals(HaApi.MSG_SSL, HaErrorClassifier.classify(wrapped))
        val deep = RuntimeException("outer", IOException("middle", SocketTimeoutException("read timed out")))
        assertEquals(HaApi.MSG_TIMEOUT, HaErrorClassifier.classify(deep))
    }

    @Test fun transientVersusConfigurationErrors() {
        assertTrue(HaErrorClassifier.isTransient(HaApi.MSG_TIMEOUT))
        assertTrue(HaErrorClassifier.isTransient(HaApi.MSG_REFUSED))
        assertTrue(HaErrorClassifier.isTransient(HaApi.MSG_OFFLINE))
        assertFalse(HaErrorClassifier.isTransient(HaApi.MSG_AUTH))
        assertFalse(HaErrorClassifier.isTransient(HaApi.MSG_NO_TOKEN))
        assertFalse(HaErrorClassifier.isTransient(HaApi.MSG_BAD_URL))
    }

    @Test fun httpCodesKeepTheirMeaning() {
        assertEquals(HaApi.MSG_AUTH, HaApi.describe(401))
        assertEquals(HaApi.MSG_AUTH, HaApi.describe(403))
        assertEquals(HaApi.MSG_NOT_FOUND, HaApi.describe(404))
        assertEquals(HaApi.MSG_HTTP, HaApi.describe(500))
    }
}

class HaReconnectBackoffTest {
    @Test fun normalIntervalWhileHealthy() {
        val b = HaReconnectBackoff(baseMs = 60_000, initialMs = 5_000, maxMs = 60_000)
        assertEquals(60_000L, b.nextDelayMs())
        assertFalse(b.reconnecting)
    }

    @Test fun doublesAfterEachTransientFailureAndCaps() {
        val b = HaReconnectBackoff(baseMs = 60_000, initialMs = 5_000, maxMs = 60_000)
        val seen = mutableListOf<Long>()
        repeat(7) { b.onFailure(); seen += b.nextDelayMs() }
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L, 60_000L), seen)
        assertTrue(b.reconnecting)
        assertEquals(5, b.consecutiveFailures.coerceAtMost(5))
    }

    @Test fun successReturnsToNormalInterval() {
        val b = HaReconnectBackoff()
        b.onFailure(); b.onFailure()
        assertEquals(10_000L, b.nextDelayMs())
        b.onSuccess()
        assertEquals(60_000L, b.nextDelayMs())
        assertEquals(0, b.consecutiveFailures)
    }

    @Test fun nonTransientFailureKeepsNormalInterval() {
        val b = HaReconnectBackoff()
        b.onFailure(); b.onFailure()
        b.onFailure(transient = false)
        assertEquals(60_000L, b.nextDelayMs())
        assertFalse(b.reconnecting)
    }

    @Test fun manyFailuresDoNotOverflow() {
        val b = HaReconnectBackoff(initialMs = 1_000, maxMs = 300_000)
        repeat(1000) { b.onFailure() }
        assertEquals(300_000L, b.nextDelayMs())
    }
}

class HaBatteryGuardTest {
    private val cfg = HaBatteryGuardConfig(enabled = true, batteryEntity = "sensor.tablet_battery", plugEntity = "switch.charger_plug")

    @Test fun disabledByDefault() {
        val d = HaDashboardConfig.parse("{}").batteryGuard
        assertFalse(d.enabled)
        assertFalse(d.active)
        assertEquals(35, d.low)
        assertEquals(80, d.high)
        assertEquals("", d.plugEntity)
        assertEquals(HaGuardAction.NONE, HaBatteryGuard.decide(d, "10", "off"))
    }

    @Test fun parsesDashboardObject() {
        val g = HaDashboardConfig.parse("""{"battery_guard": {"enabled": true, "battery_entity": "sensor.tablet_battery",
            "plug_entity": "switch.charger_plug", "low": 30, "high": 85}}""").batteryGuard
        assertEquals(HaBatteryGuardConfig(true, "sensor.tablet_battery", "switch.charger_plug", 30, 85), g)
        assertTrue(g.active)
        val bad = HaDashboardConfig.parse("""{"battery_guard": {"enabled": true, "battery_entity": "sensor.b",
            "plug_entity": "switch.p", "low": 90, "high": 20}}""").batteryGuard
        assertEquals(35, bad.low)
        assertEquals(80, bad.high)
        val notSwitch = cfg.copy(plugEntity = "light.lamp")
        assertFalse(notSwitch.active)
    }

    @Test fun turnsPlugOnBelowLow() {
        assertEquals(HaGuardAction.TURN_ON, HaBatteryGuard.decide(cfg, "34", "off"))
        assertEquals(HaGuardAction.TURN_ON, HaBatteryGuard.decide(cfg, "20.5", "off"))
        assertEquals(HaGuardAction.NONE, HaBatteryGuard.decide(cfg, "34", "on"))
    }

    @Test fun turnsPlugOffAboveHigh() {
        assertEquals(HaGuardAction.TURN_OFF, HaBatteryGuard.decide(cfg, "81", "on"))
        assertEquals(HaGuardAction.TURN_OFF, HaBatteryGuard.decide(cfg, "100", "on"))
        assertEquals(HaGuardAction.NONE, HaBatteryGuard.decide(cfg, "81", "off"))
    }

    @Test fun hysteresisBandAndBoundariesDoNothing() {
        for (p in listOf("35", "50", "80")) {
            assertEquals(HaGuardAction.NONE, HaBatteryGuard.decide(cfg, p, "on"))
            assertEquals(HaGuardAction.NONE, HaBatteryGuard.decide(cfg, p, "off"))
        }
    }

    @Test fun missingOrUnavailableStatesDoNothing() {
        assertEquals(HaGuardAction.NONE, HaBatteryGuard.decide(cfg, null, "off"))
        assertEquals(HaGuardAction.NONE, HaBatteryGuard.decide(cfg, "unavailable", "off"))
        assertEquals(HaGuardAction.NONE, HaBatteryGuard.decide(cfg, "unknown", "off"))
        assertEquals(HaGuardAction.NONE, HaBatteryGuard.decide(cfg, "120", "on"))
        assertEquals(HaGuardAction.NONE, HaBatteryGuard.decide(cfg, "20", "unavailable"))
        assertEquals(HaGuardAction.NONE, HaBatteryGuard.decide(cfg, "90", null))
        assertEquals(20.0, HaBatteryGuard.percent(" 20% ")!!, 0.0)
        assertNull(HaBatteryGuard.percent("abc"))
    }

    @Test fun decidesFromStateMap() {
        val states = listOf(
            HaEntity("sensor.tablet_battery", "30", "Tablet battery", "%", "battery"),
            HaEntity("switch.charger_plug", "off", "Charger plug", "", ""),
        ).associateBy { it.entityId }
        assertEquals(HaGuardAction.TURN_ON, HaBatteryGuard.decide(cfg, states))
        assertEquals("turn_on", HaBatteryGuard.serviceAction(HaGuardAction.TURN_ON))
        assertEquals("turn_off", HaBatteryGuard.serviceAction(HaGuardAction.TURN_OFF))
        assertNull(HaBatteryGuard.serviceAction(HaGuardAction.NONE))
    }
}
