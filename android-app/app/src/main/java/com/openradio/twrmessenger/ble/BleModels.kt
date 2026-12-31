package com.openradio.twrmessenger.ble

/** A nearby T-TWR node found during a BLE scan. [address] is the device MAC identifier. */
data class ScannedDevice(
    val address: String,
    val name: String?,
    val rssi: Int,
    val lastSeenAt: Long,
)

enum class BleConnectionPhase {
    DISCONNECTED,
    CONNECTING,
    DISCOVERING_SERVICES,
    NEGOTIATING_MTU,
    SUBSCRIBING,
    CONNECTED,
    RECONNECTING,
}

/** BLE link state exposed to the UI and ViewModel. */
data class BleConnectionState(
    val phase: BleConnectionPhase = BleConnectionPhase.DISCONNECTED,
    val address: String? = null,
    val deviceName: String? = null,
    val mtu: Int? = null,
    /** Human-readable reason when a connection attempt failed or was lost. */
    val message: String? = null,
) {
    val isConnected: Boolean get() = phase == BleConnectionPhase.CONNECTED
    val isBusy: Boolean
        get() = phase == BleConnectionPhase.CONNECTING ||
            phase == BleConnectionPhase.DISCOVERING_SERVICES ||
            phase == BleConnectionPhase.NEGOTIATING_MTU ||
            phase == BleConnectionPhase.SUBSCRIBING ||
            phase == BleConnectionPhase.RECONNECTING
}
