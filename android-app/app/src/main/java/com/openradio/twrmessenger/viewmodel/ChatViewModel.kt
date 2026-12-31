package com.openradio.twrmessenger.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.openradio.twrmessenger.ble.BleConnectionPhase
import com.openradio.twrmessenger.ble.BleManager
import com.openradio.twrmessenger.ble.BleConnectionState
import com.openradio.twrmessenger.ble.BleTransport
import com.openradio.twrmessenger.ble.ScannedDevice
import com.openradio.twrmessenger.data.DeviceRepository
import com.openradio.twrmessenger.data.MessageRepository
import com.openradio.twrmessenger.model.Chat
import com.openradio.twrmessenger.model.ConfigSaveState
import com.openradio.twrmessenger.model.DeviceStatus
import com.openradio.twrmessenger.model.EVERYBODY
import com.openradio.twrmessenger.model.LocalStatus
import com.openradio.twrmessenger.model.Message
import com.openradio.twrmessenger.model.MessageStatus
import com.openradio.twrmessenger.model.NodeConfig
import com.openradio.twrmessenger.model.NodeConfigState
import com.openradio.twrmessenger.model.NodeInfo
import com.openradio.twrmessenger.model.PeerStatus
import com.openradio.twrmessenger.model.Station
import com.openradio.twrmessenger.protocol.BleEvent
import com.openradio.twrmessenger.protocol.BleProtocol
import com.openradio.twrmessenger.protocol.ParseResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Single shared ViewModel for the whole app: BLE connection/discovery state, chat messages,
 * local & remote node status and all BLE_PROTOCOL.md event handling.
 *
 * It talks to the BLE layer only through [BleTransport], so JVM tests can use a fake transport.
 */
class ChatViewModel(
    private val transport: BleTransport,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { BleProtocol.generateId() },
) : ViewModel() {

    private val messageRepository = MessageRepository()
    private val deviceRepository = DeviceRepository()

    private val alertChannel = Channel<String>(Channel.UNLIMITED)

    /** One-shot user-facing messages (errors, connection notices) for the snackbar. */
    val alerts: Flow<String> = alertChannel.receiveAsFlow()

    val scanResults: StateFlow<List<ScannedDevice>> = transport.scanResults
    val isScanning: StateFlow<Boolean> = transport.isScanning
    val connectionState: StateFlow<BleConnectionState> = transport.connectionState
    val messages: StateFlow<List<Message>> = messageRepository.messages

    private val _chats = MutableStateFlow(listOf(Chat(EVERYBODY, 0)))
    /** All conversations of this session; the first one is always the chat with everybody. */
    val chats: StateFlow<List<Chat>> = _chats.asStateFlow()

    private val _activeChat = MutableStateFlow(EVERYBODY)
    /** The conversation on screen. [sendMessage] sends to it. */
    val activeChat: StateFlow<String> = _activeChat.asStateFlow()

    val nodeInfo: StateFlow<NodeInfo?> = deviceRepository.nodeInfo
    val deviceStatus: StateFlow<DeviceStatus> = deviceRepository.status

    val nodeConfig: StateFlow<NodeConfigState?> = deviceRepository.nodeConfig

    private val _configSaveState = MutableStateFlow(ConfigSaveState.IDLE)
    val configSaveState: StateFlow<ConfigSaveState> = _configSaveState.asStateFlow()

    private val _peerStatusRequestPending = MutableStateFlow(false)
    val peerStatusRequestPending: StateFlow<Boolean> = _peerStatusRequestPending.asStateFlow()

    // ---- App-session state (cleared only when the process/ViewModel dies) ----
    /** INCOMING_TEXT ids for which PHONE_DELIVERY_RECEIPT was written and acknowledged in this session. */
    private val receiptsSent = HashSet<String>()
    private val receiptsInFlight = HashSet<String>()
    /** REQUEST_PEER_STATUS ids issued in this session that have not been answered yet (bounded). */
    private val outstandingPeerRequests = LinkedHashSet<String>()
    private var pendingPeerRequestId: String? = null
    private var peerRequestTimeoutJob: Job? = null

    init {
        viewModelScope.launch {
            transport.incomingEnvelopes.collect { envelope -> handleEnvelope(envelope) }
        }
        viewModelScope.launch {
            transport.notices.collect { notice -> showAlert(notice) }
        }
        viewModelScope.launch {
            transport.connectionState.collect { state ->
                if (state.phase != BleConnectionPhase.CONNECTED) {
                    // A pending peer-status request cannot be answered while the link is down.
                    clearPeerRequestState()
                    // The node restarts after saving; read its settings again once it is back.
                    deviceRepository.setNodeConfig(null)
                    _configSaveState.value = ConfigSaveState.IDLE
                }
            }
        }
    }

    // ------------------------------------------------------------------ discovery / connection

    fun startScan() {
        transport.startScan()
    }

    fun stopScan() {
        transport.stopScan()
    }

    /** Connects to [device]. Tapping the node we are already connected/connecting to is a no-op. */
    fun connect(device: ScannedDevice) {
        val state = connectionState.value
        val alreadyOnIt = state.address == device.address &&
            state.phase != BleConnectionPhase.DISCONNECTED &&
            state.phase != BleConnectionPhase.RECONNECTING
        if (alreadyOnIt) return
        clearPeerRequestState()
        deviceRepository.reset()
        transport.connect(device.address, device.name)
    }

    fun disconnect() {
        clearPeerRequestState()
        transport.disconnect()
    }

    // ------------------------------------------------------------------ chat

    /**
     * Shows the conversation with [input] (a callsign typed by the user or [EVERYBODY]).
     * Returns false (and shows an alert) if that is not another station.
     */
    fun openChat(input: String): Boolean {
        val station = if (input == EVERYBODY) EVERYBODY else otherStation(input) ?: return false
        _chats.update { list ->
            if (list.any { it.station == station }) {
                list.map { if (it.station == station) it.copy(unread = 0) else it }
            } else {
                list + Chat(station, 0)
            }
        }
        _activeChat.value = station
        return true
    }

    private fun otherStation(input: String): String? {
        val station = Station.parse(input)
        val own = deviceStatus.value.local?.callsign ?: nodeInfo.value?.callsign
        when (station) {
            null -> showAlert("Enter a callsign such as VU2ABC or VU2ABC-7")
            own -> showAlert("$station is your own station")
            else -> return station
        }
        return null
    }

    private fun countUnread(chat: String) {
        if (chat == _activeChat.value) return
        _chats.update { list ->
            if (list.any { it.station == chat }) {
                list.map { if (it.station == chat) it.copy(unread = it.unread + 1) else it }
            } else {
                list + Chat(chat, 1)
            }
        }
    }

    /**
     * Validates [text], adds an optimistic QUEUED outgoing bubble to the [activeChat] and writes SEND_TEXT.
     * Returns false (and shows an alert) if the message cannot be sent.
     */
    fun sendMessage(text: String): Boolean {
        if (connectionState.value.phase != BleConnectionPhase.CONNECTED) {
            showAlert("Not connected to a T-TWR node")
            return false
        }
        val validationError = BleProtocol.textValidationError(text)
        if (validationError != null) {
            showAlert(validationError)
            return false
        }
        val messageId = idGenerator()
        val to = _activeChat.value
        messageRepository.addOutgoing(messageId, text, to, clock())
        viewModelScope.launch {
            val envelope = try {
                BleProtocol.encodeSendText(messageId, to, text)
            } catch (e: IllegalArgumentException) {
                messageRepository.markSendFailed(messageId, "ENCODE_FAILED")
                showAlert("Message could not be encoded: ${e.message}")
                return@launch
            }
            if (!sendSafely(envelope)) {
                messageRepository.markSendFailed(messageId, "BLE_WRITE_FAILED")
                showAlert("Message not sent: BLE write failed")
            }
        }
        return true
    }

    /**
     * Sends PHONE_DELIVERY_RECEIPT at most once per app session per messageId once the write has
     * been acknowledged. Not marked as sent when the write fails, so a node replay after
     * reconnect triggers another attempt.
     */
    private fun sendReceiptIfNeeded(messageId: String) {
        if (messageId in receiptsSent || messageId in receiptsInFlight) return
        receiptsInFlight.add(messageId)
        viewModelScope.launch {
            val envelope = try {
                BleProtocol.encodePhoneDeliveryReceipt(messageId)
            } catch (e: IllegalArgumentException) {
                receiptsInFlight.remove(messageId)
                return@launch
            }
            val sent = sendSafely(envelope)
            receiptsInFlight.remove(messageId)
            if (sent) receiptsSent.add(messageId)
        }
    }

    // ------------------------------------------------------------------ peer status request

    /** Asks the station [input] for its status over RF; one request is pending at a time (20 s UI timeout, late replies still accepted). */
    fun requestPeerStatus(input: String) {
        if (connectionState.value.phase != BleConnectionPhase.CONNECTED) {
            showAlert("Connect to a T-TWR node before asking for a status")
            return
        }
        if (_peerStatusRequestPending.value) return
        val station = otherStation(input) ?: return

        val requestId = idGenerator()
        while (outstandingPeerRequests.size >= MAX_OUTSTANDING_PEER_REQUESTS) {
            outstandingPeerRequests.remove(outstandingPeerRequests.first())
        }
        outstandingPeerRequests.add(requestId)
        pendingPeerRequestId = requestId
        _peerStatusRequestPending.value = true

        peerRequestTimeoutJob?.cancel()
        peerRequestTimeoutJob = viewModelScope.launch {
            delay(PEER_REQUEST_TIMEOUT_MS)
            if (pendingPeerRequestId == requestId) {
                pendingPeerRequestId = null
                _peerStatusRequestPending.value = false
                showAlert("No answer from $station yet; a late answer will still be shown")
            }
        }

        viewModelScope.launch {
            if (!sendSafely(BleProtocol.encodeRequestPeerStatus(requestId, station))) {
                outstandingPeerRequests.remove(requestId)
                if (pendingPeerRequestId == requestId) {
                    peerRequestTimeoutJob?.cancel()
                    peerRequestTimeoutJob = null
                    pendingPeerRequestId = null
                    _peerStatusRequestPending.value = false
                }
                showAlert("Could not ask for the status: BLE write failed")
            }
        }
    }

    // ------------------------------------------------------------------ node settings

    /** Asks the node for its settings; the answer arrives in [nodeConfig]. */
    fun loadNodeConfig() {
        if (connectionState.value.phase != BleConnectionPhase.CONNECTED) return
        viewModelScope.launch {
            if (!sendSafely(BleProtocol.encodeGetConfig())) showAlert("Could not read the node settings")
        }
    }

    /** Proposes [config] to the node, which saves it after a button press on the board. */
    fun saveNodeConfig(config: NodeConfig) {
        val problem = config.problem()
        when {
            connectionState.value.phase != BleConnectionPhase.CONNECTED -> showAlert("Not connected to a T-TWR node")
            problem != null -> showAlert(problem)
            _configSaveState.value != ConfigSaveState.IDLE -> Unit
            else -> {
                _configSaveState.value = ConfigSaveState.SENDING
                viewModelScope.launch {
                    if (!sendSafely(BleProtocol.encodeSetConfig(config))) {
                        _configSaveState.value = ConfigSaveState.IDLE
                        showAlert("Settings not sent: BLE write failed")
                    }
                }
            }
        }
    }

    private fun handleConfigResult(event: BleEvent.ConfigResult) {
        _configSaveState.value = when (event.result) {
            "PRESS_BUTTON" -> ConfigSaveState.PRESS_BUTTON
            "SAVED" -> ConfigSaveState.SAVED
            else -> ConfigSaveState.IDLE
        }
        when (event.result) {
            "SAVED" -> showAlert("Settings saved, the T-TWR is restarting")
            "TIMEOUT" -> showAlert("Not saved: the button on the T-TWR was not pressed")
            "INVALID", "BUSY", "STORAGE_ERROR" -> showAlert("Not saved: ${event.detail ?: event.result}")
        }
    }

    private fun clearPeerRequestState() {
        peerRequestTimeoutJob?.cancel()
        peerRequestTimeoutJob = null
        pendingPeerRequestId = null
        outstandingPeerRequests.clear()
        _peerStatusRequestPending.value = false
    }

    // ------------------------------------------------------------------ incoming envelopes

    private fun handleEnvelope(envelope: ByteArray) {
        when (val parsed = BleProtocol.parseEvent(envelope)) {
            is ParseResult.Failure -> showAlert("Ignored invalid data from node: ${parsed.reason}")
            is ParseResult.Success -> handleEvent(parsed.value)
        }
    }

    private fun handleEvent(event: BleEvent) {
        when (event) {
            is BleEvent.NodeReady -> deviceRepository.setNodeInfo(
                NodeInfo(
                    callsign = event.callsign,
                    ssid = event.ssid,
                    firmwareVersion = event.firmwareVersion,
                    bleName = event.bleName,
                    protocolVersion = event.protocolVersion,
                )
            )

            is BleEvent.Info -> deviceRepository.setNodeInfo(
                NodeInfo(
                    callsign = event.callsign,
                    ssid = event.ssid,
                    firmwareVersion = event.firmwareVersion,
                    bleName = event.bleName,
                    protocolVersion = event.protocolVersion,
                )
            )

            is BleEvent.MessageState -> handleMessageState(event)

            is BleEvent.IncomingText -> {
                // Dedupe by messageId (replays after reconnect never add a second bubble).
                val chat = if (event.toEverybody) EVERYBODY else event.from
                if (messageRepository.addIncoming(event.messageId, event.from, event.text, chat, clock())) {
                    countUnread(chat)
                }
                // Send (or retry, if a previous attempt was not confirmed) the receipt. For messages to
                // everybody it stays between phone and node.
                sendReceiptIfNeeded(event.messageId)
            }

            is BleEvent.LocalStatus -> deviceRepository.setLocalStatus(
                LocalStatus(
                    callsign = event.callsign,
                    firmwareVersion = event.firmwareVersion,
                    bleState = event.bleState,
                    radioState = event.radioState,
                    batteryMv = event.batteryMv,
                    batteryPercent = event.batteryPercent,
                    uptimeSeconds = event.uptimeSeconds,
                    lastRxAgoSeconds = event.lastRxAgoSeconds,
                    updatedAt = clock(),
                )
            )

            is BleEvent.PeerStatus -> handlePeerStatus(event)

            is BleEvent.Config -> deviceRepository.setNodeConfig(event.state)

            is BleEvent.ConfigResult -> handleConfigResult(event)

            is BleEvent.Error -> handleNodeError(event)
        }
    }

    private fun handleMessageState(event: BleEvent.MessageState) {
        // MESSAGE_STATE may also report progress of an outgoing REQUEST_PEER_STATUS (id == requestId).
        if (event.messageId in outstandingPeerRequests) {
            if (event.state == MessageStatus.FAILED) {
                outstandingPeerRequests.remove(event.messageId)
                if (pendingPeerRequestId == event.messageId) {
                    peerRequestTimeoutJob?.cancel()
                    peerRequestTimeoutJob = null
                    pendingPeerRequestId = null
                    _peerStatusRequestPending.value = false
                    val detail = event.detail?.let { " ($it)" } ?: ""
                    showAlert("Status request failed$detail")
                }
            }
            return
        }
        // Unknown ids, incoming bubbles and terminal bubbles are ignored by the repository.
        messageRepository.applyMessageState(event.messageId, event.state, event.detail)
    }

    private fun handlePeerStatus(event: BleEvent.PeerStatus) {
        // RADIO_PROTOCOL.md §6.3: responses with unknown requestIds are ignored.
        if (!outstandingPeerRequests.remove(event.requestId)) return
        if (pendingPeerRequestId == event.requestId) {
            peerRequestTimeoutJob?.cancel()
            peerRequestTimeoutJob = null
            pendingPeerRequestId = null
            _peerStatusRequestPending.value = false
        }
        deviceRepository.setPeerStatus(
            PeerStatus(
                requestId = event.requestId,
                callsign = event.from,
                batteryMv = event.batteryMv,
                batteryPercent = event.batteryPercent,
                uptimeSeconds = event.uptimeSeconds,
                firmwareVersion = event.firmwareVersion,
                radioState = event.radioState,
                receivedAt = clock(),
            )
        )
    }

    private fun handleNodeError(event: BleEvent.Error) {
        if (_configSaveState.value == ConfigSaveState.SENDING) {
            // The node answered the settings command, not a text.
            _configSaveState.value = ConfigSaveState.IDLE
            showAlert("Not saved: ${event.message.ifBlank { event.code }}")
            return
        }
        // ERROR carries no messageId. QUEUE_FULL / INVALID_MESSAGE / BUSY / fragment or internal
        // failures reject the command currently being processed, so attribute them to the oldest
        // outgoing text that has not received any MESSAGE_STATE yet.
        when (event.code) {
            "QUEUE_FULL", "INVALID_MESSAGE", "BUSY", "FRAGMENT_ERROR", "INTERNAL_ERROR" ->
                messageRepository.failOldestUnconfirmed(event.code)
        }
        val text = event.message.takeIf { it.isNotBlank() } ?: event.code
        showAlert("Node error (${event.code}): $text")
    }

    // ------------------------------------------------------------------ helpers

    private suspend fun sendSafely(envelope: ByteArray): Boolean = try {
        transport.sendEnvelope(envelope)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    private fun showAlert(message: String) {
        alertChannel.trySend(message)
    }

    override fun onCleared() {
        transport.close()
    }

    companion object {
        /** How long the "waiting for peer" UI state lasts before the button is re-enabled. */
        const val PEER_REQUEST_TIMEOUT_MS = 20_000L
        private const val MAX_OUTSTANDING_PEER_REQUESTS = 8

        fun factory(context: Context): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                ChatViewModel(BleManager(context.applicationContext))
            }
        }
    }
}
