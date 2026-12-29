package io.github.muserooms.ha

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class HaX100Round1Test {

    // ---- HaWsCodec: wsUrl & endpoint ----

    @Test fun wsUrlConvertsHttpAndHttps() {
        assertEquals("ws://192.168.1.10:8123/api/websocket", HaWsCodec.wsUrl("http://192.168.1.10:8123"))
        assertEquals("ws://ha.local:8123/api/websocket", HaWsCodec.wsUrl("http://ha.local:8123///"))
        assertEquals("wss://ha.example.com/api/websocket", HaWsCodec.wsUrl("https://ha.example.com/"))
        assertEquals("wss://ha.example.com/sub/api/websocket", HaWsCodec.wsUrl("HTTPS://ha.example.com/sub/"))
    }

    @Test fun wsUrlRejectsInvalidSchemesAndEmptyHosts() {
        assertNull(HaWsCodec.wsUrl(""))
        assertNull(HaWsCodec.wsUrl("   "))
        assertNull(HaWsCodec.wsUrl("ws://ha.local:8123"))
        assertNull(HaWsCodec.wsUrl("ftp://ha.local"))
        assertNull(HaWsCodec.wsUrl("http://"))
        assertNull(HaWsCodec.wsUrl("https:///"))
    }

    @Test fun endpointParsesDefaultAndCustomPorts() {
        val ep1 = HaWsCodec.endpoint("ws://homeassistant.local/api/websocket")
        assertEquals(HaWsEndpoint(false, "homeassistant.local", 80, "/api/websocket"), ep1)

        val ep2 = HaWsCodec.endpoint("wss://ha.example.com/api/websocket")
        assertEquals(HaWsEndpoint(true, "ha.example.com", 443, "/api/websocket"), ep2)

        val ep3 = HaWsCodec.endpoint("ws://192.168.1.25:8123/api/websocket")
        assertEquals(HaWsEndpoint(false, "192.168.1.25", 8123, "/api/websocket"), ep3)

        val ep4 = HaWsCodec.endpoint("wss://10.0.0.5:8443/ha/api/websocket?v=1")
        assertEquals(HaWsEndpoint(true, "10.0.0.5", 8443, "/ha/api/websocket?v=1"), ep4)
    }

    @Test fun endpointRejectsBadUrls() {
        assertNull(HaWsCodec.endpoint(""))
        assertNull(HaWsCodec.endpoint("http://ha.local:8123/api/websocket"))
        assertNull(HaWsCodec.endpoint("ws:///api/websocket"))
        assertNull(HaWsCodec.endpoint("ws://ha.local:99999/api/websocket"))
        assertNull(HaWsCodec.endpoint("ws://ha.local:0/api/websocket"))
        assertNull(HaWsCodec.endpoint("not a url at all"))
    }

    // ---- HaWsCodec: handshake ----

    @Test fun handshakeRequestOmitsDefaultPortAndIncludesCustomPort() {
        val key = "dGhlIHNhbXBsZSBub25jZQ=="
        val reqDefault = HaWsCodec.handshakeRequest(HaWsEndpoint(true, "ha.example.com", 443, "/api/websocket"), key)
        assertTrue(reqDefault.startsWith("GET /api/websocket HTTP/1.1\r\n"))
        assertTrue(reqDefault.contains("Host: ha.example.com\r\n"))
        assertTrue(reqDefault.contains("Upgrade: websocket\r\n"))
        assertTrue(reqDefault.contains("Connection: Upgrade\r\n"))
        assertTrue(reqDefault.contains("Sec-WebSocket-Key: $key\r\n"))
        assertTrue(reqDefault.contains("Sec-WebSocket-Version: 13\r\n"))
        assertTrue(reqDefault.endsWith("\r\n\r\n"))

        val reqCustom = HaWsCodec.handshakeRequest(HaWsEndpoint(false, "192.168.1.10", 8123, "/api/websocket"), key)
        assertTrue(reqCustom.contains("Host: 192.168.1.10:8123\r\n"))
    }

    @Test fun acceptKeyMatchesRfc6455Example() {
        assertEquals(
            "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=",
            HaWsCodec.acceptKey("dGhlIHNhbXBsZSBub25jZQ=="),
        )
    }

    @Test fun validateHandshakeAcceptsValidAndRejectsInvalid() {
        val key = "dGhlIHNhbXBsZSBub25jZQ=="
        val accept = "s3pPLMBiTxaQ9kYGzzhZRbK+xOo="

        assertTrue(
            HaWsCodec.validateHandshake(
                "HTTP/1.1 101 Switching Protocols",
                mapOf("upgrade" to "WebSocket", "sec-websocket-accept" to accept),
                key,
            ),
        )
        assertFalse(
            HaWsCodec.validateHandshake(
                "HTTP/1.1 200 OK",
                mapOf("Upgrade" to "websocket", "Sec-WebSocket-Accept" to accept),
                key,
            ),
        )
        assertFalse(
            HaWsCodec.validateHandshake(
                "HTTP/1.1 101 Switching Protocols",
                mapOf("Upgrade" to "websocket", "Sec-WebSocket-Accept" to "wrong=="),
                key,
            ),
        )
        assertFalse(
            HaWsCodec.validateHandshake(
                "HTTP/1.1 101 Switching Protocols",
                mapOf("Upgrade" to "h2c", "Sec-WebSocket-Accept" to accept),
                key,
            ),
        )
    }

    // ---- HaWsCodec: encode / decode ----

    @Test fun encodeDecodeRoundTripShort125BytesWithMasking() {
        val payload = ByteArray(125) { (it * 3).toByte() }
        val mask = byteArrayOf(0x12, 0x34, 0x56, 0x78)
        val encoded = HaWsCodec.encode(HaWsFrame.OP_BINARY, payload, mask)

        // 2-byte header + 4-byte mask + 125 payload
        assertEquals(2 + 4 + 125, encoded.size)
        // Verify MASK bit set and payload actually masked on wire
        assertEquals(0x80 or 125, encoded[1].toInt() and 0xFF)
        assertNotEquals(payload[0], encoded[6])

        val decoded = HaWsCodec.decode(encoded, 0, encoded.size)
        assertNotNull(decoded)
        assertEquals(encoded.size, decoded!!.second)
        assertEquals(HaWsFrame(true, HaWsFrame.OP_BINARY, payload), decoded.first)
    }

    @Test fun encodeDecodeRoundTripMedium126Bytes() {
        val payload = ByteArray(126) { (it and 0xFF).toByte() }
        val mask = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        val encoded = HaWsCodec.encode(HaWsFrame.OP_TEXT, payload, mask)

        // 2 + 2 (16-bit len) + 4 (mask) + 126
        assertEquals(4 + 4 + 126, encoded.size)
        assertEquals(0x80 or 126, encoded[1].toInt() and 0xFF)

        val decoded = HaWsCodec.decode(encoded, 0, encoded.size)
        assertNotNull(decoded)
        assertEquals(encoded.size, decoded!!.second)
        assertArrayEquals(payload, decoded.first.payload)
    }

    @Test fun encodeDecodeRoundTripLarge65536Bytes() {
        val payload = ByteArray(65536) { ((it * 7) and 0xFF).toByte() }
        val mask = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte())
        val encoded = HaWsCodec.encode(HaWsFrame.OP_BINARY, payload, mask)

        // 2 + 8 (64-bit len) + 4 (mask) + 65536
        assertEquals(10 + 4 + 65536, encoded.size)
        assertEquals(0x80 or 127, encoded[1].toInt() and 0xFF)

        val decoded = HaWsCodec.decode(encoded, 0, encoded.size)
        assertNotNull(decoded)
        assertEquals(encoded.size, decoded!!.second)
        assertArrayEquals(payload, decoded.first.payload)
    }

    @Test fun encodeTextRoundTripsUtf8() {
        val mask = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        val text = """{"type":"ping","label":"客廳溫度 24.5°C"}"""
        val encoded = HaWsCodec.encodeText(text, mask)
        val decoded = HaWsCodec.decode(encoded, 0, encoded.size)
        assertNotNull(decoded)
        assertEquals(HaWsFrame.OP_TEXT, decoded!!.first.opcode)
        assertEquals(text, String(decoded.first.payload, Charsets.UTF_8))
    }

    @Test fun decodeReturnsNullForIncompleteFrames() {
        val mask = byteArrayOf(1, 2, 3, 4)
        val full = HaWsCodec.encodeText("hello world", mask)
        assertNull(HaWsCodec.decode(full, 0, 0))
        assertNull(HaWsCodec.decode(full, 0, 1))
        assertNull(HaWsCodec.decode(full, 0, 5))
        assertNull(HaWsCodec.decode(full, 0, full.size - 1))
    }

    @Test fun decodeThrowsWhenPayloadExceeds16Mb() {
        // Unmasked frame with 64-bit length = 16 MB + 1
        val tooBig = (HaWsCodec.MAX_PAYLOAD_BYTES + 1).toLong()
        val header = ByteArray(10)
        header[0] = 0x81.toByte()
        header[1] = 127.toByte()
        for (i in 0 until 8) {
            header[2 + i] = ((tooBig ushr (56 - i * 8)) and 0xFFL).toByte()
        }
        try {
            HaWsCodec.decode(header, 0, header.size)
            fail("Expected IllegalStateException for payload > 16 MB")
        } catch (_: IllegalStateException) {
            // expected
        }
    }

    @Test fun frameEqualsAndHashCodeComparePayloadContents() {
        val f1 = HaWsFrame(true, HaWsFrame.OP_TEXT, byteArrayOf(1, 2, 3))
        val f2 = HaWsFrame(true, HaWsFrame.OP_TEXT, byteArrayOf(1, 2, 3))
        val f3 = HaWsFrame(true, HaWsFrame.OP_TEXT, byteArrayOf(1, 2, 4))
        assertEquals(f1, f2)
        assertEquals(f1.hashCode(), f2.hashCode())
        assertNotEquals(f1, f3)
    }

    @Test fun decodeUnmaskedServerFrameWithNonZeroOffset() {
        val msg = "ok".toByteArray(Charsets.UTF_8)
        val buf = byteArrayOf(0x00, 0x00, 0x81.toByte(), msg.size.toByte(), msg[0], msg[1], 0x7F)
        val decoded = HaWsCodec.decode(buf, 2, 4)
        assertNotNull(decoded)
        assertEquals(4, decoded!!.second)
        assertEquals(HaWsFrame(true, HaWsFrame.OP_TEXT, msg), decoded.first)
    }

    @Test fun encodeRejectsNon4ByteMask() {
        try {
            HaWsCodec.encode(HaWsFrame.OP_TEXT, byteArrayOf(1, 2), byteArrayOf(1, 2, 3))
            fail("Expected IllegalArgumentException for 3-byte mask")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test fun wsClientBadUrlClosesImmediatelyAndStopIsIdempotent() {
        val reasons = CopyOnWriteArrayList<String>()
        val latch = CountDownLatch(1)
        val client = HaWsClient(
            wsUrl = "not-a-ws-url",
            token = "tok",
            listener = object : HaWsClient.Listener {
                override fun onConnected() = fail("Should not connect on bad URL")
                override fun onEvent(entity: HaEntity?, entityId: String) = fail("Should not emit events")
                override fun onClosed(reason: String) {
                    reasons += reason
                    latch.countDown()
                }
            },
        )
        client.start()
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(HaApi.MSG_BAD_URL), reasons)
        client.stop()
        client.stop()
        assertEquals(1, reasons.size)
    }

    // ---- HaWsMessageAssembler ----

    @Test fun assemblerReassemblesFragmentedUtf8Text() {
        val assembler = HaWsMessageAssembler()
        val fullBytes = "Hello 客廳燈!".toByteArray(Charsets.UTF_8)
        val part1 = fullBytes.copyOfRange(0, 7) // splits mid-UTF-8 character
        val part2 = fullBytes.copyOfRange(7, 11)
        val part3 = fullBytes.copyOfRange(11, fullBytes.size)

        assertNull(assembler.accept(HaWsFrame(false, HaWsFrame.OP_TEXT, part1)))
        assertNull(assembler.accept(HaWsFrame(false, HaWsFrame.OP_CONT, part2)))
        assertEquals("Hello 客廳燈!", assembler.accept(HaWsFrame(true, HaWsFrame.OP_CONT, part3)))
    }

    @Test fun assemblerHandlesSingleFrameAndIgnoresOrphanCont() {
        val assembler = HaWsMessageAssembler()
        assertNull(assembler.accept(HaWsFrame(true, HaWsFrame.OP_CONT, "orphan".toByteArray())))
        assertEquals("single", assembler.accept(HaWsFrame(true, HaWsFrame.OP_TEXT, "single".toByteArray())))
    }

    // ---- HaWsProtocol ----

    @Test fun protocolBuildersProduceExpectedJson() {
        val auth = JSONObject(HaWsProtocol.authMessage("secret_tok"))
        assertEquals("auth", auth.getString("type"))
        assertEquals("secret_tok", auth.getString("access_token"))

        val sub = JSONObject(HaWsProtocol.subscribeMessage(1))
        assertEquals(1, sub.getInt("id"))
        assertEquals("subscribe_events", sub.getString("type"))
        assertEquals("state_changed", sub.getString("event_type"))

        val ping = JSONObject(HaWsProtocol.pingMessage(7))
        assertEquals(7, ping.getInt("id"))
        assertEquals("ping", ping.getString("type"))
    }

    @Test fun protocolParseAuthAndControlMessages() {
        assertEquals(HaWsMessage.AuthRequired, HaWsProtocol.parse("""{"type":"auth_required","ha_version":"2026.1.0"}"""))
        assertEquals(HaWsMessage.AuthOk, HaWsProtocol.parse("""{"type":"auth_ok"}"""))
        assertEquals(
            HaWsMessage.AuthInvalid("Invalid access token"),
            HaWsProtocol.parse("""{"type":"auth_invalid","message":"Invalid access token"}"""),
        )
        assertEquals(
            HaWsMessage.Result(1, true, null),
            HaWsProtocol.parse("""{"id":1,"type":"result","success":true,"result":null}"""),
        )
        assertEquals(
            HaWsMessage.Result(2, false, "Unauthorized"),
            HaWsProtocol.parse("""{"id":2,"type":"result","success":false,"error":{"code":"unauthorized","message":"Unauthorized"}}"""),
        )
        assertEquals(HaWsMessage.Pong(9), HaWsProtocol.parse("""{"id":9,"type":"pong"}"""))
    }

    @Test fun protocolParseStateChangedWithEntityAndWithNullNewState() {
        val json = """
            {
              "id": 1,
              "type": "event",
              "event": {
                "event_type": "state_changed",
                "data": {
                  "entity_id": "sensor.living_temp",
                  "new_state": {
                    "entity_id": "sensor.living_temp",
                    "state": "23.4",
                    "last_changed": "2026-01-02T03:04:05+00:00",
                    "attributes": {
                      "friendly_name": "Living Temp",
                      "unit_of_measurement": "°C",
                      "device_class": "temperature"
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val msg = HaWsProtocol.parse(json) as HaWsMessage.StateChanged
        assertEquals("sensor.living_temp", msg.entityId)
        assertNotNull(msg.newState)
        assertEquals("23.4", msg.newState!!.state)
        assertEquals("Living Temp", msg.newState.name)
        assertEquals("°C", msg.newState.unit)
        assertEquals("temperature", msg.newState.deviceClass)
        assertEquals(HaApi.parseIsoMillis("2026-01-02T03:04:05+00:00"), msg.newState.lastChangedMillis)

        val removedJson = """
            {
              "id": 1,
              "type": "event",
              "event": {
                "event_type": "state_changed",
                "data": {
                  "entity_id": "light.removed_lamp",
                  "new_state": null
                }
              }
            }
        """.trimIndent()
        val removed = HaWsProtocol.parse(removedJson) as HaWsMessage.StateChanged
        assertEquals("light.removed_lamp", removed.entityId)
        assertNull(removed.newState)
    }

    @Test fun protocolParseBadJsonAndUnknownTypes() {
        assertEquals(HaWsMessage.Other("invalid"), HaWsProtocol.parse("not json {"))
        assertEquals(HaWsMessage.Other("custom_type"), HaWsProtocol.parse("""{"type":"custom_type"}"""))
        assertEquals(
            HaWsMessage.Other("event"),
            HaWsProtocol.parse("""{"type":"event","event":{"event_type":"call_service","data":{}}}"""),
        )
    }

    // ---- HaStateCache ----

    @Test fun stateCacheSerializeDeserializeRoundTrip() {
        val entities = listOf(
            HaEntity("light.desk", "on", "Desk Lamp", "", "", 1700000000000L),
            HaEntity("sensor.temp", "24.5", "Temp", "°C", "temperature", null),
        )
        val raw = HaStateCache.serialize(entities, 1700000050000L)
        assertTrue(raw.contains("\"version\":1"))

        val parsed = HaStateCache.deserialize(raw)
        assertNotNull(parsed)
        assertEquals(1700000050000L, parsed!!.savedAtMs)
        assertEquals(entities, parsed.states)
    }

    @Test fun stateCacheRejectsBadJsonAndWrongVersion() {
        assertNull(HaStateCache.deserialize("not json"))
        assertNull(HaStateCache.deserialize("""{"version":2,"saved_at_ms":1000,"states":[]}"""))
        assertNull(HaStateCache.deserialize("""{"version":1,"states":[]}"""))
        assertNull(HaStateCache.deserialize("""{"version":1,"saved_at_ms":1000}"""))
    }

    @Test fun stateCacheSaveAndLoadFile() {
        val dir = Files.createTempDirectory("ha-cache-test").toFile()
        try {
            val file = File(dir, HaStateCache.RELATIVE_PATH)
            assertNull(HaStateCache.load(file))

            val entities = listOf(HaEntity("switch.fan", "off", "Fan", "", "", null))
            assertTrue(HaStateCache.save(file, entities, 123456789L))
            val loaded = HaStateCache.load(file)
            assertNotNull(loaded)
            assertEquals(123456789L, loaded!!.savedAtMs)
            assertEquals(entities, loaded.states)

            file.writeText("{corrupt", Charsets.UTF_8)
            assertNull(HaStateCache.load(file))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun stateCacheAgeLabelCoversAllRanges() {
        val base = 1_000_000_000L
        // Negative diff -> just now
        assertEquals("剛剛", HaStateCache.ageLabel(base, base + 5000L, chinese = true))
        assertEquals("just now", HaStateCache.ageLabel(base, base + 5000L, chinese = false))
        // < 1 min
        assertEquals("剛剛", HaStateCache.ageLabel(base + 59_999L, base, chinese = true))
        assertEquals("just now", HaStateCache.ageLabel(base + 59_999L, base, chinese = false))
        // Minutes
        assertEquals("5 分鐘前", HaStateCache.ageLabel(base + 5 * 60_000L, base, chinese = true))
        assertEquals("5 min ago", HaStateCache.ageLabel(base + 5 * 60_000L, base, chinese = false))
        // Hours
        assertEquals("3 小時前", HaStateCache.ageLabel(base + 3 * 3_600_000L, base, chinese = true))
        assertEquals("3 h ago", HaStateCache.ageLabel(base + 3 * 3_600_000L, base, chinese = false))
        // Days
        assertEquals("2 天前", HaStateCache.ageLabel(base + 2 * 86_400_000L, base, chinese = true))
        assertEquals("2 d ago", HaStateCache.ageLabel(base + 2 * 86_400_000L, base, chinese = false))
    }

    @Test fun stateCacheShouldSaveRespectsMinInterval() {
        assertTrue(HaStateCache.shouldSave(0L, 10_000L))
        assertFalse(HaStateCache.shouldSave(10_000L, 69_999L))
        assertTrue(HaStateCache.shouldSave(10_000L, 70_000L))
        assertTrue(HaStateCache.shouldSave(10_000L, 15_000L, minIntervalMs = 5_000L))
    }

    // ---- HaStateMerge & HaRealtimePolicy ----

    @Test fun stateMergeAddUpdateRemovePreservesOrderAndImmutability() {
        val a = HaEntity("light.a", "off", "A", "", "")
        val b = HaEntity("light.b", "on", "B", "", "")
        val c = HaEntity("light.c", "off", "C", "", "")
        val initial = linkedMapOf("light.a" to a, "light.b" to b)

        // Add
        val added = HaStateMerge.apply(initial, "light.c", c)
        assertEquals(listOf("light.a", "light.b", "light.c"), added.keys.toList())
        assertEquals(2, initial.size)

        // Update preserves order
        val aOn = a.copy(state = "on")
        val updated = HaStateMerge.apply(added, "light.a", aOn)
        assertEquals(listOf("light.a", "light.b", "light.c"), updated.keys.toList())
        assertEquals("on", updated["light.a"]?.state)

        // Remove
        val removed = HaStateMerge.apply(updated, "light.b", null)
        assertEquals(listOf("light.a", "light.c"), removed.keys.toList())
        assertNull(removed["light.b"])
    }

    @Test fun stateMergeIsRelevantMatchesConfiguredEntitiesAndSensors() {
        val cfg = HaDashboardConfig(
            buttons = listOf(
                HaButton("Lamp", "light.lamp"),
                HaButton("Movie", "scene.movie", stateEntity = "media_player.tv"),
            ),
            appliances = listOf(HaAppliance("binary_sensor.washer_running", "Washer")),
            climateSensors = listOf("climate.living_room"),
            batteryGuard = HaBatteryGuardConfig(
                enabled = true,
                batteryEntity = "input_number.tablet_batt",
                plugEntity = "switch.charger",
            ),
        )
        assertTrue(HaStateMerge.isRelevant("light.lamp", cfg))
        assertTrue(HaStateMerge.isRelevant("media_player.tv", cfg))
        assertTrue(HaStateMerge.isRelevant("binary_sensor.washer_running", cfg))
        assertTrue(HaStateMerge.isRelevant("climate.living_room", cfg))
        assertTrue(HaStateMerge.isRelevant("input_number.tablet_batt", cfg))
        assertTrue(HaStateMerge.isRelevant("switch.charger", cfg))
        assertTrue(HaStateMerge.isRelevant("sensor.bedroom_humidity", cfg))

        assertFalse(HaStateMerge.isRelevant("light.unconfigured", cfg))
        assertFalse(HaStateMerge.isRelevant("automation.night_routine", cfg))
        assertFalse(HaStateMerge.isRelevant("", cfg))
    }

    @Test fun realtimePolicyPollIntervalAndShouldUseRealtime() {
        assertEquals(300_000L, HaRealtimePolicy.pollIntervalMs(true, 60_000L))
        assertEquals(600_000L, HaRealtimePolicy.pollIntervalMs(true, 600_000L))
        assertEquals(60_000L, HaRealtimePolicy.pollIntervalMs(false, 60_000L))

        assertTrue(HaRealtimePolicy.shouldUseRealtime("auto", "http://192.168.1.10:8123"))
        assertTrue(HaRealtimePolicy.shouldUseRealtime("auto", "https://ha.example.com"))
        assertTrue(HaRealtimePolicy.shouldUseRealtime("unknown", "https://ha.example.com"))
        assertFalse(HaRealtimePolicy.shouldUseRealtime("off", "https://ha.example.com"))
        assertFalse(HaRealtimePolicy.shouldUseRealtime("OFF", "http://192.168.1.10:8123"))
        assertFalse(HaRealtimePolicy.shouldUseRealtime("auto", "invalid-url"))
    }

    // ---- HaDashboardConfig & HaConfigTransfer new fields ----

    @Test fun dashboardConfigDefaultsAndParsesRealtimeAndOfflineCache() {
        assertEquals("auto", HaDashboardConfig.EMPTY.realtime)
        assertTrue(HaDashboardConfig.EMPTY.offlineCache)

        val parsedOff = HaDashboardConfig.parse("""{"realtime":"off","offline_cache":false}""")
        assertEquals("off", parsedOff.realtime)
        assertFalse(parsedOff.offlineCache)

        val parsedInvalid = HaDashboardConfig.parse("""{"realtime":"bogus","offline_cache":true}""")
        assertEquals("auto", parsedInvalid.realtime)
        assertTrue(parsedInvalid.offlineCache)
    }

    @Test fun dashboardConfigSaveAndTransferSupportNewFields() {
        val dir = Files.createTempDirectory("ha-cfg-test").toFile()
        try {
            val file = File(dir, "dashboard.json")
            val cfg = HaDashboardConfig(realtime = "off", offlineCache = false)
            assertTrue(HaDashboardConfig.save(file, cfg))
            val loaded = HaDashboardConfig.load(file)
            assertEquals("off", loaded.realtime)
            assertFalse(loaded.offlineCache)

            val exported = HaConfigTransfer.exportJson(cfg)
            val imported = HaConfigTransfer.validateAndSanitize(exported)
            assertTrue(imported.ok)
            assertEquals("off", imported.config.realtime)
            assertFalse(imported.config.offlineCache)

            val badRealtime = HaConfigTransfer.validateAndSanitize("""{"realtime":123}""")
            assertFalse(badRealtime.ok)
            assertEquals(HaImportError.INVALID_SCHEMA, badRealtime.error)

            val badCache = HaConfigTransfer.validateAndSanitize("""{"offline_cache":"yes"}""")
            assertFalse(badCache.ok)
            assertEquals(HaImportError.INVALID_SCHEMA, badCache.error)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- Loopback HaWsClient integration test ----

    @Test fun wsClientLoopbackConnectsAndReceivesStateChangedEvent() {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        server.soTimeout = 5_000
        val port = server.localPort
        val receivedToken = CopyOnWriteArrayList<String>()

        val serverThread = Thread {
            try {
                server.accept().use { clientSocket ->
                    clientSocket.soTimeout = 5_000
                    val input = clientSocket.getInputStream()
                    val output = clientSocket.getOutputStream()

                    // 1. Read HTTP upgrade request and extract Sec-WebSocket-Key
                    val headers = readHttpRequestHeaders(input)
                    val key = headers.entries.first { it.key.equals("Sec-WebSocket-Key", ignoreCase = true) }.value
                    val accept = HaWsCodec.acceptKey(key)

                    val response = "HTTP/1.1 101 Switching Protocols\r\n" +
                        "Upgrade: websocket\r\n" +
                        "Connection: Upgrade\r\n" +
                        "Sec-WebSocket-Accept: $accept\r\n\r\n"
                    output.write(response.toByteArray(Charsets.US_ASCII))
                    output.flush()

                    // 2. Send auth_required (unmasked server frame)
                    writeServerTextFrame(output, """{"type":"auth_required","ha_version":"2026.1.0"}""")

                    // 3. Read client's masked auth frame and verify token
                    val authJson = JSONObject(readClientTextFrame(input))
                    assertEquals("auth", authJson.getString("type"))
                    receivedToken += authJson.getString("access_token")

                    // 4. Send auth_ok
                    writeServerTextFrame(output, """{"type":"auth_ok"}""")

                    // 5. Read client's masked subscribe_events frame
                    val subJson = JSONObject(readClientTextFrame(input))
                    assertEquals(1, subJson.getInt("id"))
                    assertEquals("subscribe_events", subJson.getString("type"))
                    assertEquals("state_changed", subJson.getString("event_type"))

                    // 6. Send subscribe result success + one state_changed event
                    writeServerTextFrame(output, """{"id":1,"type":"result","success":true,"result":null}""")
                    writeServerTextFrame(
                        output,
                        """{"id":1,"type":"event","event":{"event_type":"state_changed","data":{"entity_id":"light.living_room","new_state":{"entity_id":"light.living_room","state":"on","attributes":{"friendly_name":"Living Room Light"}}}}}""",
                    )

                    // Wait until client closes the connection
                    try {
                        while (input.read() != -1) {
                            // drain until closed
                        }
                    } catch (_: Exception) {
                        // client closed socket
                    }
                }
            } finally {
                server.close()
            }
        }
        serverThread.isDaemon = true
        serverThread.start()

        val order = CopyOnWriteArrayList<String>()
        val connectedLatch = CountDownLatch(1)
        val eventLatch = CountDownLatch(1)
        val closedLatch = CountDownLatch(1)
        var receivedEntity: HaEntity? = null
        var receivedEntityId: String? = null

        val client = HaWsClient(
            wsUrl = "ws://127.0.0.1:$port/api/websocket",
            token = "test_loopback_token",
            listener = object : HaWsClient.Listener {
                override fun onConnected() {
                    order += "connected"
                    connectedLatch.countDown()
                }

                override fun onEvent(entity: HaEntity?, entityId: String) {
                    receivedEntity = entity
                    receivedEntityId = entityId
                    order += "event:$entityId"
                    eventLatch.countDown()
                }

                override fun onClosed(reason: String) {
                    order += "closed:$reason"
                    closedLatch.countDown()
                }
            },
            connectTimeoutMs = 5_000,
        )

        client.start()
        try {
            assertTrue("Timed out waiting for onConnected", connectedLatch.await(5, TimeUnit.SECONDS))
            assertTrue(client.isConnected)
            assertTrue("Timed out waiting for onEvent", eventLatch.await(5, TimeUnit.SECONDS))
            assertEquals("light.living_room", receivedEntityId)
            assertNotNull(receivedEntity)
            assertEquals("on", receivedEntity!!.state)
            assertEquals("Living Room Light", receivedEntity!!.name)
            assertEquals(listOf("test_loopback_token"), receivedToken)
            assertEquals(listOf("connected", "event:light.living_room"), order.take(2))
        } finally {
            client.stop()
        }

        assertTrue("Timed out waiting for onClosed", closedLatch.await(5, TimeUnit.SECONDS))
        assertFalse(client.isConnected)
        serverThread.join(2_000)
    }

    // ---- Test helpers for fake WebSocket server ----

    private fun readHttpRequestHeaders(input: InputStream): Map<String, String> {
        val raw = ByteArrayOutputStream()
        var matched = 0
        while (matched < 4) {
            val b = input.read()
            if (b == -1) break
            raw.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
        }
        val lines = String(raw.toByteArray(), Charsets.ISO_8859_1).split("\r\n").filter { it.isNotEmpty() }
        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val colon = lines[i].indexOf(':')
            if (colon > 0) {
                headers[lines[i].substring(0, colon).trim()] = lines[i].substring(colon + 1).trim()
            }
        }
        return headers
    }

    private fun writeServerTextFrame(output: OutputStream, text: String) {
        val payload = text.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(0x80 or HaWsFrame.OP_TEXT)
        when {
            payload.size < 126 -> out.write(payload.size)
            payload.size <= 0xFFFF -> {
                out.write(126)
                out.write((payload.size ushr 8) and 0xFF)
                out.write(payload.size and 0xFF)
            }
            else -> throw IllegalArgumentException("Payload too large for test helper")
        }
        out.write(payload)
        output.write(out.toByteArray())
        output.flush()
    }

    private fun readClientTextFrame(input: InputStream): String {
        val buf = ByteArray(8192)
        var len = 0
        while (true) {
            val decoded = HaWsCodec.decode(buf, 0, len)
            if (decoded != null) {
                return String(decoded.first.payload, Charsets.UTF_8)
            }
            val n = input.read(buf, len, buf.size - len)
            if (n == -1) throw IllegalStateException("Unexpected EOF while reading client frame")
            len += n
        }
    }
}
