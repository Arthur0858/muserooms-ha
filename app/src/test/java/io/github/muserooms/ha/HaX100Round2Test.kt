package io.github.muserooms.ha

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class HaX100Round2Test {

    // ---- Editor basics: dirty, undo ----

    @Test fun initialStateIsNotDirtyAndCannotUndo() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        assertFalse(editor.dirty)
        assertFalse(editor.canUndo)
        assertFalse(editor.undo())
    }

    @Test fun addButtonAppendsNormalizedButtonAndMarksDirty() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        val ok = editor.addButton(
            HaButton(
                label = "  Living Lamp  ",
                entityId = " light.living ",
                action = " TOGGLE ",
                spoken = " Lamp toggled ",
                spokenOff = " Lamp off ",
                stateEntity = " light.living ",
            ),
        )
        assertTrue(ok)
        assertTrue(editor.dirty)
        assertTrue(editor.canUndo)
        assertEquals(1, editor.config.buttons.size)
        val b = editor.config.buttons[0]
        assertEquals("Living Lamp", b.label)
        assertEquals("light.living", b.entityId)
        assertEquals("toggle", b.action)
        assertEquals("Lamp toggled", b.spoken)
        assertEquals("Lamp off", b.spokenOff)
        assertEquals("light.living", b.stateEntity)
    }

    @Test fun addButtonRejectsDuplicateEntityAndAction() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(buttons = listOf(HaButton("Lamp", "light.living", "toggle"))),
        )
        assertFalse(editor.addButton(HaButton("Lamp 2", "light.living", "toggle")))
        assertFalse(editor.addButton(HaButton("Lamp 3", "LIGHT.LIVING", "TOGGLE")))
        assertEquals(1, editor.config.buttons.size)
        assertFalse(editor.dirty)
    }

    @Test fun addButtonAllowsSameEntityWithDifferentAction() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(buttons = listOf(HaButton("Open Curtain", "cover.curtain", "open"))),
        )
        assertTrue(editor.addButton(HaButton("Close Curtain", "cover.curtain", "close")))
        assertEquals(2, editor.config.buttons.size)
    }

    @Test fun addButtonRejectsBlankLabelInvalidEntityAndInvalidAction() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        assertFalse(editor.addButton(HaButton("   ", "light.desk", "auto")))
        assertFalse(editor.addButton(HaButton("Bad", "no_dot_entity", "auto")))
        assertFalse(editor.addButton(HaButton("Bad", "light.desk", "explode")))
        assertTrue(editor.config.buttons.isEmpty())
        assertFalse(editor.dirty)
    }

    @Test fun removeButtonRemovesAndRejectsOutOfBounds() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(
                buttons = listOf(
                    HaButton("A", "light.a"),
                    HaButton("B", "light.b"),
                ),
            ),
        )
        assertFalse(editor.removeButton(-1))
        assertFalse(editor.removeButton(2))
        assertTrue(editor.removeButton(0))
        assertEquals(listOf("light.b"), editor.config.buttons.map { it.entityId })
    }

    @Test fun moveButtonReordersAndRejectsOutOfBoundsOrSameIndex() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(
                buttons = listOf(
                    HaButton("A", "light.a"),
                    HaButton("B", "light.b"),
                    HaButton("C", "light.c"),
                ),
            ),
        )
        assertFalse(editor.moveButton(-1, 0))
        assertFalse(editor.moveButton(0, 3))
        assertFalse(editor.moveButton(1, 1))
        assertFalse(editor.dirty)

        assertTrue(editor.moveButton(2, 0))
        assertEquals(listOf("light.c", "light.a", "light.b"), editor.config.buttons.map { it.entityId })
    }

    @Test fun updateButtonTrimsLabelAndUpdatesAllFields() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(buttons = listOf(HaButton("Old", "light.desk", "auto"))),
        )
        assertTrue(
            editor.updateButton(
                index = 0,
                label = "  Desk Lamp  ",
                spoken = "  On  ",
                spokenOff = "  Off  ",
                action = "turn_on",
                stateEntity = "  switch.desk_plug  ",
            ),
        )
        val b = editor.config.buttons[0]
        assertEquals("Desk Lamp", b.label)
        assertEquals("On", b.spoken)
        assertEquals("Off", b.spokenOff)
        assertEquals("turn_on", b.action)
        assertEquals("switch.desk_plug", b.stateEntity)
    }

    @Test fun updateButtonRejectsBlankLabelInvalidActionOutOfBoundsAndDuplicate() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(
                buttons = listOf(
                    HaButton("Open", "cover.c", "open"),
                    HaButton("Close", "cover.c", "close"),
                ),
            ),
        )
        assertFalse(editor.updateButton(-1, "X", "", "", "open", ""))
        assertFalse(editor.updateButton(5, "X", "", "", "open", ""))
        assertFalse(editor.updateButton(0, "   ", "", "", "open", ""))
        assertFalse(editor.updateButton(0, "Open", "", "", "invalid_act", ""))
        assertFalse(editor.updateButton(0, "Open", "", "", "close", ""))
        assertFalse(editor.dirty)
    }

    // ---- Appliances ----

    @Test fun addApplianceAndRejectsDuplicateOrInvalid() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        assertFalse(editor.addAppliance(HaAppliance("invalid", "Washer")))
        assertFalse(editor.addAppliance(HaAppliance("sensor.washer", "   ")))
        assertTrue(editor.addAppliance(HaAppliance("sensor.washer", "  Washer  ", hideWhenIdle = true)))
        assertFalse(editor.addAppliance(HaAppliance("SENSOR.WASHER", "Washer 2")))
        assertEquals(1, editor.config.appliances.size)
        assertEquals("Washer", editor.config.appliances[0].label)
        assertTrue(editor.config.appliances[0].hideWhenIdle)
    }

    @Test fun removeAndMoveApplianceAndRejectsOutOfBounds() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(
                appliances = listOf(
                    HaAppliance("sensor.washer_status", "Washer"),
                    HaAppliance("sensor.dryer_status", "Dryer"),
                ),
            ),
        )
        assertFalse(editor.moveAppliance(0, 5))
        assertFalse(editor.moveAppliance(1, 1))
        assertTrue(editor.moveAppliance(0, 1))
        assertEquals(listOf("Dryer", "Washer"), editor.config.appliances.map { it.label })

        assertFalse(editor.removeAppliance(9))
        assertTrue(editor.removeAppliance(0))
        assertEquals(listOf("Washer"), editor.config.appliances.map { it.label })
    }

    @Test fun updateApplianceUpdatesLabelAndHideWhenIdleAndRejectsBlank() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(appliances = listOf(HaAppliance("sensor.washer_status", "Washer", false))),
        )
        assertFalse(editor.updateAppliance(-1, "New", true))
        assertFalse(editor.updateAppliance(0, "   ", true))
        assertTrue(editor.updateAppliance(0, "  Laundry  ", true))
        assertEquals("Laundry", editor.config.appliances[0].label)
        assertTrue(editor.config.appliances[0].hideWhenIdle)
    }

    // ---- Undo stack ----

    @Test fun undoRestoresPreviousStatesAndClearsDirtyWhenBackToInitial() {
        val initial = HaDashboardConfig(buttons = listOf(HaButton("A", "light.a")))
        val editor = HaDashboardEditor(initial)
        assertTrue(editor.addButton(HaButton("B", "light.b")))
        assertTrue(editor.moveButton(0, 1))
        assertTrue(editor.dirty)

        assertTrue(editor.undo())
        assertEquals(listOf("light.a", "light.b"), editor.config.buttons.map { it.entityId })
        assertTrue(editor.dirty)

        assertTrue(editor.undo())
        assertEquals(initial, editor.config)
        assertFalse(editor.dirty)
        assertFalse(editor.canUndo)
    }

    @Test fun undoHistoryCapsAtTwentySteps() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        for (i in 1..25) {
            assertTrue(editor.addButton(HaButton("Btn $i", "light.b$i")))
        }
        assertEquals(25, editor.config.buttons.size)

        var steps = 0
        while (editor.undo()) {
            steps++
        }
        assertEquals(HaDashboardEditor.MAX_UNDO_STEPS, steps)
        assertEquals(5, editor.config.buttons.size)
        assertFalse(editor.canUndo)
    }

    // ---- Rooms ----

    @Test fun setRoomAliasAddsUpdatesAndDeletesOnBlank() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        assertFalse(editor.setRoomAlias("   ", "Living"))
        assertFalse(editor.setRoomAlias("living", "   "))

        assertTrue(editor.setRoomAlias("Living Room", "  客廳  "))
        assertEquals("客廳", editor.config.roomAliases["living room"])

        assertTrue(editor.setRoomAlias("living room", "大客廳"))
        assertEquals("大客廳", editor.config.roomAliases["living room"])

        assertTrue(editor.setRoomAlias("LIVING ROOM", "   "))
        assertTrue(editor.config.roomAliases.isEmpty())
        assertFalse(editor.dirty)
    }

    @Test fun moveRoomReordersRoomOrderAndRejectsOutOfBounds() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(roomOrder = listOf("Living", "Bedroom", "Study")),
        )
        assertFalse(editor.moveRoom(-1, 0))
        assertFalse(editor.moveRoom(0, 3))
        assertFalse(editor.moveRoom(1, 1))
        assertTrue(editor.moveRoom(2, 0))
        assertEquals(listOf("Study", "Living", "Bedroom"), editor.config.roomOrder)
    }

    @Test fun setRoomOrderDeduplicatesAndIsUndoable() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        assertTrue(editor.setRoomOrder(listOf("Living", "living", " ", "Bedroom")))
        assertEquals(listOf("Living", "Bedroom"), editor.config.roomOrder)
        assertTrue(editor.undo())
        assertTrue(editor.config.roomOrder.isEmpty())
    }

    @Test fun roomsFromMergesRoomOrderFirstAndDeduplicatesCaseInsensitively() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(roomOrder = listOf("Bedroom", "Living Room")),
        )
        val states = listOf(
            HaEntity("sensor.living_temp", "24.5", "living room Temperature", "°C", "temperature"),
            HaEntity("sensor.kitchen_hum", "55", "Kitchen Humidity", "%", "humidity"),
            HaEntity("sensor.bedroom_temp", "22.0", "Bedroom Temp", "°C", "temperature"),
        )
        assertEquals(listOf("Bedroom", "Living Room", "Kitchen"), editor.roomsFrom(states))
    }

    @Test fun roomsFromStripsChineseAndEnglishClimateSuffixesAndSkipsExcluded() {
        val editor = HaDashboardEditor(HaDashboardConfig.EMPTY)
        val states = listOf(
            HaEntity("sensor.lr_temp", "25.0", "客廳溫度", "°C", "temperature"),
            HaEntity("sensor.lr_hum", "60", "客廳濕度", "%", "humidity"),
            HaEntity("sensor.study_temp", "23.1", "書房 温度", "°C", "temperature"),
            HaEntity("sensor.cpu_temp", "50.0", "CPU Temperature", "°C", "temperature"),
        )
        assertEquals(listOf("客廳", "書房"), editor.roomsFrom(states))
    }

    @Test fun roomsFromRespectsClimateSensorsWhitelist() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(climateSensors = listOf("sensor.balcony_temp")),
        )
        val states = listOf(
            HaEntity("sensor.living_temp", "24.0", "Living Temperature", "°C", "temperature"),
            HaEntity("sensor.balcony_temp", "unavailable", "Balcony Temperature", "°C", "temperature"),
        )
        assertEquals(listOf("Balcony"), editor.roomsFrom(states))
    }

    // ---- Validation ----

    @Test fun validateReturnsEmptyForValidConfig() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(
                buttons = listOf(
                    HaButton("Lamp", "light.living", "toggle"),
                    HaButton("Movie", "scene.movie", "auto", stateEntity = "media_player.tv"),
                ),
                appliances = listOf(HaAppliance("sensor.washer_status", "Washer")),
            ),
        )
        assertTrue(editor.validate().isEmpty())
    }

    @Test fun validateReportsDuplicateButton() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(
                buttons = listOf(
                    HaButton("Lamp 1", "light.living", "toggle"),
                    HaButton("Lamp 2", "light.living", "toggle"),
                ),
            ),
        )
        assertTrue(HaDashboardEditor.ERR_DUPLICATE_BUTTON in editor.validate())
    }

    @Test fun validateReportsEmptyLabel() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(buttons = listOf(HaButton("   ", "light.living", "toggle"))),
        )
        assertTrue(HaDashboardEditor.ERR_EMPTY_LABEL in editor.validate())
    }

    @Test fun validateReportsUnknownEntityDomain() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(buttons = listOf(HaButton("Temp", "sensor.living_temp", "auto"))),
        )
        assertTrue(HaDashboardEditor.ERR_UNKNOWN_ENTITY_DOMAIN in editor.validate())
    }

    @Test fun validateReportsInvalidActionForDomain() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(buttons = listOf(HaButton("Lamp", "light.living", "lock"))),
        )
        assertTrue(HaDashboardEditor.ERR_INVALID_ACTION in editor.validate())
    }

    @Test fun validateReportsInvalidEntityIdAndDuplicateAppliance() {
        val editor = HaDashboardEditor(
            HaDashboardConfig(
                buttons = listOf(HaButton("Bad", "nodot", "auto")),
                appliances = listOf(
                    HaAppliance("sensor.w", "W1"),
                    HaAppliance("sensor.w", "W2"),
                ),
            ),
        )
        val issues = editor.validate()
        assertTrue(HaDashboardEditor.ERR_INVALID_ENTITY_ID in issues)
        assertTrue(HaDashboardEditor.ERR_DUPLICATE_APPLIANCE in issues)
    }

    // ---- Serialization (toJson) ----

    @Test fun toJsonPreservesUnknownFieldsAndStripsSecrets() {
        val existingRaw = """
            {
              "custom_note": "keep-me",
              "nested_extra": { "flag": true },
              "access_token": "should_be_stripped",
              "buttons": []
            }
        """.trimIndent()
        val editor = HaDashboardEditor(HaDashboardConfig.parse(existingRaw))
        assertTrue(editor.addButton(HaButton("Lamp", "light.living", "toggle")))

        val jsonText = editor.toJson(existingRaw)
        val obj = JSONObject(jsonText)
        assertEquals("keep-me", obj.getString("custom_note"))
        assertTrue(obj.getJSONObject("nested_extra").getBoolean("flag"))
        assertFalse(obj.has("access_token"))
        assertEquals(1, obj.getJSONArray("buttons").length())
    }

    @Test fun toJsonRoundTripsThroughDashboardConfigParse() {
        val initial = HaDashboardConfig(
            buttons = listOf(
                HaButton("Lamp", "light.living", "toggle", "Lamp on", "Lamp off", "light.living"),
                HaButton("Front Lock", "lock.front", "auto", confirm = true),
            ),
            appliances = listOf(HaAppliance("sensor.washer_status", "Washer", hideWhenIdle = true)),
            roomOrder = listOf("Living", "Bedroom"),
            roomAliases = mapOf("living" to "客廳"),
            realtime = "off",
            offlineCache = false,
        )
        val editor = HaDashboardEditor(initial)
        val json = editor.toJson(null)
        val parsed = HaDashboardConfig.parse(json)

        assertEquals(initial.buttons, parsed.buttons)
        assertEquals(initial.appliances, parsed.appliances)
        assertEquals(initial.roomOrder, parsed.roomOrder)
        assertEquals(initial.roomAliases, parsed.roomAliases)
        assertEquals(initial.realtime, parsed.realtime)
        assertEquals(initial.offlineCache, parsed.offlineCache)
    }

    // ---- Live preview & appliance candidates ----

    @Test fun previewLinesFormatsStatesLabelsStateEntityAndMissingFallback() {
        val cfg = HaDashboardConfig(
            buttons = listOf(
                HaButton("Lamp", "light.living"),
                HaButton("Movie", "scene.movie", stateEntity = "media_player.tv"),
                HaButton("Missing", "switch.ghost"),
            ),
            stateLabels = mapOf("on" to "開啟", "playing" to "播放中"),
        )
        val editor = HaDashboardEditor(cfg)
        val states = mapOf(
            "light.living" to HaEntity("light.living", "on", "Lamp", "", ""),
            "media_player.tv" to HaEntity("media_player.tv", "playing", "TV", "", ""),
        )
        assertEquals(
            listOf("Lamp — 開啟", "Movie — 播放中", "Missing — —"),
            editor.previewLines(states),
        )
    }

    @Test fun applianceCandidatesFiltersStatusSensorsAndExcludesConfigured() {
        val states = listOf(
            HaEntity("sensor.washer_status", "idle", "Washer Status", "", ""),
            HaEntity("sensor.dryer_state", "off", "烘衣機狀態", "", ""),
            HaEntity("sensor.living_temp", "24", "Living Temperature", "°C", "temperature"),
            HaEntity("light.status_led", "on", "Status LED", "", ""),
            HaEntity("sensor.already_status", "idle", "Already Status", "", ""),
        )
        val current = listOf(HaAppliance("sensor.already_status", "Already"))
        val candidates = HaDashboardEditor.applianceCandidates(states, current)
        assertEquals(
            listOf("sensor.washer_status", "sensor.dryer_state"),
            candidates.map { it.entityId },
        )
    }

    // ---- HaRealtimeStatus & HaSetupWizard realtime check ----

    @Test fun realtimeStatusDescribeOffChineseAndEnglish() {
        assertEquals(
            "即時推送：已關閉（輪詢）",
            HaRealtimeStatus.describe("off", connected = false, lastEventAtMs = 0L, nowMs = 1000L, chinese = true),
        )
        assertEquals(
            "即時推送：已關閉（輪詢）",
            HaRealtimeStatus.describe("OFF", connected = true, lastEventAtMs = 5000L, nowMs = 10000L, chinese = true),
        )
        assertEquals(
            "Realtime push: off (polling)",
            HaRealtimeStatus.describe("off", connected = false, lastEventAtMs = 0L, nowMs = 1000L, chinese = false),
        )
    }

    @Test fun realtimeStatusDescribeConnectedWithAndWithoutEventTime() {
        val eventMs = 1_700_000_000_000L
        val local = Instant.ofEpochMilli(eventMs).atZone(ZoneId.systemDefault()).toLocalTime()
        val expectedHm = String.format(Locale.US, "%02d:%02d", local.hour, local.minute)

        val zhWithTime = HaRealtimeStatus.describe("auto", connected = true, lastEventAtMs = eventMs, nowMs = eventMs + 1000L, chinese = true)
        assertTrue(zhWithTime.contains("已連線"))
        assertTrue(zhWithTime.contains(expectedHm))

        val enWithTime = HaRealtimeStatus.describe("auto", connected = true, lastEventAtMs = eventMs, nowMs = eventMs + 1000L, chinese = false)
        assertTrue(enWithTime.contains("connected"))
        assertTrue(enWithTime.contains(expectedHm))

        val zhNoTime = HaRealtimeStatus.describe("auto", connected = true, lastEventAtMs = 0L, nowMs = eventMs, chinese = true)
        assertTrue(zhNoTime.contains("已連線"))
        assertFalse(zhNoTime.contains(":"))

        val enNoTime = HaRealtimeStatus.describe("auto", connected = true, lastEventAtMs = 0L, nowMs = eventMs, chinese = false)
        assertTrue(enNoTime.contains("connected"))
        assertTrue(enNoTime.contains("no events"))
    }

    @Test fun realtimeStatusDescribeDisconnectedWithAndWithoutEventTime() {
        val eventMs = 1_700_000_000_000L
        val local = Instant.ofEpochMilli(eventMs).atZone(ZoneId.systemDefault()).toLocalTime()
        val expectedHm = String.format(Locale.US, "%02d:%02d", local.hour, local.minute)

        val zhDisconnected = HaRealtimeStatus.describe("auto", connected = false, lastEventAtMs = 0L, nowMs = eventMs, chinese = true)
        assertEquals("即時推送：未連線", zhDisconnected)

        val enDisconnected = HaRealtimeStatus.describe("auto", connected = false, lastEventAtMs = 0L, nowMs = eventMs, chinese = false)
        assertEquals("Realtime push: disconnected", enDisconnected)

        val zhWithTime = HaRealtimeStatus.describe("auto", connected = false, lastEventAtMs = eventMs, nowMs = eventMs + 60_000L, chinese = true)
        assertTrue(zhWithTime.contains("未連線"))
        assertTrue(zhWithTime.contains(expectedHm))

        val enWithTime = HaRealtimeStatus.describe("auto", connected = false, lastEventAtMs = eventMs, nowMs = eventMs + 60_000L, chinese = false)
        assertTrue(enWithTime.contains("disconnected"))
        assertTrue(enWithTime.contains(expectedHm))
    }

    @Test fun setupWizardChecklistIncludesRealtimeItem() {
        val connectedItems = HaSetupWizard.checklist(
            urlIsDefault = false,
            hasToken = true,
            lastTestOk = true,
            buttonCount = 2,
            realtimeMode = "auto",
            realtimeConnected = true,
        )
        assertEquals(listOf("url", "token", "connection", "buttons", "realtime"), connectedItems.map { it.key })
        assertTrue(connectedItems.last().ok)

        val disconnectedItems = HaSetupWizard.checklist(
            urlIsDefault = false,
            hasToken = true,
            lastTestOk = true,
            buttonCount = 2,
            realtimeMode = "auto",
            realtimeConnected = false,
        )
        assertFalse(disconnectedItems.last().ok)

        val offItems = HaSetupWizard.checklist(
            urlIsDefault = false,
            hasToken = true,
            lastTestOk = true,
            buttonCount = 2,
            realtimeMode = "off",
            realtimeConnected = false,
        )
        assertTrue(offItems.last().ok)
    }
}
