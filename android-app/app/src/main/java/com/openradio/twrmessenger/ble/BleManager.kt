package com.openradio.twrmessenger.ble

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Production [BleTransport]: combines [BleScanner] (discovery) and [BleGattClient] (connection,
 * fragmentation, reassembly). Owns a scope tied to the ViewModel lifetime via [close].
 */
class BleManager(context: Context) : BleTransport {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _scanResults = MutableStateFlow<List<ScannedDevice>>(emptyList())
    override val scanResults: StateFlow<List<ScannedDevice>> = _scanResults.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    override val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val noticeChannel = Channel<String>(Channel.UNLIMITED)
    override val notices: Flow<String> = noticeChannel.receiveAsFlow()

    private val gattClient = BleGattClient(appContext, scope)
    override val connectionState: StateFlow<BleConnectionState> = gattClient.connectionState
    override val incomingEnvelopes: Flow<ByteArray> = gattClient.incomingEnvelopes

    private val scanner = BleScanner(
        context = appContext,
        scope = scope,
        onDeviceFound = { device ->
            // Keep one entry per MAC, refreshing name/RSSI, strongest signal first.
            _scanResults.update { current ->
                (current.filterNot { it.address == device.address } + device).sortedByDescending { it.rssi }
            }
        },
        onScanStateChanged = { scanning -> _isScanning.value = scanning },
        onError = { message -> noticeChannel.trySend(message) },
    )

    init {
        scope.launch {
            gattClient.notices.collect { message -> noticeChannel.trySend(message) }
        }
    }

    override fun startScan() {
        _scanResults.value = emptyList()
        scanner.start()
    }

    override fun stopScan() {
        scanner.stop()
    }

    override fun connect(address: String, name: String?) {
        scanner.stop()
        gattClient.connect(address, name)
    }

    override fun disconnect() {
        gattClient.disconnect()
    }

    override suspend fun sendEnvelope(envelope: ByteArray): Boolean = gattClient.sendEnvelope(envelope)

    override fun close() {
        scanner.stop()
        gattClient.disconnect()
        scope.cancel()
    }
}
