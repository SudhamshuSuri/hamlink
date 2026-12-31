package com.openradio.twrmessenger.protocol

import com.openradio.twrmessenger.model.EVERYBODY
import com.openradio.twrmessenger.model.MessageStatus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class BleProtocolTest {

    // ------------------------------------------------------------------ helpers

    private fun parseOk(json: String): BleEvent = parseOk(json.toByteArray(Charsets.UTF_8))

    private fun parseOk(bytes: ByteArray): BleEvent {
        val result = BleProtocol.parseEvent(bytes)
        assertTrue("Expected success but was $result", result is ParseResult.Success)
        return (result as ParseResult.Success).value
    }

    private fun assertParseFails(json: String) = assertParseFails(json.toByteArray(Charsets.UTF_8))

    private fun assertParseFails(bytes: ByteArray) {
        val result = BleProtocol.parseEvent(bytes)
        assertTrue("Expected failure but was $result", result is ParseResult.Failure)
        assertTrue((result as ParseResult.Failure).reason.isNotBlank())
    }

    private fun validIncomingTextJson(
        messageId: String = "0123456789abcdef",
        from: String = "VU2ABC",
        text: String = "Hello",
    ): String = """{"v":1,"type":"INCOMING_TEXT","messageId":"$messageId","from":"$from","to":"ALL","text":${JSONObject.quote(text)}}"""

    // ------------------------------------------------------------------ command encoding

    @Test
    fun encodeSendText_producesValidEnvelope() {
        val bytes = BleProtocol.encodeSendText("0123456789abcdef", EVERYBODY, "Test message from station A")
        assertTrue(bytes.size <= 512)
        val obj = JSONObject(String(bytes, Charsets.UTF_8))
        assertEquals(1, obj.getInt("v"))
        assertEquals("SEND_TEXT", obj.getString("type"))
        assertEquals("0123456789abcdef", obj.getString("messageId"))
        assertEquals("Test message from station A", obj.getString("text"))
        assertEquals("ALL", obj.getString("to"))
        assertEquals(5, obj.length())
    }

    @Test
    fun encodePhoneDeliveryReceipt_producesValidEnvelope() {
        val bytes = BleProtocol.encodePhoneDeliveryReceipt("0123456789abcdef")
        val obj = JSONObject(String(bytes, Charsets.UTF_8))
        assertEquals(1, obj.getInt("v"))
        assertEquals("PHONE_DELIVERY_RECEIPT", obj.getString("type"))
        assertEquals("0123456789abcdef", obj.getString("messageId"))
        assertEquals(3, obj.length())
    }

    @Test
    fun encodeRequestPeerStatus_producesValidEnvelope() {
        val bytes = BleProtocol.encodeRequestPeerStatus("0011223344556677", "VU2XYZ")
        val obj = JSONObject(String(bytes, Charsets.UTF_8))
        assertEquals(1, obj.getInt("v"))
        assertEquals("REQUEST_PEER_STATUS", obj.getString("type"))
        assertEquals("0011223344556677", obj.getString("requestId"))
        assertEquals("VU2XYZ", obj.getString("to"))
        assertEquals(4, obj.length())
    }

    @Test
    fun encodeRequestLocalStatus_producesValidEnvelope() {
        val bytes = BleProtocol.encodeRequestLocalStatus()
        val obj = JSONObject(String(bytes, Charsets.UTF_8))
        assertEquals(1, obj.getInt("v"))
        assertEquals("REQUEST_LOCAL_STATUS", obj.getString("type"))
        assertEquals(2, obj.length())
        assertEquals(37, bytes.size)
    }

    @Test
    fun encodeSendText_roundTripsUnicodeNewlinesTabsAndEscapes() {
        val text = "Hi \"operators\" \\ 73\n\tline2 — é 😀"
        val bytes = BleProtocol.encodeSendText("abcdef0123456789", EVERYBODY, text)
        assertTrue(bytes.size <= 512)
        val obj = JSONObject(String(bytes, Charsets.UTF_8))
        assertEquals(text, obj.getString("text"))
    }

    @Test
    fun encode_rejectsBadIds() {
        val badIds = listOf(
            "0000000000000000", // all zero
            "0123456789ABCDEF", // uppercase
            "0123456789abcde",  // 15 digits
            "0123456789abcdef0", // 17 digits
            "0x123456789abcd",  // 0x prefix
            "0123456789abcdeg", // non-hex
            "",
            " 123456789abcdef",
        )
        for (id in badIds) {
            assertFalse("id should be invalid: $id", BleProtocol.isValidId(id))
            assertThrows(IllegalArgumentException::class.java) { BleProtocol.encodeSendText(id, EVERYBODY, "hello") }
            assertThrows(IllegalArgumentException::class.java) { BleProtocol.encodePhoneDeliveryReceipt(id) }
            assertThrows(IllegalArgumentException::class.java) { BleProtocol.encodeRequestPeerStatus(id, "VU2XYZ") }
        }
        assertTrue(BleProtocol.isValidId("0000000000000001"))
        assertTrue(BleProtocol.isValidId("0123456789abcdef"))
        assertTrue(BleProtocol.isValidId("ffffffffffffffff"))
    }

    @Test
    fun encodeSendText_rejectsInvalidText() {
        assertThrows(IllegalArgumentException::class.java) { BleProtocol.encodeSendText("0123456789abcdef", EVERYBODY, "") }
        assertThrows(IllegalArgumentException::class.java) { BleProtocol.encodeSendText("0123456789abcdef", EVERYBODY, "a".repeat(97)) }
        assertThrows(IllegalArgumentException::class.java) { BleProtocol.encodeSendText("0123456789abcdef", EVERYBODY, "é".repeat(49)) } // 98 bytes
        assertThrows(IllegalArgumentException::class.java) { BleProtocol.encodeSendText("0123456789abcdef", EVERYBODY, "a".repeat(95) + "é") } // 97 bytes
        assertThrows(IllegalArgumentException::class.java) { BleProtocol.encodeSendText("0123456789abcdef", EVERYBODY, "a\u0000b") }
        assertThrows(IllegalArgumentException::class.java) { BleProtocol.encodeSendText("0123456789abcdef", EVERYBODY, "a\u0001b") }
        assertThrows(IllegalArgumentException::class.java) { BleProtocol.encodeSendText("0123456789abcdef", EVERYBODY, "a\rb") }
        assertThrows(IllegalArgumentException::class.java) { BleProtocol.encodeSendText("0123456789abcdef", EVERYBODY, "a\u001fb") }
        assertThrows(IllegalArgumentException::class.java) { BleProtocol.encodeSendText("0123456789abcdef", EVERYBODY, "bad\uD800surrogate") }
    }

    @Test
    fun textValidation_utf8ByteBoundaries() {
        // 96 ASCII bytes is allowed, 97 is not.
        assertTrue(BleProtocol.isValidText("a".repeat(96)))
        assertFalse(BleProtocol.isValidText("a".repeat(97)))
        // 2-byte characters: 48 * 2 = 96 bytes allowed, 49 * 2 = 98 bytes rejected.
        assertTrue(BleProtocol.isValidText("é".repeat(48)))
        assertFalse(BleProtocol.isValidText("é".repeat(49)))
        assertEquals(96, BleProtocol.utf8ByteCount("é".repeat(48)))
        assertEquals(95, BleProtocol.utf8ByteCount("é".repeat(47) + "a"))
        // 4-byte characters: 24 * 4 = 96 allowed, 25 * 4 = 100 rejected.
        assertTrue(BleProtocol.isValidText("😀".repeat(24)))
        assertFalse(BleProtocol.isValidText("😀".repeat(25)))
        // Newline and tab are the only allowed C0 control characters (newline alone is valid).
        assertTrue(BleProtocol.isValidText("line1\nline2\tend"))
        assertTrue(BleProtocol.isValidText("\n"))
        assertTrue(BleProtocol.isValidText("\t"))
        assertFalse(BleProtocol.isValidText("\r"))
        assertFalse(BleProtocol.isValidText("\u0001"))
        assertFalse(BleProtocol.isValidText("x".repeat(95) + "é"))
        // Validation error text for the UI.
        assertNotNull(BleProtocol.textValidationError(""))
        assertNotNull(BleProtocol.textValidationError("a".repeat(97)))
        assertNull(BleProtocol.textValidationError("a".repeat(96)))
    }

    @Test
    fun generateId_isSixteenLowercaseHexNonZero() {
        val ids = (1..500).map { BleProtocol.generateId() }
        ids.forEach { id ->
            assertEquals(16, id.length)
            assertTrue("Not 16 lowercase hex digits: $id", Regex("^[0-9a-f]{16}$").matches(id))
            assertFalse(BleProtocol.isValidId("0000000000000000"))
            assertTrue(BleProtocol.isValidId(id))
        }
        assertTrue(ids.toSet().size > 490)
    }

    @Test
    fun generateId_skipsZeroAndHandlesNegativeLongs() {
        // First draw is zero (must be skipped), second is 0x0123456789abcdef, third is -1.
        val random = object : Random() {
            private var calls = 0
            override fun nextLong(): Long = when (++calls) {
                1 -> 0L
                2 -> 0x0123456789abcdefL
                else -> -1L
            }
        }
        assertEquals("0123456789abcdef", BleProtocol.generateId(random))
        assertEquals("ffffffffffffffff", BleProtocol.generateId(random))
    }

    // ------------------------------------------------------------------ events: valid examples

    @Test
    fun parseNodeReady() {
        val event = parseOk(
            """{"v":1,"type":"NODE_READY","callsign":"VU2ABC","ssid":0,"firmwareVersion":"0.1.0","bleName":"TWR-1A2B","protocolVersion":1}"""
        )
        assertEquals(
            BleEvent.NodeReady(
                callsign = "VU2ABC",
                ssid = 0,
                firmwareVersion = "0.1.0",
                bleName = "TWR-1A2B",
                protocolVersion = 1,
            ),
            event,
        )
        // SSID != 0 with an SSID-suffixed callsign and unknown fields (must be ignored).
        val eventB = parseOk(
            """{"v":1,"type":"NODE_READY","callsign":"VU2ABC-12","ssid":12,"firmwareVersion":"1.2.3","bleName":"TWR-FFFF","protocolVersion":1,"futureField":{"x":[1,2,3]}}"""
        )
        assertEquals("VU2ABC-12", (eventB as BleEvent.NodeReady).callsign)
        assertEquals(12, eventB.ssid)
    }

    @Test
    fun parseMessageState_allStatesAndOptionalDetail() {
        MessageStatus.entries.forEach { status ->
            val event = parseOk("""{"v":1,"type":"MESSAGE_STATE","messageId":"0123456789abcdef","state":"${status.wireName}"}""")
            assertEquals(BleEvent.MessageState("0123456789abcdef", status, null), event)
        }
        val failed = parseOk(
            """{"v":1,"type":"MESSAGE_STATE","messageId":"0123456789abcdef","state":"FAILED","detail":"NO_RADIO_ACK"}"""
        )
        assertEquals(BleEvent.MessageState("0123456789abcdef", MessageStatus.FAILED, "NO_RADIO_ACK"), failed)

        // UI labels from BLE_PROTOCOL.md §3.3 / RADIO_PROTOCOL.md §6.1.
        assertEquals("Queued", MessageStatus.QUEUED.label)
        assertEquals("Transmitting", MessageStatus.TRANSMITTING.label)
        assertEquals("Radio received", MessageStatus.RF_RECEIVED.label)
        assertEquals("Waiting for receiving phone", MessageStatus.AWAITING_PHONE.label)
        assertEquals("Delivered", MessageStatus.DELIVERED.label)
        assertEquals("Failed", MessageStatus.FAILED.label)
    }

    @Test
    fun parseIncomingText() {
        val event = parseOk(
            """{"v":1,"type":"INCOMING_TEXT","messageId":"0123456789abcdef","from":"VU2ABC","to":"ALL","text":"Test message from station A"}"""
        )
        assertEquals(
            BleEvent.IncomingText("0123456789abcdef", "VU2ABC", true, "Test message from station A"),
            event,
        )
        val unicode = parseOk(validIncomingTextJson(text = "73 de VU2ABC 👋\n\té"))
        assertEquals("73 de VU2ABC 👋\n\té", (unicode as BleEvent.IncomingText).text)
        val maxText = parseOk(validIncomingTextJson(text = "é".repeat(48))) as BleEvent.IncomingText
        assertEquals(96, BleProtocol.utf8ByteCount(maxText.text))
        val replySsid = parseOk(validIncomingTextJson(from = "VU2XYZ-7")) as BleEvent.IncomingText
        assertEquals("VU2XYZ-7", replySsid.from)
    }

    @Test
    fun parseLocalStatus_fullNullAndOptionalFields() {
        val full = parseOk(
            """{"v":1,"type":"LOCAL_STATUS","callsign":"VU2ABC","firmwareVersion":"0.1.0","bleState":"CONNECTED","radioState":"RX_IDLE","batteryMv":3900,"batteryPercent":82,"uptimeSeconds":120,"lastRxAgoSeconds":42}"""
        )
        assertEquals(
            BleEvent.LocalStatus(
                callsign = "VU2ABC",
                firmwareVersion = "0.1.0",
                bleState = "CONNECTED",
                radioState = "RX_IDLE",
                batteryMv = 3900,
                batteryPercent = 82,
                uptimeSeconds = 120L,
                lastRxAgoSeconds = 42L,
            ),
            full,
        )

        // The example from BLE_PROTOCOL.md §3.2 (no batteryPercent field).
        val example = parseOk(
            """{"v":1,"type":"LOCAL_STATUS","callsign":"VU2ABC","firmwareVersion":"0.1.0","bleState":"CONNECTED","radioState":"RX_IDLE","batteryMv":3900,"uptimeSeconds":120,"lastRxAgoSeconds":42}"""
        ) as BleEvent.LocalStatus
        assertEquals(3900, example.batteryMv)
        assertNull(example.batteryPercent)

        // batteryMv / lastRxAgoSeconds may be JSON null.
        val nulls = parseOk(
            """{"v":1,"type":"LOCAL_STATUS","callsign":"VU2XYZ","firmwareVersion":"0.1.0","bleState":"DISCONNECTED","radioState":"TX_ACTIVE","batteryMv":null,"batteryPercent":null,"uptimeSeconds":4294967295,"lastRxAgoSeconds":null}"""
        ) as BleEvent.LocalStatus
        assertNull(nulls.batteryMv)
        assertNull(nulls.batteryPercent)
        assertNull(nulls.lastRxAgoSeconds)
        assertEquals(4294967295L, nulls.uptimeSeconds)
        assertEquals("DISCONNECTED", nulls.bleState)
        assertEquals("TX_ACTIVE", nulls.radioState)

        // batteryMv omitted entirely, batteryPercent at bounds 0 and 100.
        val omitted = parseOk(
            """{"v":1,"type":"LOCAL_STATUS","callsign":"VU2ABC","firmwareVersion":"0.1.0","bleState":"CONNECTED","radioState":"ERROR","batteryPercent":0,"uptimeSeconds":0}"""
        ) as BleEvent.LocalStatus
        assertNull(omitted.batteryMv)
        assertEquals(0, omitted.batteryPercent)
        assertNull(omitted.lastRxAgoSeconds)
        val full100 = parseOk(
            """{"v":1,"type":"LOCAL_STATUS","callsign":"VU2ABC","firmwareVersion":"0.1.0","bleState":"CONNECTED","radioState":"PROCESSING_FRAME","batteryMv":4200,"batteryPercent":100,"uptimeSeconds":1}"""
        ) as BleEvent.LocalStatus
        assertEquals(100, full100.batteryPercent)
    }

    @Test
    fun parseLocalStatus_acceptsEveryRadioState() {
        BleProtocol.RADIO_STATES.forEach { radioState ->
            val event = parseOk(
                """{"v":1,"type":"LOCAL_STATUS","callsign":"VU2ABC","firmwareVersion":"1","bleState":"CONNECTED","radioState":"$radioState","uptimeSeconds":5}"""
            ) as BleEvent.LocalStatus
            assertEquals(radioState, event.radioState)
        }
        assertEquals(11, BleProtocol.RADIO_STATES.size)
    }

    @Test
    fun parsePeerStatus() {
        val event = parseOk(
            """{"v":1,"type":"PEER_STATUS","requestId":"0011223344556677","from":"VU2XYZ","callsign":"VU2XYZ","batteryMv":3850,"batteryPercent":64,"uptimeSeconds":300,"firmwareVersion":"0.1.0","radioState":"RX_IDLE"}"""
        )
        assertEquals(
            BleEvent.PeerStatus(
                requestId = "0011223344556677",
                from = "VU2XYZ",
                callsign = "VU2XYZ",
                batteryMv = 3850,
                batteryPercent = 64,
                uptimeSeconds = 300L,
                firmwareVersion = "0.1.0",
                radioState = "RX_IDLE",
            ),
            event,
        )
        // The example from BLE_PROTOCOL.md §3.2 omits batteryPercent.
        val example = parseOk(
            """{"v":1,"type":"PEER_STATUS","requestId":"0011223344556677","from":"VU2XYZ","callsign":"VU2XYZ","batteryMv":3850,"uptimeSeconds":300,"firmwareVersion":"0.1.0","radioState":"RX_IDLE"}"""
        ) as BleEvent.PeerStatus
        assertNull(example.batteryPercent)
        assertEquals(3850, example.batteryMv)
    }

    @Test
    fun parseError_andInfo() {
        assertEquals(
            BleEvent.Error("QUEUE_FULL", "Outgoing queue full"),
            parseOk("""{"v":1,"type":"ERROR","code":"QUEUE_FULL","message":"Outgoing queue full"}"""),
        )
        BleProtocol.ERROR_CODES.forEach { code ->
            val event = parseOk("""{"v":1,"type":"ERROR","code":"$code","message":"x"}""") as BleEvent.Error
            assertEquals(code, event.code)
        }
        assertEquals(BleEvent.Error("BUSY", ""), parseOk("""{"v":1,"type":"ERROR","code":"BUSY","message":""}"""))

        assertEquals(
            BleEvent.Info("VU2ABC", 0, "0.1.0", "TWR-1A2B", 1),
            parseOk("""{"v":1,"type":"INFO","callsign":"VU2ABC","ssid":0,"firmwareVersion":"0.1.0","bleName":"TWR-1A2B","protocolVersion":1}"""),
        )
    }

    // ------------------------------------------------------------------ envelope-level validation

    @Test
    fun parse_rejectsFrameLevelViolations() {
        // Empty envelope.
        assertParseFails(ByteArray(0))
        // > 512 bytes (513 bytes of otherwise valid JSON with whitespace padding inside the object is hard;
        // use a valid envelope followed by whitespace inside the string field instead).
        val tooBig = validIncomingTextJson(text = "a".repeat(96)).toByteArray() + ByteArray(600 - validIncomingTextJson().length) { ' '.code.toByte() }
        assertTrue(tooBig.size > 512)
        assertParseFails(tooBig)
        // Exactly 512 bytes is allowed if it is valid JSON (padded with trailing whitespace).
        val base = validIncomingTextJson().toByteArray()
        val padded = base + ByteArray(512 - base.size) { ' '.code.toByte() }
        assertEquals(512, padded.size)
        assertTrue(BleProtocol.parseEvent(padded) is ParseResult.Success)

        // Invalid UTF-8: 0xFF, truncated multibyte sequence, overlong-style garbage.
        assertParseFails(byteArrayOf(0x7B, 0xFF.toByte(), 0x7D))
        assertParseFails(byteArrayOf(0x7B, 0xC3.toByte(), 0x7D))
        val truncatedUtf8 = """{"v":1,"type":"ERROR","code":"BUSY","message":"""".toByteArray() + byteArrayOf(0xC3.toByte()) + "\"}".toByteArray()
        assertParseFails(truncatedUtf8)
        // Valid UTF-8 multi-byte content inside a JSON string is accepted.
        val multibyte = validIncomingTextJson(text = "héllo").toByteArray(Charsets.UTF_8)
        assertEquals("héllo", (parseOk(multibyte) as BleEvent.IncomingText).text)
    }

    @Test
    fun parse_rejectsNonObjectMalformedAndTrailingData() {
        listOf("", " ", "[]", "[{\"v\":1}]", "\"text\"", "123", "true", "null", "{", "{\"v\":1,", "not json").forEach {
            assertParseFails(it)
        }
        // Trailing data after a complete JSON object.
        assertParseFails("""{"v":1,"type":"ERROR","code":"BUSY","message":"x"} trailing""")
        assertParseFails("""{"v":1,"type":"ERROR","code":"BUSY","message":"x"}{"v":1}""")
        // Trailing whitespace is fine.
        parseOk("""{"v":1,"type":"ERROR","code":"BUSY","message":"x"}   """ + "\n")
    }

    @Test
    fun parse_rejectsBadVersionOrType() {
        assertParseFails("""{"type":"ERROR","code":"BUSY","message":"x"}""") // v missing
        assertParseFails("""{"v":2,"type":"ERROR","code":"BUSY","message":"x"}""")
        assertParseFails("""{"v":0,"type":"ERROR","code":"BUSY","message":"x"}""")
        assertParseFails("""{"v":"1","type":"ERROR","code":"BUSY","message":"x"}""")
        assertParseFails("""{"v":1.0,"type":"ERROR","code":"BUSY","message":"x"}""")
        assertParseFails("""{"v":1.5,"type":"ERROR","code":"BUSY","message":"x"}""")
        assertParseFails("""{"v":true,"type":"ERROR","code":"BUSY","message":"x"}""")
        assertParseFails("""{"v":null,"type":"ERROR","code":"BUSY","message":"x"}""")
        assertParseFails("""{"v":1,"code":"BUSY","message":"x"}""") // type missing
        assertParseFails("""{"v":1,"type":5,"code":"BUSY","message":"x"}""")
        assertParseFails("""{"v":1,"type":"UNKNOWN_TYPE"}""")
        // Command types are not valid node -> phone events.
        assertParseFails("""{"v":1,"type":"SEND_TEXT","messageId":"0123456789abcdef","text":"hi"}""")
        assertParseFails("""{"v":1,"type":"PHONE_DELIVERY_RECEIPT","messageId":"0123456789abcdef"}""")
        assertParseFails("""{"v":1,"type":"REQUEST_PEER_STATUS","requestId":"0123456789abcdef"}""")
        assertParseFails("""{"v":1,"type":"REQUEST_LOCAL_STATUS"}""")
    }

    @Test
    fun parse_rejectsBadIds() {
        val badIds = listOf(
            "0000000000000000",
            "0123456789ABCDEF",
            "0123456789abcde",
            "0123456789abcdef0",
            "0x123456789abcd",
            "0123456789abcdeg",
            "0123456789abcde ",
            "",
        )
        for (id in badIds) {
            assertParseFails("""{"v":1,"type":"MESSAGE_STATE","messageId":"$id","state":"QUEUED"}""")
            assertParseFails(validIncomingTextJson(messageId = id))
            assertParseFails("""{"v":1,"type":"PEER_STATUS","requestId":"$id","from":"VU2XYZ","callsign":"VU2XYZ","batteryMv":3850,"uptimeSeconds":300,"firmwareVersion":"0.1.0","radioState":"RX_IDLE"}""")
        }
        // Missing / wrongly typed ids.
        assertParseFails("""{"v":1,"type":"MESSAGE_STATE","state":"QUEUED"}""")
        assertParseFails("""{"v":1,"type":"MESSAGE_STATE","messageId":123,"state":"QUEUED"}""")
        assertParseFails("""{"v":1,"type":"INCOMING_TEXT","messageId":null,"from":"VU2ABC","to":"ALL","text":"hi"}""")
        assertParseFails("""{"v":1,"type":"PEER_STATUS","from":"VU2XYZ","callsign":"VU2XYZ","batteryMv":3850,"uptimeSeconds":300,"firmwareVersion":"0.1.0","radioState":"RX_IDLE"}""")
    }

    @Test
    fun parse_rejectsInvalidIncomingText() {
        // Missing / empty / oversized text.
        assertParseFails("""{"v":1,"type":"INCOMING_TEXT","messageId":"0123456789abcdef","from":"VU2ABC","to":"ALL"}""")
        assertParseFails(validIncomingTextJson(text = ""))
        assertParseFails(validIncomingTextJson(text = "a".repeat(97)))
        assertParseFails(validIncomingTextJson(text = "é".repeat(49)))
        assertParseFails(validIncomingTextJson(text = "😀".repeat(25)))
        // Wrong type.
        assertParseFails("""{"v":1,"type":"INCOMING_TEXT","messageId":"0123456789abcdef","from":"VU2ABC","to":"ALL","text":123}""")
        assertParseFails("""{"v":1,"type":"INCOMING_TEXT","messageId":"0123456789abcdef","from":"VU2ABC","to":"ALL","text":null}""")
        // Control characters: NUL and C0 other than \n and \t are rejected (raw and JSON-escaped).
        assertParseFails(validIncomingTextJson(text = "a\u0000b"))
        assertParseFails("""{"v":1,"type":"INCOMING_TEXT","messageId":"0123456789abcdef","from":"VU2ABC","to":"ALL","text":"a\u0000b"}""")
        assertParseFails("""{"v":1,"type":"INCOMING_TEXT","messageId":"0123456789abcdef","from":"VU2ABC","to":"ALL","text":"a\u0001b"}""")
        assertParseFails("""{"v":1,"type":"INCOMING_TEXT","messageId":"0123456789abcdef","from":"VU2ABC","to":"ALL","text":"a\rb"}""")
        assertParseFails(validIncomingTextJson(text = "a\rb"))
        assertParseFails(validIncomingTextJson(text = "bell\u0007"))
        // Lone surrogate escape is not valid UTF-8 text.
        assertParseFails("""{"v":1,"type":"INCOMING_TEXT","messageId":"0123456789abcdef","from":"VU2ABC","to":"ALL","text":"bad\ud800here"}""")
        // \n and \t are allowed.
        assertEquals("a\nb\tc", (parseOk(validIncomingTextJson(text = "a\nb\tc")) as BleEvent.IncomingText).text)
    }

    @Test
    fun parse_rejectsInvalidBoundedStrings() {
        // callsign <= 10 bytes.
        assertParseFails("""{"v":1,"type":"NODE_READY","callsign":"VU2ABCDEFGH","ssid":0,"firmwareVersion":"0.1.0","bleName":"TWR-1A2B","protocolVersion":1}""")
        assertParseFails("""{"v":1,"type":"NODE_READY","callsign":"","ssid":0,"firmwareVersion":"0.1.0","bleName":"TWR-1A2B","protocolVersion":1}""")
        assertParseFails(validIncomingTextJson(from = "VU2ABCDEFGH"))
        assertParseFails(validIncomingTextJson(from = ""))
        assertParseFails("""{"v":1,"type":"INCOMING_TEXT","messageId":"0123456789abcdef","from":"VU2\nABC","to":"ALL","text":"hi"}""")
        assertParseFails("""{"v":1,"type":"NODE_READY","callsign":"VU2\tABC","ssid":0,"firmwareVersion":"0.1.0","bleName":"TWR-1A2B","protocolVersion":1}""")
        // bleName <= 32 bytes.
        assertParseFails("""{"v":1,"type":"NODE_READY","callsign":"VU2ABC","ssid":0,"firmwareVersion":"0.1.0","bleName":"${"x".repeat(33)}","protocolVersion":1}""")
        parseOk("""{"v":1,"type":"NODE_READY","callsign":"VU2ABC","ssid":0,"firmwareVersion":"0.1.0","bleName":"${"x".repeat(32)}","protocolVersion":1}""")
        // callsign 10 bytes is accepted.
        parseOk("""{"v":1,"type":"NODE_READY","callsign":"VU2ABCDEFG","ssid":0,"firmwareVersion":"0.1.0","bleName":"TWR-1A2B","protocolVersion":1}""")
        // firmwareVersion <= 16 bytes.
        assertParseFails("""{"v":1,"type":"NODE_READY","callsign":"VU2ABC","ssid":0,"firmwareVersion":"0123456789abcdefg","bleName":"TWR-1A2B","protocolVersion":1}""")
        parseOk("""{"v":1,"type":"NODE_READY","callsign":"VU2ABC","ssid":0,"firmwareVersion":"0123456789abcdef","bleName":"TWR-1A2B","protocolVersion":1}""")
        // messageState detail <= 64 bytes.
        assertParseFails("""{"v":1,"type":"MESSAGE_STATE","messageId":"0123456789abcdef","state":"FAILED","detail":"${"x".repeat(65)}"}""")
        parseOk("""{"v":1,"type":"MESSAGE_STATE","messageId":"0123456789abcdef","state":"FAILED","detail":"${"x".repeat(64)}"}""")
        // ERROR message <= 64 bytes.
        assertParseFails("""{"v":1,"type":"ERROR","code":"BUSY","message":"${"x".repeat(65)}"}""")
        parseOk("""{"v":1,"type":"ERROR","code":"BUSY","message":"${"x".repeat(64)}"}""")
    }

    @Test
    fun parse_rejectsInvalidNodeReadyAndInfo() {
        // Missing required fields.
        val nodeReadyBase = mapOf(
            "v" to "1",
            "type" to "NODE_READY",
            "callsign" to "\"VU2ABC\"",
            "ssid" to "0",
            "firmwareVersion" to "\"0.1.0\"",
            "bleName" to "\"TWR-1A2B\"",
            "protocolVersion" to "1",
        )
        nodeReadyBase.keys.forEach { missing ->
            val json = nodeReadyBase.filterKeys { it != missing }.entries.joinToString(prefix = "{", postfix = "}") { "\"${it.key}\":${it.value}" }
            assertParseFails(json)
        }
        // Wrong values / types.
        assertParseFails("""{"v":1,"type":"NODE_READY","callsign":"VU2ABC","ssid":16,"firmwareVersion":"0.1.0","bleName":"TWR-1A2B","protocolVersion":1}""")
        assertParseFails("""{"v":1,"type":"NODE_READY","callsign":"VU2ABC","ssid":"0","firmwareVersion":"0.1.0","bleName":"TWR-1A2B","protocolVersion":1}""")
        assertParseFails("""{"v":1,"type":"NODE_READY","callsign":"VU2ABC","ssid":0,"firmwareVersion":"0.1.0","bleName":"TWR-1A2B","protocolVersion":2}""")
        assertParseFails("""{"v":1,"type":"NODE_READY","callsign":"VU2ABC","ssid":0,"firmwareVersion":"0.1.0","bleName":"TWR-1A2B","protocolVersion":"1"}""")
        assertParseFails("""{"v":1,"type":"NODE_READY","callsign":"VU2ABC","ssid":0.0,"firmwareVersion":"0.1.0","bleName":"TWR-1A2B","protocolVersion":1}""")
        assertParseFails("""{"v":1,"type":"INFO","callsign":"VU2ABC","ssid":0,"firmwareVersion":"0.1.0","bleName":"TWR-1A2B","protocolVersion":2}""")
    }

    @Test
    fun parse_rejectsInvalidMessageState() {
        assertParseFails("""{"v":1,"type":"MESSAGE_STATE","messageId":"0123456789abcdef","state":"queued"}""")
        assertParseFails("""{"v":1,"type":"MESSAGE_STATE","messageId":"0123456789abcdef","state":"ARRIVED"}""")
        assertParseFails("""{"v":1,"type":"MESSAGE_STATE","messageId":"0123456789abcdef","state":""}""")
        assertParseFails("""{"v":1,"type":"MESSAGE_STATE","messageId":"0123456789abcdef"}""")
        assertParseFails("""{"v":1,"type":"MESSAGE_STATE","messageId":"0123456789abcdef","state":1}""")
        assertParseFails("""{"v":1,"type":"MESSAGE_STATE","messageId":"0123456789abcdef","state":"QUEUED","detail":123}""")
        assertParseFails("""{"v":1,"type":"MESSAGE_STATE","messageId":"0123456789abcdef","state":"QUEUED","detail":true}""")
    }

    @Test
    fun parse_rejectsInvalidLocalStatus() {
        val prefix = """{"v":1,"type":"LOCAL_STATUS","callsign":"VU2ABC","firmwareVersion":"0.1.0""""
        // Missing required fields.
        assertParseFails("""{"v":1,"type":"LOCAL_STATUS","firmwareVersion":"0.1.0","bleState":"CONNECTED","radioState":"RX_IDLE","batteryMv":3900,"uptimeSeconds":120}""")
        assertParseFails("""{"v":1,"type":"LOCAL_STATUS","callsign":"VU2ABC","firmwareVersion":"0.1.0","bleState":"CONNECTED","radioState":"RX_IDLE","batteryMv":3900}""")
        assertParseFails("""{"v":1,"type":"LOCAL_STATUS","callsign":"VU2ABC","firmwareVersion":"0.1.0","bleState":"CONNECTED","batteryMv":3900,"uptimeSeconds":120}""")
        // Invalid enum strings.
        assertParseFails("""${prefix},"bleState":"MAYBE","radioState":"RX_IDLE","uptimeSeconds":1}""")
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"FOO","uptimeSeconds":1}""")
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"rx_idle","uptimeSeconds":1}""")
        // Invalid callsign / firmware.
        assertParseFails("""{"v":1,"type":"LOCAL_STATUS","callsign":"VU2ABCDEFGH","firmwareVersion":"0.1.0","bleState":"CONNECTED","radioState":"RX_IDLE","uptimeSeconds":1}""")
        // Invalid batteryMv / batteryPercent / uptimeSeconds.
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"RX_IDLE","batteryMv":-1,"uptimeSeconds":1}""")
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"RX_IDLE","batteryMv":"3900","uptimeSeconds":1}""")
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"RX_IDLE","batteryMv":3900.5,"uptimeSeconds":1}""")
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"RX_IDLE","batteryMv":70000,"uptimeSeconds":1}""")
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"RX_IDLE","batteryPercent":101,"uptimeSeconds":1}""")
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"RX_IDLE","batteryPercent":-1,"uptimeSeconds":1}""")
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"RX_IDLE","batteryPercent":50.0,"uptimeSeconds":1}""")
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"RX_IDLE","batteryPercent":"50","uptimeSeconds":1}""")
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"RX_IDLE","uptimeSeconds":-1}""")
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"RX_IDLE","uptimeSeconds":4294967296}""")
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"RX_IDLE","uptimeSeconds":1.0}""")
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"RX_IDLE","uptimeSeconds":"1"}""")
        assertParseFails("""${prefix},"bleState":"CONNECTED","radioState":"RX_IDLE","lastRxAgoSeconds":-5,"uptimeSeconds":1}""")
    }

    @Test
    fun parse_rejectsInvalidPeerStatus() {
        val base = """"v":1,"type":"PEER_STATUS","requestId":"0011223344556677","from":"VU2XYZ","callsign":"VU2XYZ""""
        val tail = ""","uptimeSeconds":300,"firmwareVersion":"0.1.0","radioState":"RX_IDLE"}"""
        // Missing batteryMv.
        assertParseFails("{$base$tail")
        // Invalid batteryMv.
        assertParseFails("{$base,\"batteryMv\":-1$tail")
        assertParseFails("{$base,\"batteryMv\":\"3850\"$tail")
        assertParseFails("{$base,\"batteryMv\":null$tail")
        // Invalid percentage / uptime / enums.
        assertParseFails("{$base,\"batteryMv\":3850,\"batteryPercent\":101$tail")
        assertParseFails("{$base,\"batteryMv\":3850,\"batteryPercent\":50.5$tail")
        assertParseFails("{$base,\"batteryMv\":3850,\"uptimeSeconds\":-1,\"firmwareVersion\":\"0.1.0\",\"radioState\":\"RX_IDLE\"}")
        assertParseFails("{$base,\"batteryMv\":3850,\"uptimeSeconds\":300,\"firmwareVersion\":\"0.1.0\",\"radioState\":\"NOPE\"}")
        // Missing firmwareVersion or radioState.
        assertParseFails("{$base,\"batteryMv\":3850,\"uptimeSeconds\":300,\"radioState\":\"RX_IDLE\"}")
        assertParseFails("{$base,\"batteryMv\":3850,\"uptimeSeconds\":300,\"firmwareVersion\":\"0.1.0\"}")
    }

    @Test
    fun parse_rejectsInvalidError() {
        assertParseFails("""{"v":1,"type":"ERROR","message":"x"}""") // code missing
        assertParseFails("""{"v":1,"type":"ERROR","code":"QUEUE_FULL"}""") // message missing
        assertParseFails("""{"v":1,"type":"ERROR","code":"SOMETHING_NEW","message":"x"}""")
        assertParseFails("""{"v":1,"type":"ERROR","code":"queue_full","message":"x"}""")
        assertParseFails("""{"v":1,"type":"ERROR","code":5,"message":"x"}""")
        assertParseFails("""{"v":1,"type":"ERROR","code":"BUSY","message":5}""")
        assertParseFails("""{"v":1,"type":"ERROR","code":"BUSY","message":null}""")
        assertParseFails("""{"v":1,"type":"ERROR","code":"BUSY","message":"line1\nline2"}""")
    }

    @Test
    fun parse_neverThrowsOnRandomGarbage() {
        val random = Random(1234)
        repeat(500) {
            val bytes = ByteArray(random.nextInt(64)) { random.nextInt(256).toByte() }
            val result = BleProtocol.parseEvent(bytes)
            assertTrue(result is ParseResult.Success || result is ParseResult.Failure)
        }
        // Mutating a valid envelope must never crash the parser.
        val valid = validIncomingTextJson(text = "Hello").toByteArray()
        repeat(500) {
            val mutated = valid.copyOf()
            mutated[random.nextInt(mutated.size)] = random.nextInt(256).toByte()
            val result = BleProtocol.parseEvent(mutated)
            assertTrue(result is ParseResult.Success || result is ParseResult.Failure)
        }
    }
}
