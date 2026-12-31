package com.openradio.twrmessenger.model

/**
 * Delivery states defined by BLE_PROTOCOL.md §3.3 and RADIO_PROTOCOL.md §6.1.
 * [wireName] is the exact value used in MESSAGE_STATE envelopes, [label] is the UI text.
 */
enum class MessageStatus(val wireName: String, val label: String) {
    QUEUED("QUEUED", "Queued"),
    TRANSMITTING("TRANSMITTING", "Transmitting"),
    RF_RECEIVED("RF_RECEIVED", "Radio received"),
    AWAITING_PHONE("AWAITING_PHONE", "Waiting for receiving phone"),
    DELIVERED("DELIVERED", "Delivered"),
    FAILED("FAILED", "Failed"),
    /** Final state of a message to everybody: transmitted, nobody confirms it. */
    SENT("SENT", "Sent"),
    ;

    val isTerminal: Boolean
        get() = this == DELIVERED || this == FAILED || this == SENT

    companion object {
        fun fromWire(value: String): MessageStatus? = entries.firstOrNull { it.wireName == value }
    }
}
