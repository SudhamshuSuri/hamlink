package com.openradio.twrmessenger.protocol

import com.openradio.twrmessenger.model.MessageStatus
import com.openradio.twrmessenger.model.NodeConfigState

/** Validated node -> phone events of BLE_PROTOCOL.md §3.2, plus INFO (§3.4). */
sealed interface BleEvent {
    data class NodeReady(
        val callsign: String,
        val ssid: Int,
        val firmwareVersion: String,
        val bleName: String,
        val protocolVersion: Int,
    ) : BleEvent

    data class MessageState(
        val messageId: String,
        val state: MessageStatus,
        val detail: String?,
    ) : BleEvent

    data class IncomingText(
        val messageId: String,
        val from: String,
        val toEverybody: Boolean,
        val text: String,
    ) : BleEvent

    data class LocalStatus(
        val callsign: String,
        val firmwareVersion: String,
        val bleState: String,
        val radioState: String,
        val batteryMv: Int?,
        val batteryPercent: Int?,
        val uptimeSeconds: Long,
        val lastRxAgoSeconds: Long?,
    ) : BleEvent

    data class PeerStatus(
        val requestId: String,
        val from: String,
        val callsign: String,
        val batteryMv: Int,
        val batteryPercent: Int?,
        val uptimeSeconds: Long,
        val firmwareVersion: String,
        val radioState: String,
    ) : BleEvent

    data class Error(
        val code: String,
        val message: String,
    ) : BleEvent

    data class Config(val state: NodeConfigState) : BleEvent

    data class ConfigResult(val result: String, val detail: String?) : BleEvent

    data class Info(
        val callsign: String,
        val ssid: Int,
        val firmwareVersion: String,
        val bleName: String,
        val protocolVersion: Int,
    ) : BleEvent
}

sealed interface ParseResult<out T> {
    data class Success<T>(val value: T) : ParseResult<T>
    data class Failure(val reason: String) : ParseResult<Nothing>
}
