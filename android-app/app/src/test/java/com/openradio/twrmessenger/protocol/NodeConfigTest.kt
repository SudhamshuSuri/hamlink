package com.openradio.twrmessenger.protocol

import com.openradio.twrmessenger.model.EVERYBODY
import com.openradio.twrmessenger.model.NodeConfig
import com.openradio.twrmessenger.model.Station
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeConfigTest {
    private val good = NodeConfig("VU2ABC", 0, 144_900_000L, true, false, 12, 4)

    // Produced by the firmware's buildConfig().
    private val fromNode = """{"v":1,"type":"CONFIG","callsign":"VU2ABC","ssid":0,""" +
        """"freqHz":144900000,"lowPower":true,"txEnable":false,"drive":12,"volume":4,""" +
        """"source":"BUILD","txBlocked":"transmit switch is off"}"""

    @Test
    fun validation_matchesTheRulesOfTheNode() {
        assertNull(good.problem())
        listOf(
            good.copy(callsign = "NOCALL"), good.copy(callsign = "vu2abc"),
            good.copy(callsign = "V2"), good.copy(callsign = "ALL"),
            good.copy(ssid = 16), good.copy(ssid = -1), good.copy(freqHz = 143_987_500L),
            good.copy(freqHz = 146_012_500L), good.copy(freqHz = 144_901_000L), good.copy(drive = 0),
            good.copy(drive = 1001), good.copy(volume = 9),
        ).forEach { assertNotNull(it.toString(), it.problem()) }
        assertNull(good.copy(ssid = 15).problem())
    }

    @Test
    fun frequency_textConversionIsExact() {
        assertEquals(144_912_500L, NodeConfig.parseMhz("144.9125"))
        assertEquals(145_900_000L, NodeConfig.parseMhz(" 145,900 "))
        assertNull(NodeConfig.parseMhz("abc"))
        assertNull(NodeConfig.parseMhz("NaN"))
        for (hz in 144_000_000L..146_000_000L step 12_500L) {
            assertEquals(hz, NodeConfig.parseMhz(NodeConfig.formatMhz(hz)))
        }
        assertTrue(good.copy(freqHz = 145_900_000L).inSatelliteSegment)
        assertFalse(good.inSatelliteSegment)
    }

    @Test
    fun setConfig_containsEveryField() {
        val obj = JSONObject(String(BleProtocol.encodeSetConfig(good), Charsets.UTF_8))
        assertEquals("SET_CONFIG", obj.getString("type"))
        assertEquals(9, obj.length())
        assertEquals(144_900_000L, obj.getLong("freqHz"))
        assertEquals(false, obj.get("txEnable"))
        assertThrows(IllegalArgumentException::class.java) { BleProtocol.encodeSetConfig(good.copy(callsign = "X")) }
    }

    @Test
    fun config_isParsedStrictly() {
        val event = (BleProtocol.parseEvent(fromNode.toByteArray()) as ParseResult.Success).value as BleEvent.Config
        assertEquals(good, event.state.config)
        assertEquals("BUILD", event.state.source)
        assertEquals("transmit switch is off", event.state.txBlocked)
        listOf(
            fromNode.replace("\"txEnable\":false", "\"txEnable\":0"),
            fromNode.replace("\"BUILD\"", "\"OTHER\""),
            fromNode.replace("\"freqHz\":144900000,", ""),
            """{"v":1,"type":"CONFIG_RESULT","result":"MAYBE"}""",
        ).forEach { assertTrue(it, BleProtocol.parseEvent(it.toByteArray()) is ParseResult.Failure) }
    }

    @Test
    fun station_acceptsWhatTheNodeAccepts() {
        assertEquals("VU2ABC", Station.parse(" vu2abc "))
        assertEquals("VU2ABC-15", Station.parse("VU2ABC-15"))
        assertEquals("VU2ABC", Station.parse("VU2ABC-0"))
        listOf("", "ALL", "QST", "NOCALL", "V2", "VU2ABCD", "VU2ABC-", "VU2ABC-16", "VU2ABC-1x", "VU2ABC-001", "-1", "VU2-1-2", "वू2")
            .forEach { assertNull(it, Station.parse(it)) }
    }

    @Test
    fun messages_neverGoOutWithoutAValidAddressee() {
        listOf("", "all", "QST", "VU2ABC-0", "vu2abc", "VU2ABC-16").forEach { to ->
            assertThrows(to, IllegalArgumentException::class.java) { BleProtocol.encodeSendText("0123456789abcdef", to, "hi") }
        }
        assertThrows(IllegalArgumentException::class.java) { BleProtocol.encodeRequestPeerStatus("0123456789abcdef", EVERYBODY) }
        val obj = JSONObject(String(BleProtocol.encodeSendText("0123456789abcdef", "VU2XYZ-7", "hi"), Charsets.UTF_8))
        assertEquals("VU2XYZ-7", obj.getString("to"))
    }

    @Test
    fun incomingText_needsARealSenderAndAddressee() {
        fun parse(from: String, to: String) = BleProtocol.parseEvent(
            """{"v":1,"type":"INCOMING_TEXT","messageId":"0123456789abcdef","from":$from,"to":$to,"text":"hi"}""".toByteArray(),
        )
        val direct = (parse("\"VU2XYZ-7\"", "\"VU2ABC\"") as ParseResult.Success).value as BleEvent.IncomingText
        assertEquals("VU2XYZ-7", direct.from)
        assertFalse(direct.toEverybody)
        listOf("\"ALL\"" to "\"ALL\"", "\"NOCALL\"" to "\"ALL\"", "\"VU2XYZ\"" to "\"QST\"", "\"VU2XYZ\"" to "null", "\"VU2XYZ\"" to "1")
            .forEach { (from, to) -> assertTrue("$from $to", parse(from, to) is ParseResult.Failure) }
    }
}
