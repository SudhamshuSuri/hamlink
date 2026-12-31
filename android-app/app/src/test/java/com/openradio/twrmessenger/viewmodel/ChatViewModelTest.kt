package com.openradio.twrmessenger.viewmodel

import com.openradio.twrmessenger.ble.BleConnectionPhase
import com.openradio.twrmessenger.ble.BleConnectionState
import com.openradio.twrmessenger.ble.BleTransport
import com.openradio.twrmessenger.ble.ScannedDevice
import com.openradio.twrmessenger.model.ConfigSaveState
import com.openradio.twrmessenger.model.Chat
import com.openradio.twrmessenger.model.DeviceStatus
import com.openradio.twrmessenger.model.EVERYBODY
import com.openradio.twrmessenger.model.Message
import com.openradio.twrmessenger.model.MessageDirection
import com.openradio.twrmessenger.model.MessageStatus
import com.openradio.twrmessenger.model.NodeConfig
import com.openradio.twrmessenger.model.NodeInfo
import com.openradio.twrmessenger.model.PeerStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val scheduler: TestCoroutineScheduler get() = dispatcher.scheduler

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // ------------------------------------------------------------------ node settings

    @Test
    fun settings_areSavedOnlyAfterTheNodeConfirms() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        val config = NodeConfig("VU2ABC", 0, 144_900_000L, true, false, 12, 4)
        h.viewModel.saveNodeConfig(config)
        assertEquals(ConfigSaveState.IDLE, h.viewModel.configSaveState.value) // not connected

        h.connectAndComeUp()
        h.viewModel.saveNodeConfig(config.copy(callsign = "X"))
        assertEquals(ConfigSaveState.IDLE, h.viewModel.configSaveState.value)

        h.viewModel.saveNodeConfig(config)
        assertEquals(ConfigSaveState.SENDING, h.viewModel.configSaveState.value)
        h.emit("""{"v":1,"type":"CONFIG_RESULT","result":"PRESS_BUTTON"}""")
        assertEquals(ConfigSaveState.PRESS_BUTTON, h.viewModel.configSaveState.value)
        h.emit("""{"v":1,"type":"CONFIG_RESULT","result":"TIMEOUT"}""")
        assertEquals(ConfigSaveState.IDLE, h.viewModel.configSaveState.value)

        h.viewModel.saveNodeConfig(config)
        h.emit("""{"v":1,"type":"CONFIG_RESULT","result":"INVALID","detail":"callsign invalid"}""")
        assertEquals(ConfigSaveState.IDLE, h.viewModel.configSaveState.value)
        assertTrue(h.alerts.any { "callsign invalid" in it })
        assertNull(h.viewModel.nodeConfig.value)
    }

    @Test
    fun settings_oldFirmwareErrorEndsSavingAndSparesMessages() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        assertTrue(h.viewModel.sendMessage("Hello"))
        h.viewModel.saveNodeConfig(NodeConfig("VU2ABC", 0, 144_900_000L, true, false, 12, 4))
        h.emit("""{"v":1,"type":"ERROR","code":"INVALID_MESSAGE","message":"Malformed command"}""")
        assertEquals(ConfigSaveState.IDLE, h.viewModel.configSaveState.value)
        assertEquals(MessageStatus.QUEUED, h.viewModel.messages.value.single().status)
    }

    // ------------------------------------------------------------------ chats

    private fun text(id: String, from: String, to: String) =
        """{"v":1,"type":"INCOMING_TEXT","messageId":"$id","from":"$from","to":"$to","text":"hi"}"""

    @Test
    fun chats_separateEverybodyFromSingleStations() = runTest(dispatcher) {
        val h = Harness()
        h.connectAndComeUp()
        assertEquals(listOf(Chat(EVERYBODY, 0)), h.viewModel.chats.value)

        h.emit(text("00000000000000a1", "VU2XYZ", "ALL"))      // chat on screen: nothing unread
        h.emit(text("00000000000000a2", "VU2XYZ", "VU2ABC"))
        h.emit(text("00000000000000a3", "VU2XYZ", "VU2ABC"))
        h.emit(text("00000000000000a3", "VU2XYZ", "VU2ABC"))   // replay
        assertEquals(listOf(Chat(EVERYBODY, 0), Chat("VU2XYZ", 2)), h.viewModel.chats.value)
        assertEquals(listOf(EVERYBODY, "VU2XYZ", "VU2XYZ"), h.viewModel.messages.value.map { it.chat })

        assertTrue(h.viewModel.openChat("VU2XYZ"))
        assertEquals(listOf(Chat(EVERYBODY, 0), Chat("VU2XYZ", 0)), h.viewModel.chats.value)
        h.emit(text("00000000000000a4", "VU2QQQ", "ALL"))
        assertEquals(Chat(EVERYBODY, 1), h.viewModel.chats.value.first())
    }

    @Test
    fun sendMessage_goesToTheChatOnScreen() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        assertTrue(h.viewModel.openChat("vu2xyz-7"))
        assertTrue(h.viewModel.sendMessage("direct"))
        assertTrue(h.viewModel.openChat(EVERYBODY))
        assertTrue(h.viewModel.sendMessage("group"))
        assertEquals(listOf("VU2XYZ-7", "ALL"), h.sentJson().map { it.getString("to") })
        assertEquals(listOf("VU2XYZ-7", EVERYBODY), h.viewModel.messages.value.map { it.chat })

        // A message to everybody ends as SENT and is never shown as delivered.
        val id = h.viewModel.messages.value[1].id
        h.emit(messageStateJson(id, "SENT"))
        h.emit(messageStateJson(id, "DELIVERED"))
        assertEquals(MessageStatus.SENT, h.viewModel.messages.value[1].status)
        assertTrue(MessageStatus.SENT.isTerminal)
    }

    @Test
    fun openChat_rejectsOwnStationAndNonsense() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        h.emit(nodeReadyJson())
        assertFalse(h.viewModel.openChat("VU2ABC"))
        assertFalse(h.viewModel.openChat("hello"))
        assertEquals(EVERYBODY, h.viewModel.activeChat.value)
        assertEquals(1, h.viewModel.chats.value.size)
        assertTrue(h.alerts.any { "your own station" in it })
        assertTrue(h.viewModel.openChat("VU2ABC-1")) // same callsign, other board
    }

    // ------------------------------------------------------------------ discovery / connection

    @Test
    fun scan_startsAndStopsThroughTransport() = runTest(dispatcher) {
        val h = Harness()
        val devices = listOf(
            ScannedDevice("AA:BB:CC:DD:EE:01", "TWR-1A2B", -58, 1000L),
            ScannedDevice("AA:BB:CC:DD:EE:02", null, -91, 2000L),
        )

        assertFalse(h.viewModel.isScanning.value)
        h.viewModel.startScan()
        assertEquals(1, h.transport.startScanCalls)
        assertTrue(h.viewModel.isScanning.value)

        h.transport.scanResultsFlow.value = devices
        assertEquals(devices, h.viewModel.scanResults.value)

        h.viewModel.stopScan()
        assertEquals(1, h.transport.stopScanCalls)
        assertFalse(h.viewModel.isScanning.value)
    }

    @Test
    fun connect_forwardsToTransportAndIsNoOpWhenAlreadyOnSameNode() = runTest(dispatcher) {
        val h = Harness()
        val deviceA = ScannedDevice("AA:BB:CC:DD:EE:01", "TWR-1A2B", -58, 1000L)
        val deviceB = ScannedDevice("AA:BB:CC:DD:EE:02", "TWR-3C4D", -67, 1000L)

        h.viewModel.connect(deviceA)
        assertEquals(listOf("AA:BB:CC:DD:EE:01" to "TWR-1A2B"), h.transport.connectCalls)

        // Simulate the link coming up.
        h.transport.becomeConnected("AA:BB:CC:DD:EE:01", "TWR-1A2B")
        assertTrue(h.viewModel.connectionState.value.isConnected)

        // Tapping the same, already connected device does nothing.
        h.viewModel.connect(deviceA)
        assertEquals(1, h.transport.connectCalls.size)

        // A different device connects normally.
        h.viewModel.connect(deviceB)
        assertEquals(2, h.transport.connectCalls.size)
        assertEquals("AA:BB:CC:DD:EE:02" to "TWR-3C4D", h.transport.connectCalls[1])
    }

    @Test
    fun connect_resetsDeviceState_keepsMessages_clearsPendingRequest() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        val deviceA = ScannedDevice("AA:BB:CC:DD:EE:01", "TWR-1A2B", -58, 1000L)
        val deviceB = ScannedDevice("AA:BB:CC:DD:EE:02", "TWR-3C4D", -67, 1000L)

        h.viewModel.connect(deviceA)
        h.transport.becomeConnected("AA:BB:CC:DD:EE:01", "TWR-1A2B")
        h.emit(nodeReadyJson())
        h.emit(localStatusJson())
        h.emit(incomingTextJson())
        assertTrue(h.viewModel.sendMessage("Hello peer"))
        h.viewModel.requestPeerStatus("VU2XYZ")
        assertTrue(h.viewModel.peerStatusRequestPending.value)
        assertTrue(h.viewModel.nodeInfo.value != null)
        assertTrue(h.viewModel.deviceStatus.value.local != null)
        assertEquals(2, h.viewModel.messages.value.size)

        // Connect to the other node: device state is cleared, chat history is kept.
        h.viewModel.connect(deviceB)

        assertNull(h.viewModel.nodeInfo.value)
        assertEquals(DeviceStatus(), h.viewModel.deviceStatus.value)
        assertFalse(h.viewModel.peerStatusRequestPending.value)
        assertEquals(2, h.viewModel.messages.value.size)
        assertEquals(1, h.viewModel.messages.value.count { it.direction == MessageDirection.OUTGOING })
        assertEquals(1, h.viewModel.messages.value.count { it.direction == MessageDirection.INCOMING })
        assertEquals(2, h.transport.connectCalls.size)
    }

    @Test
    fun disconnect_callsTransportAndClearsPendingRequest() = runTest(dispatcher) {
        val h = Harness()
        h.connectAndComeUp()
        h.viewModel.requestPeerStatus("VU2XYZ")
        assertTrue(h.viewModel.peerStatusRequestPending.value)

        h.viewModel.disconnect()

        assertEquals(1, h.transport.disconnectCalls)
        assertFalse(h.viewModel.peerStatusRequestPending.value)
    }

    // ------------------------------------------------------------------ sendMessage validation

    @Test
    fun sendMessage_whenDisconnected_isRejected() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)

        assertFalse(h.viewModel.sendMessage("Hello"))
        assertTrue(h.viewModel.messages.value.isEmpty())
        assertTrue(h.transport.sendAttempts.isEmpty())
        assertEquals(listOf("Not connected to a T-TWR node"), h.alerts)
    }

    @Test
    fun sendMessage_rejectsEmptyOversizeAndControlCharacters() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()

        assertFalse(h.viewModel.sendMessage(""))
        assertFalse(h.viewModel.sendMessage("a".repeat(97)))
        assertFalse(h.viewModel.sendMessage("é".repeat(49))) // 98 UTF-8 bytes
        assertFalse(h.viewModel.sendMessage("bad\u0000char"))
        assertFalse(h.viewModel.sendMessage("bad\rchar"))
        assertFalse(h.viewModel.sendMessage("bad\uD800surrogate"))

        assertTrue(h.viewModel.messages.value.isEmpty())
        assertTrue(h.transport.sendAttempts.isEmpty())
        assertEquals(6, h.alerts.size)
        assertEquals("Message is empty", h.alerts[0])
        assertEquals("Message is 97 bytes; the limit is 96 bytes", h.alerts[1])
        assertEquals("Message is 98 bytes; the limit is 96 bytes", h.alerts[2])
        assertTrue(h.alerts[3].contains("control characters"))
        assertTrue(h.alerts[4].contains("control characters"))
        assertEquals("Message contains invalid characters", h.alerts[5])
    }

    @Test
    fun sendMessage_acceptsExactly96BytesAndNewlineTab() = runTest(dispatcher) {
        val h = Harness()
        h.connectAndComeUp()

        // 94 ASCII bytes + newline + tab = 96 UTF-8 bytes.
        val text = "a".repeat(94) + "\n\t"
        assertTrue(h.viewModel.sendMessage(text))
        val message = h.viewModel.messages.value.single()
        assertEquals(text, message.text)
        val envelope = h.sentJson().single()
        assertEquals("SEND_TEXT", envelope.getString("type"))
        assertEquals(text, envelope.getString("text"))
        assertTrue(h.transport.sendAttempts.single().size <= 512)

        // Multi-byte characters count as their UTF-8 length: 48 * 2 = 96 bytes.
        assertTrue(h.viewModel.sendMessage("é".repeat(48)))
        assertEquals(2, h.viewModel.messages.value.size)
        // 24 * 4 = 96 bytes.
        assertTrue(h.viewModel.sendMessage("😀".repeat(24)))
        assertEquals(3, h.viewModel.messages.value.size)
    }

    // ------------------------------------------------------------------ outgoing lifecycle

    @Test
    fun sendMessage_addsQueuedBubbleAndTracksEveryStateToDelivered() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        val sentAt = h.now

        assertTrue(h.viewModel.sendMessage("Test message from station A"))

        val messageId = "0000000000000001"
        val queued = h.viewModel.messages.value.single()
        assertEquals(
            Message(
                id = messageId,
                text = "Test message from station A",
                direction = MessageDirection.OUTGOING,
                chat = EVERYBODY,
                timestamp = sentAt,
                status = MessageStatus.QUEUED,
                from = null,
                detail = null,
            ),
            queued,
        )

        // Exactly one SEND_TEXT envelope with the contract fields.
        val envelope = h.sentJson().single()
        assertEquals(1, envelope.getInt("v"))
        assertEquals("SEND_TEXT", envelope.getString("type"))
        assertEquals(messageId, envelope.getString("messageId"))
        assertEquals("Test message from station A", envelope.getString("text"))
        assertEquals("ALL", envelope.getString("to"))
        assertEquals(5, envelope.length())

        val states = listOf(
            MessageStatus.TRANSMITTING,
            MessageStatus.RF_RECEIVED,
            MessageStatus.AWAITING_PHONE,
            MessageStatus.DELIVERED,
        )
        states.forEach { status ->
            h.emit(messageStateJson(messageId, status.wireName))
            assertEquals(status, h.viewModel.messages.value.single().status)
            assertEquals(status.label, h.viewModel.messages.value.single().status?.label)
        }
        assertTrue(h.viewModel.messages.value.single().status!!.isTerminal)
        assertTrue(h.alerts.isEmpty())
    }

    @Test
    fun sendMessage_eachCallGetsAFreshNonZeroId() = runTest(dispatcher) {
        val h = Harness()
        h.connectAndComeUp()

        repeat(5) { index -> assertTrue(h.viewModel.sendMessage("msg $index")) }

        val ids = h.viewModel.messages.value.map { it.id }
        assertEquals(5, ids.toSet().size)
        ids.forEach { id ->
            assertTrue(Regex("^[0-9a-f]{16}$").matches(id))
            assertTrue(id != "0000000000000000")
        }
        assertEquals(ids, h.sentJson().map { it.getString("messageId") })
    }

    @Test
    fun messageState_forUnknownId_isIgnored() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        assertTrue(h.viewModel.sendMessage("Hello"))
        val before = h.viewModel.messages.value

        h.emit(messageStateJson("ffffffffffffffff", "DELIVERED"))
        h.emit(messageStateJson("0123456789abcdef", "FAILED", "NO_RADIO_ACK"))

        assertEquals(before, h.viewModel.messages.value)
        assertEquals(MessageStatus.QUEUED, h.viewModel.messages.value.single().status)
        assertTrue(h.alerts.isEmpty())
    }

    @Test
    fun messageState_failedCarriesDetail_andTerminalStatesAreNeverOverwritten() = runTest(dispatcher) {
        val h = Harness()
        h.connectAndComeUp()
        assertTrue(h.viewModel.sendMessage("first"))
        assertTrue(h.viewModel.sendMessage("second"))
        val firstId = "0000000000000001"
        val secondId = "0000000000000002"

        // first: TRANSMITTING -> FAILED with detail; later states must not override it.
        h.emit(messageStateJson(firstId, "TRANSMITTING"))
        assertEquals(MessageStatus.TRANSMITTING, h.viewModel.messages.value[0].status)
        h.emit(messageStateJson(firstId, "FAILED", "NO_RADIO_ACK"))
        assertEquals(MessageStatus.FAILED, h.viewModel.messages.value[0].status)
        assertEquals("NO_RADIO_ACK", h.viewModel.messages.value[0].detail)
        h.emit(messageStateJson(firstId, "DELIVERED"))
        assertEquals(MessageStatus.FAILED, h.viewModel.messages.value[0].status)
        assertEquals("NO_RADIO_ACK", h.viewModel.messages.value[0].detail)

        // second: DELIVERED; later TRANSMITTING / FAILED / QUEUED must not override it.
        h.emit(messageStateJson(secondId, "DELIVERED"))
        assertEquals(MessageStatus.DELIVERED, h.viewModel.messages.value[1].status)
        h.emit(messageStateJson(secondId, "TRANSMITTING"))
        h.emit(messageStateJson(secondId, "FAILED", "LATE"))
        h.emit(messageStateJson(secondId, "QUEUED"))
        assertEquals(MessageStatus.DELIVERED, h.viewModel.messages.value[1].status)
        assertNull(h.viewModel.messages.value[1].detail)
    }

    @Test
    fun sendMessage_writeReturningFalse_marksFailedAndAlerts() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        h.transport.sendResult = false

        assertTrue(h.viewModel.sendMessage("will fail"))

        val message = h.viewModel.messages.value.single()
        assertEquals(MessageStatus.FAILED, message.status)
        assertEquals("BLE_WRITE_FAILED", message.detail)
        assertEquals(1, h.transport.sendAttempts.size)
        assertEquals(listOf("Message not sent: BLE write failed"), h.alerts)

        // A late MESSAGE_STATE cannot resurrect a locally failed bubble.
        h.emit(messageStateJson(message.id, "TRANSMITTING"))
        assertEquals(MessageStatus.FAILED, h.viewModel.messages.value.single().status)
    }

    @Test
    fun sendMessage_writeThrowing_marksFailedAndAlerts() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        h.transport.sendFailure = IllegalStateException("gatt closed")

        assertTrue(h.viewModel.sendMessage("will throw"))

        val message = h.viewModel.messages.value.single()
        assertEquals(MessageStatus.FAILED, message.status)
        assertEquals("BLE_WRITE_FAILED", message.detail)
        assertEquals(listOf("Message not sent: BLE write failed"), h.alerts)
    }

    @Test
    fun nodeError_showsAlertAndFailsOldestUnconfirmedOnly() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        assertTrue(h.viewModel.sendMessage("first"))
        assertTrue(h.viewModel.sendMessage("second"))
        val firstId = "0000000000000001"
        val secondId = "0000000000000002"

        // ERROR has no messageId: the oldest outgoing message without node feedback fails.
        h.emit(errorJson("QUEUE_FULL", "Outgoing queue full"))
        assertEquals(MessageStatus.FAILED, h.viewModel.messages.value[0].status)
        assertEquals("QUEUE_FULL", h.viewModel.messages.value[0].detail)
        assertEquals(MessageStatus.QUEUED, h.viewModel.messages.value[1].status)
        assertEquals("Node error (QUEUE_FULL): Outgoing queue full", h.alerts.last())

        // Once the node reports any state for "second", a later ERROR no longer touches it.
        h.emit(messageStateJson(secondId, "TRANSMITTING"))
        assertEquals(MessageStatus.TRANSMITTING, h.viewModel.messages.value[1].status)
        h.emit(errorJson("BUSY", "Node busy"))
        assertEquals("Node error (BUSY): Node busy", h.alerts.last())
        assertEquals(MessageStatus.TRANSMITTING, h.viewModel.messages.value[1].status)

        // INVALID_COMMAND does not reject a queued message.
        h.emit(errorJson("INVALID_COMMAND", "Unknown command"))
        assertEquals(MessageStatus.TRANSMITTING, h.viewModel.messages.value[1].status)

        // A new message is the next unconfirmed one and is failed by INVALID_MESSAGE.
        assertTrue(h.viewModel.sendMessage("third"))
        val thirdId = "0000000000000003"
        h.emit(errorJson("INVALID_MESSAGE", "Message rejected"))
        val third = h.viewModel.messages.value.first { it.id == thirdId }
        assertEquals(MessageStatus.FAILED, third.status)
        assertEquals("INVALID_MESSAGE", third.detail)
        assertEquals("Node error (INVALID_MESSAGE): Message rejected", h.alerts.last())

        // An empty ERROR message falls back to the code in the user-facing alert.
        h.emit(errorJson("BUSY", ""))
        assertEquals("Node error (BUSY): BUSY", h.alerts.last())

        // "first" was already terminal; its detail is unchanged.
        assertEquals(MessageStatus.FAILED, h.viewModel.messages.value[0].status)
        assertEquals(firstId, h.viewModel.messages.value[0].id)
        assertEquals("QUEUE_FULL", h.viewModel.messages.value[0].detail)
        assertEquals(5, h.alerts.size)
    }

    // ------------------------------------------------------------------ incoming + receipts

    @Test
    fun incomingText_addsBubbleOnceAndSendsReceiptOnce() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        val receivedAt = h.now
        val incomingId = "0123456789abcdef"

        h.emit(incomingTextJson(id = incomingId, text = "Hello from peer"))

        val bubble = h.viewModel.messages.value.single()
        assertEquals(
            Message(
                id = incomingId,
                text = "Hello from peer",
                direction = MessageDirection.INCOMING,
                chat = EVERYBODY,
                timestamp = receivedAt,
                status = null,
                from = "VU2ABC",
                detail = null,
            ),
            bubble,
        )
        val receipt = h.sentJson().single()
        assertEquals(1, receipt.getInt("v"))
        assertEquals("PHONE_DELIVERY_RECEIPT", receipt.getString("type"))
        assertEquals(incomingId, receipt.getString("messageId"))
        assertEquals(3, receipt.length())

        // Replay of the same INCOMING_TEXT: no duplicate bubble, no second receipt.
        h.emit(incomingTextJson(id = incomingId, text = "Hello from peer"))
        assertEquals(1, h.viewModel.messages.value.size)
        assertEquals(1, h.transport.sendAttempts.size)

        // A different message gets its own bubble and its own receipt.
        val secondId = "1111111111111111"
        h.emit(incomingTextJson(id = secondId, text = "Second"))
        assertEquals(2, h.viewModel.messages.value.size)
        assertEquals(2, h.transport.sendAttempts.size)
        assertEquals(secondId, h.sentJson()[1].getString("messageId"))
        assertTrue(h.alerts.isEmpty())
    }

    @Test
    fun incomingText_receiptWriteFailure_isRetriedOnReplayUntilConfirmed() = runTest(dispatcher) {
        val h = Harness()
        h.connectAndComeUp()
        val incomingId = "aaaaaaaaaaaaaaaa"
        h.transport.sendResult = false

        h.emit(incomingTextJson(id = incomingId))
        assertEquals(1, h.viewModel.messages.value.size)
        assertEquals(1, h.transport.sendAttempts.size)

        // Replay without confirmation: receipt is attempted again, bubble is not duplicated.
        h.emit(incomingTextJson(id = incomingId))
        assertEquals(1, h.viewModel.messages.value.size)
        assertEquals(2, h.transport.sendAttempts.size)

        // Confirmed write: marked sent for the rest of the app session.
        h.transport.sendResult = true
        h.emit(incomingTextJson(id = incomingId))
        assertEquals(3, h.transport.sendAttempts.size)
        assertEquals(1, h.viewModel.messages.value.size)

        // Further replays do not send another receipt.
        h.emit(incomingTextJson(id = incomingId))
        h.emit(incomingTextJson(id = incomingId))
        assertEquals(3, h.transport.sendAttempts.size)
        assertEquals(1, h.viewModel.messages.value.size)
    }

    @Test
    fun incomingText_duplicateReplayWhileReceiptInFlight_doesNotSendTwice() = runTest(dispatcher) {
        val h = Harness()
        h.connectAndComeUp()
        val incomingId = "bbbbbbbbbbbbbbbb"
        val gate = CompletableDeferred<Unit>()
        h.transport.sendGate = gate

        h.emit(incomingTextJson(id = incomingId))
        assertEquals(1, h.viewModel.messages.value.size)
        assertEquals(0, h.transport.sendAttempts.size) // write is suspended at the gate

        // Replays while the first receipt write is still in flight are ignored.
        h.emit(incomingTextJson(id = incomingId))
        h.emit(incomingTextJson(id = incomingId))
        scheduler.runCurrent()

        gate.complete(Unit)
        scheduler.runCurrent()

        assertEquals(1, h.transport.sendAttempts.size)
        assertEquals("PHONE_DELIVERY_RECEIPT", h.sentJson().single().getString("type"))
        assertEquals(incomingId, h.sentJson().single().getString("messageId"))

        // After confirmation, replays still do nothing.
        h.transport.sendGate = null
        h.emit(incomingTextJson(id = incomingId))
        assertEquals(1, h.transport.sendAttempts.size)
        assertEquals(1, h.viewModel.messages.value.size)
    }

    @Test
    fun messageState_forIncomingMessageId_isIgnored() = runTest(dispatcher) {
        val h = Harness()
        h.connectAndComeUp()
        val incomingId = "0123456789abcdef"
        h.emit(incomingTextJson(id = incomingId))
        val before = h.viewModel.messages.value

        h.emit(messageStateJson(incomingId, "DELIVERED"))
        h.emit(messageStateJson(incomingId, "FAILED", "X"))

        assertEquals(before, h.viewModel.messages.value)
        assertNull(h.viewModel.messages.value.single().status)
        assertEquals(1, h.transport.sendAttempts.size) // only the receipt
    }

    // ------------------------------------------------------------------ node info / status

    @Test
    fun nodeReadyInfoAndLocalStatus_updateDeviceRepository() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()

        h.emit(nodeReadyJson())
        assertEquals(
            NodeInfo(
                callsign = "VU2ABC",
                ssid = 0,
                firmwareVersion = "0.1.0",
                bleName = "TWR-1A2B",
                protocolVersion = 1,
            ),
            h.viewModel.nodeInfo.value,
        )
        assertNull(h.viewModel.deviceStatus.value.local)
        assertNull(h.viewModel.deviceStatus.value.remote)

        h.emit(localStatusJson())
        val local = h.viewModel.deviceStatus.value.local!!
        assertEquals("VU2ABC", local.callsign)
        assertEquals("0.1.0", local.firmwareVersion)
        assertEquals("CONNECTED", local.bleState)
        assertEquals("RX_IDLE", local.radioState)
        assertEquals(3900, local.batteryMv)
        assertNull(local.batteryPercent)
        assertEquals(120L, local.uptimeSeconds)
        assertEquals(42L, local.lastRxAgoSeconds)
        assertEquals(h.now, local.updatedAt)

        // A later LOCAL_STATUS replaces the snapshot (including optional fields and timestamp).
        h.now += 5_000L
        h.emit(
            """{"v":1,"type":"LOCAL_STATUS","callsign":"VU2ABC","firmwareVersion":"0.2.0","bleState":"CONNECTED","radioState":"TX_ACTIVE","batteryMv":3850,"batteryPercent":81,"uptimeSeconds":200,"lastRxAgoSeconds":null}"""
        )
        val updated = h.viewModel.deviceStatus.value.local!!
        assertEquals("0.2.0", updated.firmwareVersion)
        assertEquals("TX_ACTIVE", updated.radioState)
        assertEquals(3850, updated.batteryMv)
        assertEquals(81, updated.batteryPercent)
        assertEquals(200L, updated.uptimeSeconds)
        assertNull(updated.lastRxAgoSeconds)
        assertEquals(h.now, updated.updatedAt)

        // INFO refreshes the identity fields only.
        h.emit(
            """{"v":1,"type":"INFO","callsign":"VU2XYZ","ssid":3,"firmwareVersion":"0.2.0","bleName":"TWR-9F9F","protocolVersion":1}"""
        )
        assertEquals("VU2XYZ", h.viewModel.nodeInfo.value!!.callsign)
        assertEquals(3, h.viewModel.nodeInfo.value!!.ssid)
        assertEquals("TWR-9F9F", h.viewModel.nodeInfo.value!!.bleName)
        assertTrue(h.alerts.isEmpty())
    }

    @Test
    fun reconnect_replaysRestoreStateWithoutDuplicates() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        val incomingId = "0123456789abcdef"
        h.emit(nodeReadyJson())
        h.emit(localStatusJson())
        h.emit(incomingTextJson(id = incomingId))
        assertTrue(h.viewModel.sendMessage("outgoing"))
        val outgoingId = "0000000000000001"
        assertEquals(2, h.transport.sendAttempts.size) // one receipt + one SEND_TEXT

        // Link drops and auto-reconnects without `connect()` being called again.
        h.transport.setPhase(BleConnectionPhase.RECONNECTING)
        assertFalse(h.viewModel.connectionState.value.isConnected)
        h.transport.setPhase(BleConnectionPhase.CONNECTED, mtu = 247)
        assertTrue(h.viewModel.connectionState.value.isConnected)

        // The node replays NODE_READY, LOCAL_STATUS, INCOMING_TEXT and its MESSAGE_STATE.
        h.emit(nodeReadyJson())
        h.emit(localStatusJson())
        h.emit(incomingTextJson(id = incomingId))
        h.emit(messageStateJson(outgoingId, "TRANSMITTING"))

        assertEquals("VU2ABC", h.viewModel.nodeInfo.value!!.callsign)
        assertEquals("RX_IDLE", h.viewModel.deviceStatus.value.local!!.radioState)
        assertEquals(2, h.viewModel.messages.value.size)
        assertEquals(1, h.viewModel.messages.value.count { it.direction == MessageDirection.INCOMING })
        assertEquals(MessageStatus.TRANSMITTING, h.viewModel.messages.value.first { it.id == outgoingId }.status)
        // The receipt sent before the drop is confirmed for the session: not sent again on replay.
        assertEquals(1, h.transport.sendAttempts.count { JSONObject(String(it)).getString("type") == "PHONE_DELIVERY_RECEIPT" })
        assertTrue(h.alerts.isEmpty())
    }

    // ------------------------------------------------------------------ REQUEST_PEER_STATUS

    @Test
    fun requestPeerStatus_sendsRequestCorrelatesResponseAndIgnoresUnknownIds() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        val requestId = "00000000000000aa"
        h.enqueueId(requestId)

        h.viewModel.requestPeerStatus("VU2XYZ")
        assertTrue(h.viewModel.peerStatusRequestPending.value)
        val request = h.sentJson().single()
        assertEquals(1, request.getInt("v"))
        assertEquals("REQUEST_PEER_STATUS", request.getString("type"))
        assertEquals(requestId, request.getString("requestId"))
        assertEquals("VU2XYZ", request.getString("to"))
        assertEquals(4, request.length())

        // A second tap while a request is pending does not send another envelope.
        h.viewModel.requestPeerStatus("VU2XYZ")
        assertEquals(1, h.transport.sendAttempts.size)

        // Unknown requestId: ignored, pending request unaffected.
        val unknownId = "00000000000000bb"
        h.emit(peerStatusJson(requestId = unknownId, callsign = "VU2UNK"))
        assertNull(h.viewModel.deviceStatus.value.remote)
        assertTrue(h.viewModel.peerStatusRequestPending.value)

        // Matching response: updates the other station, records the receive time, clears pending.
        h.now += 4_000L
        val respondedAt = h.now
        h.emit(peerStatusJson(requestId = requestId))
        assertFalse(h.viewModel.peerStatusRequestPending.value)
        val remote = h.viewModel.deviceStatus.value.remote!!
        assertEquals(
            PeerStatus(
                requestId = requestId,
                callsign = "VU2XYZ",
                batteryMv = 3850,
                batteryPercent = 64,
                uptimeSeconds = 300L,
                firmwareVersion = "0.1.0",
                radioState = "RX_IDLE",
                receivedAt = respondedAt,
            ),
            remote,
        )
        assertTrue(h.alerts.isEmpty())

        // Replaying the already-answered requestId does not overwrite the remote status.
        h.emit(peerStatusJson(requestId = requestId, callsign = "REPLAY", batteryMv = 1111))
        assertEquals("VU2XYZ", h.viewModel.deviceStatus.value.remote!!.callsign)
        assertEquals(3850, h.viewModel.deviceStatus.value.remote!!.batteryMv)

        // A new request gets a new id and a fresh response overwrites the remote status.
        val secondRequestId = "00000000000000cc"
        h.enqueueId(secondRequestId)
        h.viewModel.requestPeerStatus("VU2XYZ")
        assertTrue(h.viewModel.peerStatusRequestPending.value)
        assertEquals(secondRequestId, h.sentJson().last().getString("requestId"))

        h.now += 1_000L
        h.emit(peerStatusJson(requestId = secondRequestId, callsign = "VU2NEW", batteryMv = 3700))
        assertFalse(h.viewModel.peerStatusRequestPending.value)
        assertEquals("VU2NEW", h.viewModel.deviceStatus.value.remote!!.callsign)
        assertEquals(3700, h.viewModel.deviceStatus.value.remote!!.batteryMv)
        assertEquals(h.now, h.viewModel.deviceStatus.value.remote!!.receivedAt)
        assertEquals(2, h.transport.sendAttempts.size) // one envelope per request; deduped tap sent nothing
    }

    @Test
    fun requestPeerStatus_whenDisconnected_isRejected() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)

        h.viewModel.requestPeerStatus("VU2XYZ")
        assertFalse(h.viewModel.peerStatusRequestPending.value)
        assertTrue(h.transport.sendAttempts.isEmpty())
        assertEquals(listOf("Connect to a T-TWR node before asking for a status"), h.alerts)
    }

    @Test
    fun requestPeerStatus_writeFailure_clearsPendingAndAlerts() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        val requestId = "00000000000000aa"
        h.enqueueId(requestId)
        h.transport.sendResult = false

        h.viewModel.requestPeerStatus("VU2XYZ")

        assertFalse(h.viewModel.peerStatusRequestPending.value)
        assertEquals(1, h.transport.sendAttempts.size)
        assertEquals(listOf("Could not ask for the status: BLE write failed"), h.alerts)
        // The failed requestId is no longer awaited.
        h.emit(peerStatusJson(requestId = requestId))
        assertNull(h.viewModel.deviceStatus.value.remote)
    }

    @Test
    fun requestPeerStatus_failedMessageState_clearsPendingAndIgnoresLateResponse() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        val requestId = "00000000000000aa"
        h.enqueueId(requestId)

        h.viewModel.requestPeerStatus("VU2XYZ")
        assertTrue(h.viewModel.peerStatusRequestPending.value)

        // Intermediate states for the request id do not create a chat bubble or clear pending.
        h.emit(messageStateJson(requestId, "TRANSMITTING"))
        assertTrue(h.viewModel.peerStatusRequestPending.value)
        assertTrue(h.viewModel.messages.value.isEmpty())

        h.emit(messageStateJson(requestId, "FAILED", "PEER_NO_ACK"))
        assertFalse(h.viewModel.peerStatusRequestPending.value)
        assertTrue(h.viewModel.messages.value.isEmpty())
        assertEquals(listOf("Status request failed (PEER_NO_ACK)"), h.alerts)

        // A response for the failed request is ignored.
        h.emit(peerStatusJson(requestId = requestId))
        assertNull(h.viewModel.deviceStatus.value.remote)

        // A new request works afterwards.
        h.enqueueId("00000000000000ab")
        h.viewModel.requestPeerStatus("VU2XYZ")
        assertTrue(h.viewModel.peerStatusRequestPending.value)
    }

    @Test
    fun requestPeerStatus_timeoutReEnablesButton_andLateResponseIsStillAccepted() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        val requestId = "00000000000000aa"
        h.enqueueId(requestId)

        h.viewModel.requestPeerStatus("VU2XYZ")
        assertTrue(h.viewModel.peerStatusRequestPending.value)

        scheduler.advanceTimeBy(ChatViewModel.PEER_REQUEST_TIMEOUT_MS - 1)
        scheduler.runCurrent()
        assertTrue(h.viewModel.peerStatusRequestPending.value)
        assertTrue(h.alerts.isEmpty())

        scheduler.advanceTimeBy(1)
        scheduler.runCurrent()
        assertFalse(h.viewModel.peerStatusRequestPending.value)
        assertEquals(listOf("No answer from VU2XYZ yet; a late answer will still be shown"), h.alerts)

        // The late response for the timed-out request is still correlated and shown.
        h.emit(peerStatusJson(requestId = requestId, callsign = "VU2LAT"))
        assertFalse(h.viewModel.peerStatusRequestPending.value)
        assertEquals("VU2LAT", h.viewModel.deviceStatus.value.remote!!.callsign)
        assertEquals(requestId, h.viewModel.deviceStatus.value.remote!!.requestId)
    }

    @Test
    fun requestPeerStatus_pendingRequestsAreBounded_andOldestIsEvicted() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()
        val requestIds = (1..9).map { String.format("%016x", 0x100 + it) }
        requestIds.forEach { h.enqueueId(it) }

        // Issue 9 requests; each times out so the next one can be sent (ids stay outstanding).
        requestIds.forEach { id ->
            h.viewModel.requestPeerStatus("VU2XYZ")
            val sent = h.sentJson().last()
            assertEquals(id, sent.getString("requestId"))
            scheduler.advanceTimeBy(ChatViewModel.PEER_REQUEST_TIMEOUT_MS)
            scheduler.runCurrent()
            assertFalse(h.viewModel.peerStatusRequestPending.value)
        }
        assertEquals(9, h.transport.sendAttempts.size)

        // The first id was evicted from the bounded outstanding set: its response is ignored.
        h.emit(peerStatusJson(requestId = requestIds.first(), callsign = "VU2EVI"))
        assertNull(h.viewModel.deviceStatus.value.remote)

        // The most recent id is still awaited and accepted.
        h.emit(peerStatusJson(requestId = requestIds.last(), callsign = "VU2ACC"))
        assertEquals("VU2ACC", h.viewModel.deviceStatus.value.remote!!.callsign)
    }

    @Test
    fun disconnect_clearsPendingRequest_andLateResponseAfterDisconnectIsIgnored() = runTest(dispatcher) {
        val h = Harness()
        h.connectAndComeUp()
        val requestId = "00000000000000aa"
        h.enqueueId(requestId)
        h.viewModel.requestPeerStatus("VU2XYZ")
        assertTrue(h.viewModel.peerStatusRequestPending.value)

        // Connection drop reported by the transport.
        h.transport.becomeDisconnected()
        assertFalse(h.viewModel.peerStatusRequestPending.value)

        // Response arriving after the link dropped is no longer expected.
        h.emit(peerStatusJson(requestId = requestId))
        assertNull(h.viewModel.deviceStatus.value.remote)
    }

    // ------------------------------------------------------------------ malformed input / notices

    @Test
    fun invalidEnvelopes_areIgnoredWithAlertAndDoNotBreakLaterEvents() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)
        h.connectAndComeUp()

        h.emitBytes("not json".toByteArray())
        h.emitBytes(byteArrayOf(0x7B, 0xFF.toByte(), 0x7D))
        h.emit("""{"v":2,"type":"ERROR","code":"BUSY","message":"x"}""")
        h.emit("""{"v":1,"type":"INCOMING_TEXT","messageId":"0123456789abcdef","from":"VU2ABC","to":"ALL","text":"${"a".repeat(97)}"}""")
        h.emit("""{"v":1,"type":"MESSAGE_STATE","messageId":"0000000000000000","state":"DELIVERED"}""")

        assertTrue(h.viewModel.messages.value.isEmpty())
        assertNull(h.viewModel.nodeInfo.value)
        assertNull(h.viewModel.deviceStatus.value.local)
        assertTrue(h.transport.sendAttempts.isEmpty())
        assertEquals(5, h.alerts.size)
        assertTrue(h.alerts.all { it.startsWith("Ignored invalid data from node: ") })

        // A valid event afterwards is still processed normally.
        h.emit(errorJson("BUSY", "still alive"))
        assertEquals("Node error (BUSY): still alive", h.alerts.last())
    }

    @Test
    fun transportNotices_areSurfacedAsAlerts() = runTest(dispatcher) {
        val h = Harness()
        startCollectingAlerts(h, backgroundScope)

        h.transport.emitNotice("Bluetooth is turned off")
        h.transport.emitNotice("Connection lost")

        assertEquals(listOf("Bluetooth is turned off", "Connection lost"), h.alerts)
    }

    @Test
    fun onCleared_closesTransport() = runTest(dispatcher) {
        val h = Harness()
        assertFalse(h.transport.closed)

        val method = ChatViewModel::class.java.getDeclaredMethod("onCleared")
        method.isAccessible = true
        method.invoke(h.viewModel)

        assertTrue(h.transport.closed)
    }

    // ================================================================== test doubles + helpers

    private inner class Harness {
        val transport = FakeBleTransport()
        var now = 1_700_000_000_000L
        private val queuedIds = ArrayDeque<String>()
        private var defaultIdCounter = 0
        private val alertsList = mutableListOf<String>()
        val alerts: List<String> get() = alertsList.toList()

        val viewModel = ChatViewModel(
            transport = transport,
            clock = { now },
            idGenerator = {
                queuedIds.removeFirstOrNull() ?: String.format("%016x", ++defaultIdCounter)
            },
        )

        private var alertCollectorStarted = false

        fun startAlertCollection(scope: CoroutineScope, scheduler: TestCoroutineScheduler) {
            if (alertCollectorStarted) return
            alertCollectorStarted = true
            scope.launch(UnconfinedTestDispatcher(scheduler)) {
                viewModel.alerts.collect { alertsList += it }
            }
        }

        fun enqueueId(id: String) {
            queuedIds.addLast(id)
        }

        fun connectAndComeUp(
            address: String = "AA:BB:CC:DD:EE:01",
            name: String = "TWR-1A2B",
        ) {
            viewModel.connect(ScannedDevice(address, name, -55, 1_000L))
            transport.becomeConnected(address, name)
        }

        fun emit(json: String) = emitBytes(json.toByteArray(Charsets.UTF_8))

        fun emitBytes(bytes: ByteArray) {
            check(transport.envelopeChannel.trySend(bytes).isSuccess) { "envelope channel closed" }
        }

        /** JSON objects of every envelope passed to [BleTransport.sendEnvelope], in order. */
        fun sentJson(): List<JSONObject> = transport.sendAttempts.map { JSONObject(String(it, Charsets.UTF_8)) }
    }

    private fun startCollectingAlerts(h: Harness, scope: CoroutineScope) {
        h.startAlertCollection(scope, scheduler)
    }

    private class FakeBleTransport : BleTransport {
        val scanResultsFlow = MutableStateFlow<List<ScannedDevice>>(emptyList())
        override val scanResults: StateFlow<List<ScannedDevice>> = scanResultsFlow

        val isScanningFlow = MutableStateFlow(false)
        override val isScanning: StateFlow<Boolean> = isScanningFlow

        val connectionStateFlow = MutableStateFlow(BleConnectionState())
        override val connectionState: StateFlow<BleConnectionState> = connectionStateFlow

        val envelopeChannel = Channel<ByteArray>(Channel.UNLIMITED)
        override val incomingEnvelopes: Flow<ByteArray> = envelopeChannel.receiveAsFlow()

        private val noticeChannel = Channel<String>(Channel.UNLIMITED)
        override val notices: Flow<String> = noticeChannel.receiveAsFlow()

        var startScanCalls = 0
        var stopScanCalls = 0
        var disconnectCalls = 0
        var closed = false
        val connectCalls = mutableListOf<Pair<String, String?>>()

        /** Return value of [sendEnvelope] after the optional [sendGate]. */
        var sendResult = true

        /** If set, [sendEnvelope] throws this instead of writing. */
        var sendFailure: Exception? = null

        /** If set, [sendEnvelope] suspends on this deferred before recording / returning. */
        var sendGate: CompletableDeferred<Unit>? = null

        /** Every envelope passed to [sendEnvelope] (even if [sendResult] is false). */
        val sendAttempts = mutableListOf<ByteArray>()

        override fun startScan() {
            startScanCalls++
            isScanningFlow.value = true
        }

        override fun stopScan() {
            stopScanCalls++
            isScanningFlow.value = false
        }

        override fun connect(address: String, name: String?) {
            connectCalls += address to name
        }

        override fun disconnect() {
            disconnectCalls++
        }

        override suspend fun sendEnvelope(envelope: ByteArray): Boolean {
            sendGate?.await()
            sendFailure?.let { throw it }
            sendAttempts += envelope
            return sendResult
        }

        override fun close() {
            closed = true
        }

        fun emitNotice(text: String) {
            check(noticeChannel.trySend(text).isSuccess) { "notice channel closed" }
        }

        fun setPhase(phase: BleConnectionPhase, mtu: Int? = null) {
            connectionStateFlow.value = connectionStateFlow.value.copy(
                phase = phase,
                mtu = mtu ?: connectionStateFlow.value.mtu,
            )
        }

        fun becomeConnected(address: String, name: String?) {
            connectionStateFlow.value = BleConnectionState(
                phase = BleConnectionPhase.CONNECTED,
                address = address,
                deviceName = name,
                mtu = 247,
                message = null,
            )
        }

        fun becomeDisconnected() {
            connectionStateFlow.value = BleConnectionState()
        }
    }

    // ------------------------------------------------------------------ JSON fixtures

    private fun nodeReadyJson(
        callsign: String = "VU2ABC",
        ssid: Int = 0,
        firmwareVersion: String = "0.1.0",
        bleName: String = "TWR-1A2B",
    ): String =
        """{"v":1,"type":"NODE_READY","callsign":"$callsign","ssid":$ssid,"firmwareVersion":"$firmwareVersion","bleName":"$bleName","protocolVersion":1}"""

    private fun localStatusJson(): String =
        """{"v":1,"type":"LOCAL_STATUS","callsign":"VU2ABC","firmwareVersion":"0.1.0","bleState":"CONNECTED","radioState":"RX_IDLE","batteryMv":3900,"uptimeSeconds":120,"lastRxAgoSeconds":42}"""

    private fun messageStateJson(messageId: String, state: String, detail: String? = null): String {
        val detailField = if (detail == null) "" else ",\"detail\":${JSONObject.quote(detail)}"
        return """{"v":1,"type":"MESSAGE_STATE","messageId":"$messageId","state":"$state"$detailField}"""
    }

    private fun incomingTextJson(
        id: String = "0123456789abcdef",
        from: String = "VU2ABC",
        text: String = "Hello from peer",
    ): String =
        """{"v":1,"type":"INCOMING_TEXT","messageId":"$id","from":"$from","to":"ALL","text":${JSONObject.quote(text)}}"""

    private fun peerStatusJson(
        requestId: String,
        callsign: String = "VU2XYZ",
        batteryMv: Int = 3850,
        batteryPercent: Int? = 64,
        uptimeSeconds: Long = 300L,
        firmwareVersion: String = "0.1.0",
        radioState: String = "RX_IDLE",
    ): String {
        val percentField = if (batteryPercent == null) "" else ",\"batteryPercent\":$batteryPercent"
        return """{"v":1,"type":"PEER_STATUS","requestId":"$requestId","from":"$callsign","callsign":"$callsign","batteryMv":$batteryMv$percentField,"uptimeSeconds":$uptimeSeconds,"firmwareVersion":"$firmwareVersion","radioState":"$radioState"}"""
    }

    private fun errorJson(code: String, message: String): String =
        """{"v":1,"type":"ERROR","code":"$code","message":${JSONObject.quote(message)}}"""
}
