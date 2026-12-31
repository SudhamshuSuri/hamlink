package com.openradio.twrmessenger.ble

import java.util.UUID

/** GATT identifiers from BLE_PROTOCOL.md §1. */
object BleUuids {
    val SERVICE: UUID = UUID.fromString("7d2b0001-7a5e-4e6b-9f68-8c0d5a2b0000")
    val COMMAND: UUID = UUID.fromString("7d2b0002-7a5e-4e6b-9f68-8c0d5a2b0000")
    val EVENT: UUID = UUID.fromString("7d2b0003-7a5e-4e6b-9f68-8c0d5a2b0000")
    val STATUS: UUID = UUID.fromString("7d2b0004-7a5e-4e6b-9f68-8c0d5a2b0000")
    val INFO: UUID = UUID.fromString("7d2b0005-7a5e-4e6b-9f68-8c0d5a2b0000")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val TWR_NAME_PREFIX = "TWR-"
}
