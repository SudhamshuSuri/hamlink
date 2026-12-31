package com.openradio.twrmessenger.protocol

import com.openradio.twrmessenger.model.EVERYBODY
import com.openradio.twrmessenger.model.MessageStatus
import com.openradio.twrmessenger.model.NodeConfig
import com.openradio.twrmessenger.model.NodeConfigState
import com.openradio.twrmessenger.model.Station
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import java.util.Locale
import java.util.Random

/**
 * JSON envelope layer of BLE_PROTOCOL.md §3 (phone -> node commands and node -> phone events).
 * Uses org.json and enforces the protocol's validation rules strictly.
 */
object BleProtocol {
    const val PROTOCOL_VERSION = 1
    const val MAX_ENVELOPE_BYTES = 512
    const val MAX_TEXT_BYTES = 96
    const val MAX_CALLSIGN_BYTES = 10
    const val MAX_FIRMWARE_BYTES = 16
    const val MAX_DETAIL_BYTES = 64
    const val MAX_MESSAGE_BYTES = 64
    const val MAX_BLE_NAME_BYTES = 32

    const val TYPE_SEND_TEXT = "SEND_TEXT"
    const val TYPE_PHONE_DELIVERY_RECEIPT = "PHONE_DELIVERY_RECEIPT"
    const val TYPE_REQUEST_PEER_STATUS = "REQUEST_PEER_STATUS"
    const val TYPE_REQUEST_LOCAL_STATUS = "REQUEST_LOCAL_STATUS"
    const val TYPE_NODE_READY = "NODE_READY"
    const val TYPE_MESSAGE_STATE = "MESSAGE_STATE"
    const val TYPE_INCOMING_TEXT = "INCOMING_TEXT"
    const val TYPE_LOCAL_STATUS = "LOCAL_STATUS"
    const val TYPE_PEER_STATUS = "PEER_STATUS"
    const val TYPE_ERROR = "ERROR"
    const val TYPE_INFO = "INFO"
    const val TYPE_GET_CONFIG = "GET_CONFIG"
    const val TYPE_SET_CONFIG = "SET_CONFIG"
    const val TYPE_CONFIG = "CONFIG"
    const val TYPE_CONFIG_RESULT = "CONFIG_RESULT"

    private const val ZERO_ID = "0000000000000000"
    private val ID_PATTERN = Regex("^[0-9a-f]{16}$")

    /** Radio state names of RADIO_PROTOCOL.md §5.3, used verbatim in BLE JSON. */
    val RADIO_STATES = setOf(
        "BOOT", "BOARD_INIT", "RADIO_INIT", "BLE_ADVERTISING", "RX_IDLE", "TX_PENDING",
        "TX_ACTIVE", "WAITING_FOR_ACK", "RX_FRAME", "PROCESSING_FRAME", "ERROR",
    )
    val BLE_STATES = setOf("CONNECTED", "DISCONNECTED")
    val ERROR_CODES = setOf(
        "INVALID_COMMAND", "INVALID_MESSAGE", "QUEUE_FULL", "BUSY",
        "FRAGMENT_ERROR", "INTERNAL_ERROR", "PEER_NO_ACK",
    )

    val CONFIG_SOURCES = setOf("APP", "BUILD", "NONE")
    val CONFIG_RESULTS = setOf("PRESS_BUTTON", "SAVED", "TIMEOUT", "INVALID", "BUSY", "STORAGE_ERROR")

    private val secureRandom = SecureRandom()

    // ---------------------------------------------------------------- IDs

    /** true iff [value] is exactly 16 lowercase hex digits and not all zero. */
    fun isValidId(value: String): Boolean = value != ZERO_ID && ID_PATTERN.matches(value)

    /** Generates a random non-zero 64-bit ID as 16 lowercase hex digits. */
    fun generateId(random: Random = secureRandom): String {
        while (true) {
            val value = random.nextLong()
            if (value != 0L) return String.format(Locale.ROOT, "%016x", value)
        }
    }

    // ---------------------------------------------------------------- text validation

    /** UTF-8 byte length of [value] as it will be sent over the air (unpaired surrogates become '?'). */
    fun utf8ByteCount(value: String): Int = value.toByteArray(Charsets.UTF_8).size

    /** Encodes [value] as UTF-8, or returns null if it contains unpaired surrogates (not valid Unicode). */
    fun strictUtf8Bytes(value: String): ByteArray? {
        val encoder = Charsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            val buffer = encoder.encode(CharBuffer.wrap(value))
            ByteArray(buffer.remaining()).also { buffer.get(it) }
        } catch (e: CharacterCodingException) {
            null
        }
    }

    /**
     * Text rule (BLE_PROTOCOL.md §3): valid UTF-8, 1..96 UTF-8 bytes, no NUL and no C0 control
     * characters except newline (\n) and tab (\t).
     */
    fun isValidText(text: String): Boolean {
        val bytes = strictUtf8Bytes(text) ?: return false
        if (bytes.size !in 1..MAX_TEXT_BYTES) return false
        return hasNoControlChars(text, allowNewlineAndTab = true)
    }

    /** Returns a short human-readable reason why [text] is not sendable, or null if it is valid. */
    fun textValidationError(text: String): String? {
        if (text.isEmpty()) return "Message is empty"
        if (strictUtf8Bytes(text) == null) return "Message contains invalid characters"
        if (!hasNoControlChars(text, allowNewlineAndTab = true)) {
            return "Message contains control characters (only newline and tab are allowed)"
        }
        val bytes = utf8ByteCount(text)
        if (bytes > MAX_TEXT_BYTES) return "Message is $bytes bytes; the limit is $MAX_TEXT_BYTES bytes"
        return null
    }

    private fun hasNoControlChars(value: String, allowNewlineAndTab: Boolean): Boolean {
        for (ch in value) {
            val code = ch.code
            if (code < 0x20) {
                if (allowNewlineAndTab && (code == 0x0A || code == 0x09)) continue
                return false
            }
        }
        return true
    }

    // ---------------------------------------------------------------- command encoding (phone -> node)

    /** [to] is [EVERYBODY] or a station such as "VU2ABC-7". */
    fun encodeSendText(messageId: String, to: String, text: String): ByteArray {
        require(to == EVERYBODY || Station.parse(to) == to) { "to must be a station or $EVERYBODY" }
        require(isValidId(messageId)) { "messageId must be 16 lowercase hex digits and non-zero" }
        require(isValidText(text)) { "text must be 1..$MAX_TEXT_BYTES UTF-8 bytes without NUL/control characters" }
        return command(TYPE_SEND_TEXT)
            .put("messageId", messageId)
            .put("to", to)
            .put("text", text)
            .toEnvelopeBytes()
    }

    fun encodePhoneDeliveryReceipt(messageId: String): ByteArray {
        require(isValidId(messageId)) { "messageId must be 16 lowercase hex digits and non-zero" }
        return command(TYPE_PHONE_DELIVERY_RECEIPT)
            .put("messageId", messageId)
            .toEnvelopeBytes()
    }

    fun encodeRequestPeerStatus(requestId: String, to: String): ByteArray {
        require(Station.parse(to) == to) { "to must be a station" }
        require(isValidId(requestId)) { "requestId must be 16 lowercase hex digits and non-zero" }
        return command(TYPE_REQUEST_PEER_STATUS)
            .put("requestId", requestId)
            .put("to", to)
            .toEnvelopeBytes()
    }

    fun encodeRequestLocalStatus(): ByteArray =
        command(TYPE_REQUEST_LOCAL_STATUS).toEnvelopeBytes()

    fun encodeGetConfig(): ByteArray = command(TYPE_GET_CONFIG).toEnvelopeBytes()

    fun encodeSetConfig(config: NodeConfig): ByteArray {
        require(config.problem() == null) { config.problem().orEmpty() }
        return command(TYPE_SET_CONFIG)
            .put("callsign", config.callsign)
            .put("ssid", config.ssid)
            .put("freqHz", config.freqHz)
            .put("lowPower", config.lowPower)
            .put("txEnable", config.txEnable)
            .put("drive", config.drive)
            .put("volume", config.volume)
            .toEnvelopeBytes()
    }

    private fun command(type: String): JSONObject = JSONObject()
        .put("v", PROTOCOL_VERSION)
        .put("type", type)

    private fun JSONObject.toEnvelopeBytes(): ByteArray =
        toString().toByteArray(Charsets.UTF_8)

    // ---------------------------------------------------------------- event parsing (node -> phone)

    /**
     * Parses one reassembled envelope (EVENT notification, STATUS READ or INFO READ payload).
     * Never throws: malformed input yields [ParseResult.Failure].
     */
    fun parseEvent(bytes: ByteArray): ParseResult<BleEvent> = try {
        ParseResult.Success(parseEventOrThrow(bytes))
    } catch (e: InvalidEnvelope) {
        ParseResult.Failure(e.message ?: "Invalid envelope")
    } catch (e: JSONException) {
        ParseResult.Failure("Malformed JSON: ${e.message}")
    } catch (e: RuntimeException) {
        ParseResult.Failure("Malformed envelope: ${e.message}")
    }

    private fun parseEventOrThrow(bytes: ByteArray): BleEvent {
        if (bytes.isEmpty()) fail("Empty envelope")
        if (bytes.size > MAX_ENVELOPE_BYTES) fail("Envelope exceeds $MAX_ENVELOPE_BYTES bytes")
        val text = decodeStrictUtf8(bytes) ?: fail("Envelope is not valid UTF-8")
        val obj = parseJsonObject(text)

        val version = obj.opt("v")
        if (version !is Int || version != PROTOCOL_VERSION) fail("v must be 1")
        val type = obj.opt("type")
        if (type !is String) fail("type must be a string")

        return when (type) {
            TYPE_NODE_READY -> parseNodeReady(obj)
            TYPE_MESSAGE_STATE -> parseMessageState(obj)
            TYPE_INCOMING_TEXT -> parseIncomingText(obj)
            TYPE_LOCAL_STATUS -> parseLocalStatus(obj)
            TYPE_PEER_STATUS -> parsePeerStatus(obj)
            TYPE_ERROR -> parseError(obj)
            TYPE_INFO -> parseInfo(obj)
            TYPE_CONFIG -> parseConfig(obj)
            TYPE_CONFIG_RESULT -> parseConfigResult(obj)
            else -> fail("Unsupported event type: $type")
        }
    }

    private fun parseNodeReady(obj: JSONObject): BleEvent.NodeReady = BleEvent.NodeReady(
        callsign = obj.requireCallsign("callsign"),
        ssid = obj.requireInt("ssid", 0..15),
        firmwareVersion = obj.requireBoundedString("firmwareVersion", MAX_FIRMWARE_BYTES),
        bleName = obj.requireBoundedString("bleName", MAX_BLE_NAME_BYTES),
        protocolVersion = obj.requireInt("protocolVersion", 1..1),
    )

    private fun parseInfo(obj: JSONObject): BleEvent.Info = BleEvent.Info(
        callsign = obj.requireCallsign("callsign"),
        ssid = obj.requireInt("ssid", 0..15),
        firmwareVersion = obj.requireBoundedString("firmwareVersion", MAX_FIRMWARE_BYTES),
        bleName = obj.requireBoundedString("bleName", MAX_BLE_NAME_BYTES),
        protocolVersion = obj.requireInt("protocolVersion", 1..1),
    )

    // A node that was never configured reports placeholder values, so only the ranges are checked.
    private fun parseConfig(obj: JSONObject): BleEvent.Config = BleEvent.Config(
        NodeConfigState(
            config = NodeConfig(
                callsign = obj.requireCallsign("callsign"),
                ssid = obj.requireInt("ssid", 0..15),
                freqHz = obj.requireLong("freqHz", 0L, 0xFFFFFFFFL),
                lowPower = obj.requireBoolean("lowPower"),
                txEnable = obj.requireBoolean("txEnable"),
                drive = obj.requireInt("drive", 0..1000),
                volume = obj.requireInt("volume", 0..8),
            ),
            source = obj.requireEnum("source", CONFIG_SOURCES),
            txBlocked = obj.optNullableBoundedString("txBlocked", MAX_DETAIL_BYTES),
        ),
    )

    private fun parseConfigResult(obj: JSONObject): BleEvent.ConfigResult = BleEvent.ConfigResult(
        result = obj.requireEnum("result", CONFIG_RESULTS),
        detail = obj.optNullableBoundedString("detail", MAX_DETAIL_BYTES),
    )

    private fun parseMessageState(obj: JSONObject): BleEvent.MessageState {
        val messageId = obj.requireId("messageId")
        val stateName = obj.requireBoundedString("state", 24)
        val state = MessageStatus.fromWire(stateName) ?: fail("Unknown message state: $stateName")
        val detail = obj.optNullableBoundedString("detail", MAX_DETAIL_BYTES)
        return BleEvent.MessageState(messageId = messageId, state = state, detail = detail)
    }

    private fun parseIncomingText(obj: JSONObject): BleEvent.IncomingText {
        val messageId = obj.requireId("messageId")
        val from = obj.requireStation("from")
        val toEverybody = when (obj.opt("to")) {
            EVERYBODY -> true
            else -> {
                obj.requireStation("to")
                false
            }
        }
        val textValue = obj.opt("text")
        if (textValue !is String) fail("text must be a string")
        if (!isValidText(textValue)) {
            fail("text must be 1..$MAX_TEXT_BYTES valid UTF-8 bytes without NUL/control characters")
        }
        return BleEvent.IncomingText(messageId = messageId, from = from, toEverybody = toEverybody, text = textValue)
    }

    private fun parseLocalStatus(obj: JSONObject): BleEvent.LocalStatus = BleEvent.LocalStatus(
        callsign = obj.requireCallsign("callsign"),
        firmwareVersion = obj.requireBoundedString("firmwareVersion", MAX_FIRMWARE_BYTES),
        bleState = obj.requireEnum("bleState", BLE_STATES),
        radioState = obj.requireEnum("radioState", RADIO_STATES),
        batteryMv = obj.optNullableInt("batteryMv", 0..0xFFFF),
        batteryPercent = obj.optNullableInt("batteryPercent", 0..100),
        uptimeSeconds = obj.requireLong("uptimeSeconds", 0L, 0xFFFFFFFFL),
        lastRxAgoSeconds = obj.optNullableLong("lastRxAgoSeconds", 0L, 0xFFFFFFFFL),
    )

    private fun parsePeerStatus(obj: JSONObject): BleEvent.PeerStatus = BleEvent.PeerStatus(
        requestId = obj.requireId("requestId"),
        from = obj.requireStation("from"),
        callsign = obj.requireCallsign("callsign"),
        batteryMv = obj.requireInt("batteryMv", 0..0xFFFF),
        batteryPercent = obj.optNullableInt("batteryPercent", 0..100),
        uptimeSeconds = obj.requireLong("uptimeSeconds", 0L, 0xFFFFFFFFL),
        firmwareVersion = obj.requireBoundedString("firmwareVersion", MAX_FIRMWARE_BYTES),
        radioState = obj.requireEnum("radioState", RADIO_STATES),
    )

    private fun parseError(obj: JSONObject): BleEvent.Error = BleEvent.Error(
        code = obj.requireEnum("code", ERROR_CODES),
        message = obj.requireBoundedString("message", MAX_MESSAGE_BYTES, allowEmpty = true),
    )

    // ---------------------------------------------------------------- JSON + field helpers

    private class InvalidEnvelope(message: String) : Exception(message)

    private fun fail(message: String): Nothing = throw InvalidEnvelope(message)

    private fun decodeStrictUtf8(bytes: ByteArray): String? {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            null
        }
    }

    private fun parseJsonObject(text: String): JSONObject {
        val tokener = JSONTokener(text)
        val value = tokener.nextValue()
        if (value !is JSONObject) fail("Envelope is not a JSON object")
        if (tokener.nextClean() != '\u0000') fail("Trailing data after JSON object")
        return value
    }

    private fun JSONObject.requireId(key: String): String {
        val value = opt(key)
        if (value !is String) fail("$key must be a string")
        if (!isValidId(value)) fail("$key must be 16 lowercase hex digits and not all zero")
        return value
    }

    private fun JSONObject.requireCallsign(key: String): String =
        requireBoundedString(key, MAX_CALLSIGN_BYTES)

    /** A callsign that can be answered: it is used as an address, not only shown. */
    private fun JSONObject.requireStation(key: String): String {
        val value = requireCallsign(key)
        if (Station.parse(value) != value) fail("$key is not a station: $value")
        return value
    }

    private fun JSONObject.requireEnum(key: String, allowed: Set<String>): String {
        val value = requireBoundedString(key, allowed.maxOf { it.length })
        if (value !in allowed) fail("$key has unsupported value: $value")
        return value
    }

    private fun JSONObject.requireBoundedString(key: String, maxBytes: Int, allowEmpty: Boolean = false): String {
        val value = opt(key)
        if (value !is String) fail("$key must be a string")
        val bytes = strictUtf8Bytes(value) ?: fail("$key is not valid UTF-8 text")
        if (bytes.isEmpty() && !allowEmpty) fail("$key must not be empty")
        if (bytes.size > maxBytes) fail("$key exceeds $maxBytes bytes")
        if (!hasNoControlChars(value, allowNewlineAndTab = false)) fail("$key contains control characters")
        return value
    }

    private fun JSONObject.optNullableBoundedString(key: String, maxBytes: Int): String? {
        if (!has(key) || isNull(key)) return null
        return requireBoundedString(key, maxBytes, allowEmpty = true)
    }

    private fun JSONObject.requireInt(key: String, range: IntRange): Int {
        val number = integralValue(opt(key)) ?: fail("$key must be an integer")
        if (number < range.first || number > range.last) fail("$key is out of range")
        return number.toInt()
    }

    private fun JSONObject.optNullableInt(key: String, range: IntRange): Int? {
        if (!has(key) || isNull(key)) return null
        return requireInt(key, range)
    }

    private fun JSONObject.requireBoolean(key: String): Boolean =
        opt(key) as? Boolean ?: fail("$key must be a boolean")

    private fun JSONObject.requireLong(key: String, min: Long, max: Long): Long {
        val number = integralValue(opt(key)) ?: fail("$key must be an integer")
        if (number < min || number > max) fail("$key is out of range")
        return number
    }

    private fun JSONObject.optNullableLong(key: String, min: Long, max: Long): Long? {
        if (!has(key) || isNull(key)) return null
        return requireLong(key, min, max)
    }

    /** Accepts only JSON integers (Int/Long); strings, booleans and floating point values are rejected. */
    private fun integralValue(value: Any?): Long? = when (value) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }
}
