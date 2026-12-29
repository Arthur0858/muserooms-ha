package io.github.muserooms.ha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HaRound6Test {

    // ---- Goal A: HaSetupWizard.next ----

    @Test fun wizardNextUrlToToken() {
        assertEquals(HaSetupStep.TOKEN, HaSetupWizard.next(HaSetupStep.URL))
    }

    @Test fun wizardNextTokenToTest() {
        assertEquals(HaSetupStep.TEST, HaSetupWizard.next(HaSetupStep.TOKEN))
    }

    @Test fun wizardNextTestSuccessGoesToButtons() {
        assertEquals(
            HaSetupStep.BUTTONS,
            HaSetupWizard.next(HaSetupStep.TEST, testOk = true, testHttpCode = 200),
        )
        assertEquals(
            HaSetupStep.BUTTONS,
            HaSetupWizard.next(HaSetupStep.TEST, testOk = true, testHttpCode = null),
        )
    }

    @Test fun wizardNextTestAuthFailure401GoesToToken() {
        assertEquals(
            HaSetupStep.TOKEN,
            HaSetupWizard.next(HaSetupStep.TEST, testOk = false, testHttpCode = 401),
        )
    }

    @Test fun wizardNextTestAuthFailure403GoesToToken() {
        assertEquals(
            HaSetupStep.TOKEN,
            HaSetupWizard.next(HaSetupStep.TEST, testOk = false, testHttpCode = 403),
        )
    }

    @Test fun wizardNextTestOtherFailuresGoToUrl() {
        assertEquals(
            HaSetupStep.URL,
            HaSetupWizard.next(HaSetupStep.TEST, testOk = false, testHttpCode = 0),
        )
        assertEquals(
            HaSetupStep.URL,
            HaSetupWizard.next(HaSetupStep.TEST, testOk = false, testHttpCode = 404),
        )
        assertEquals(
            HaSetupStep.URL,
            HaSetupWizard.next(HaSetupStep.TEST, testOk = false, testHttpCode = 500),
        )
        assertEquals(
            HaSetupStep.URL,
            HaSetupWizard.next(HaSetupStep.TEST, testOk = false, testHttpCode = null),
        )
        assertEquals(
            HaSetupStep.URL,
            HaSetupWizard.next(HaSetupStep.TEST, testOk = null, testHttpCode = null),
        )
    }

    @Test fun wizardNextButtonsToDoneAndDoneStaysDone() {
        assertEquals(HaSetupStep.DONE, HaSetupWizard.next(HaSetupStep.BUTTONS))
        assertEquals(HaSetupStep.DONE, HaSetupWizard.next(HaSetupStep.DONE))
    }

    // ---- Goal A: HaSetupWizard.shouldOffer ----

    @Test fun wizardShouldOfferWhenNotDismissedAndMissingTokenOrButtons() {
        assertTrue(HaSetupWizard.shouldOffer(hasToken = false, buttonCount = 0, dismissed = false))
        assertTrue(HaSetupWizard.shouldOffer(hasToken = true, buttonCount = 0, dismissed = false))
        assertTrue(HaSetupWizard.shouldOffer(hasToken = false, buttonCount = 3, dismissed = false))
    }

    @Test fun wizardShouldNotOfferWhenDismissedOrFullyConfigured() {
        assertFalse(HaSetupWizard.shouldOffer(hasToken = true, buttonCount = 2, dismissed = false))
        assertFalse(HaSetupWizard.shouldOffer(hasToken = false, buttonCount = 0, dismissed = true))
        assertFalse(HaSetupWizard.shouldOffer(hasToken = true, buttonCount = 0, dismissed = true))
        assertFalse(HaSetupWizard.shouldOffer(hasToken = false, buttonCount = 2, dismissed = true))
        assertFalse(HaSetupWizard.shouldOffer(hasToken = true, buttonCount = 2, dismissed = true))
    }

    // ---- Goal A: HaSetupWizard.checklist ----

    @Test fun wizardChecklistOrderAndAllOk() {
        val items = HaSetupWizard.checklist(
            urlIsDefault = false,
            hasToken = true,
            lastTestOk = true,
            buttonCount = 4,
        )
        assertEquals(listOf("url", "token", "connection", "buttons"), items.map { it.key })
        assertTrue(items.all { it.ok })
    }

    @Test fun wizardChecklistNullAndFalseStates() {
        val itemsNull = HaSetupWizard.checklist(
            urlIsDefault = true,
            hasToken = false,
            lastTestOk = null,
            buttonCount = 0,
        )
        assertEquals(
            listOf(
                HaCheckItem("url", false),
                HaCheckItem("token", false),
                HaCheckItem("connection", false),
                HaCheckItem("buttons", false),
            ),
            itemsNull,
        )

        val itemsFalse = HaSetupWizard.checklist(
            urlIsDefault = false,
            hasToken = true,
            lastTestOk = false,
            buttonCount = 0,
        )
        assertEquals(
            listOf(
                HaCheckItem("url", true),
                HaCheckItem("token", true),
                HaCheckItem("connection", false),
                HaCheckItem("buttons", false),
            ),
            itemsFalse,
        )
    }

    // ---- Goal B: HaApi.entityStateUrl & HaApi.parseEntity ----

    @Test fun entityStateUrlHandlesBaseWithAndWithoutTrailingSlash() {
        assertEquals(
            "http://homeassistant.local:8123/api/states/light.living_room",
            HaApi.entityStateUrl("http://homeassistant.local:8123", "light.living_room"),
        )
        assertEquals(
            "https://ha.example.com/api/states/switch.fan",
            HaApi.entityStateUrl("https://ha.example.com///", "switch.fan"),
        )
    }

    @Test fun parseEntityParsesCompleteEntityJson() {
        val json = """
            {
              "entity_id": "sensor.living_room_temp",
              "state": "24.5",
              "last_changed": "2026-01-02T03:04:05+00:00",
              "attributes": {
                "friendly_name": "Living Room Temp",
                "unit_of_measurement": "°C",
                "device_class": "temperature"
              }
            }
        """.trimIndent()
        val e = HaApi.parseEntity(json)
        assertNotNull(e)
        assertEquals("sensor.living_room_temp", e!!.entityId)
        assertEquals("24.5", e.state)
        assertEquals("Living Room Temp", e.name)
        assertEquals("°C", e.unit)
        assertEquals("temperature", e.deviceClass)
        assertEquals(HaApi.parseIsoMillis("2026-01-02T03:04:05+00:00"), e.lastChangedMillis)
    }

    @Test fun parseEntityFallsBackWhenOptionalFieldsMissing() {
        val json = """{"entity_id": "light.desk_lamp", "state": "on"}"""
        val e = HaApi.parseEntity(json)
        assertNotNull(e)
        assertEquals("light.desk_lamp", e!!.entityId)
        assertEquals("on", e.state)
        assertEquals("desk_lamp", e.name)
        assertEquals("", e.unit)
        assertEquals("", e.deviceClass)
        assertNull(e.lastChangedMillis)
    }

    @Test fun parseEntityReturnsNullForInvalidJsonOrNonObject() {
        assertNull(HaApi.parseEntity(""))
        assertNull(HaApi.parseEntity("not json"))
        assertNull(HaApi.parseEntity("[{\"entity_id\":\"light.a\",\"state\":\"on\"}]"))
    }

    @Test fun parseEntityReturnsNullWhenEntityIdMissingOrBlank() {
        assertNull(HaApi.parseEntity("""{"state":"on"}"""))
        assertNull(HaApi.parseEntity("""{"entity_id":"","state":"on"}"""))
        assertNull(HaApi.parseEntity("""{"entity_id":"   ","state":"on"}"""))
    }

    // ---- Goal B: HaButtonDetails.entityIdsFor & copyText ----

    @Test fun entityIdsForSingleEntity() {
        val btn = HaButton(label = "Lamp", entityId = "light.lamp")
        assertEquals(listOf("light.lamp"), HaButtonDetails.entityIdsFor(btn))
    }

    @Test fun entityIdsForIncludesDistinctStateEntity() {
        val btn = HaButton(label = "Movie", entityId = "script.movie_mode", stateEntity = "switch.tv")
        assertEquals(listOf("script.movie_mode", "switch.tv"), HaButtonDetails.entityIdsFor(btn))
    }

    @Test fun entityIdsForDeduplicatesAndSkipsBlank() {
        val dup = HaButton(label = "Lamp", entityId = "light.lamp", stateEntity = "light.lamp")
        assertEquals(listOf("light.lamp"), HaButtonDetails.entityIdsFor(dup))

        val blankState = HaButton(label = "Lamp", entityId = " light.lamp ", stateEntity = "   ")
        assertEquals(listOf("light.lamp"), HaButtonDetails.entityIdsFor(blankState))

        val blankPrimary = HaButton(label = "Broken", entityId = "  ", stateEntity = "switch.tv")
        assertEquals(listOf("switch.tv"), HaButtonDetails.entityIdsFor(blankPrimary))
    }

    @Test fun copyTextJoinsEntityIdsWithNewline() {
        val single = HaButton(label = "Lamp", entityId = "light.lamp")
        assertEquals("light.lamp", HaButtonDetails.copyText(single))

        val pair = HaButton(label = "Movie", entityId = "script.movie_mode", stateEntity = "switch.tv")
        assertEquals("script.movie_mode\nswitch.tv", HaButtonDetails.copyText(pair))

        val dup = HaButton(label = "Lamp", entityId = "light.lamp", stateEntity = "light.lamp")
        assertEquals("light.lamp", HaButtonDetails.copyText(dup))
    }
}
