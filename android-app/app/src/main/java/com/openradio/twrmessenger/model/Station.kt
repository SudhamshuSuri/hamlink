package com.openradio.twrmessenger.model

/** Addressee used by BLE_PROTOCOL.md §3 for messages to all stations on the frequency. */
const val EVERYBODY = "ALL"

/** Callsign rules shared by addresses and settings. */
object Station {
    /** 3-6 capital letters and digits with at least one of each, like the firmware's isStationCallsign(). */
    fun isCallsign(value: String): Boolean = value.length in 3..6 &&
        value.all { it in 'A'..'Z' || it in '0'..'9' } &&
        value.any { it in 'A'..'Z' } && value.any { it in '0'..'9' }

    /** Turns user input into "VU2ABC" or "VU2ABC-7", or returns null if it is not a station. */
    fun parse(input: String): String? {
        val parts = input.trim().uppercase().split('-')
        if (parts.size > 2 || !isCallsign(parts[0])) return null
        if (parts.size == 1) return parts[0]
        if (parts[1].length !in 1..2 || !parts[1].all { it in '0'..'9' }) return null
        val ssid = parts[1].toInt()
        return when (ssid) {
            0 -> parts[0]
            in 1..15 -> "${parts[0]}-$ssid"
            else -> null
        }
    }
}

/** One entry of the chat selector: [EVERYBODY] or a station. */
data class Chat(val station: String, val unread: Int)
