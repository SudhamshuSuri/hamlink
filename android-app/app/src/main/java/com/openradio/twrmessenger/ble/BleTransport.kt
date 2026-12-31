package com.openradio.twrmessenger.ble

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Abstraction over the BLE central role so the ViewModel can be driven by a fake transport
 * in JVM unit tests. The production implementation is [BleManager] (native Android BLE APIs).
 */
interface BleTransport {
    val scanResults: StateFlow<List<ScannedDevice>>
    val isScanning: StateFlow<Boolean>
    val connectionState: StateFlow<BleConnectionState>

    /** Complete, reassembled envelopes received from the node (EVENT notifications). */
    val incomingEnvelopes: Flow<ByteArray>

    /** User-facing transport notices (Bluetooth off, missing service, lost connection, ...). */
    val notices: Flow<String>

    fun startScan()
    fun stopScan()

    /** Starts connecting to the T-TWR node with the given MAC [address]. Stops any active scan. */
    fun connect(address: String, name: String?)
    fun disconnect()

    /**
     * Fragments [envelope] per BLE_PROTOCOL.md §2 and writes every fragment with Write With
     * Response, waiting for each acknowledgement before the next fragment. Returns true only if
     * the whole envelope was written and acknowledged. Returns false if disconnected, if the
     * envelope is invalid, or if a write fails / times out.
     */
    suspend fun sendEnvelope(envelope: ByteArray): Boolean

    /** Stops scanning, disconnects and cancels reconnection attempts. Not reusable afterwards. */
    fun close()
}
