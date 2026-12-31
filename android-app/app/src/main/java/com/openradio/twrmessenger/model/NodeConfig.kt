package com.openradio.twrmessenger.model

import java.util.Locale
import kotlin.math.roundToLong

/** Settings of a node (BLE_PROTOCOL.md §3.5). The node checks them again; it has the last word. */
data class NodeConfig(
    val callsign: String,
    val ssid: Int,
    val freqHz: Long,
    val lowPower: Boolean,
    val txEnable: Boolean,
    /** Transmit audio level in 1/1000 of full scale. */
    val drive: Int,
    val volume: Int,
) {
    /** Short reason why the node would reject these settings, or null. */
    fun problem(): String? = when {
        !Station.isCallsign(callsign) -> "Your callsign must be 3-6 letters and digits"
        ssid !in 0..15 -> "SSID must be 0-15"
        freqHz !in MIN_FREQ_HZ..MAX_FREQ_HZ -> "Frequency must be 144-146 MHz"
        freqHz % STEP_HZ != 0L -> "Frequency must be a multiple of 12.5 kHz"
        drive !in 1..1000 -> "Audio level must be 1-1000"
        volume !in 1..8 -> "Receive volume must be 1-8"
        else -> null
    }

    val inSatelliteSegment: Boolean get() = freqHz in SATELLITE_FROM_HZ..MAX_FREQ_HZ

    companion object {
        const val MIN_FREQ_HZ = 144_000_000L
        const val MAX_FREQ_HZ = 146_000_000L
        /** IARU Region 3 band plan: 145.8-146 MHz is the satellite segment. */
        const val SATELLITE_FROM_HZ = 145_800_000L
        private const val STEP_HZ = 12_500L

        /** "144.9125" -> 144912500, null if it is not a number. */
        fun parseMhz(text: String): Long? = text.trim().replace(',', '.').toDoubleOrNull()
            ?.takeIf { it in 0.0..1000.0 }?.let { (it * 1_000_000).roundToLong() }

        fun formatMhz(hz: Long): String = String.format(Locale.ROOT, "%.4f", hz / 1_000_000.0)
    }
}

/** What the node reported about its settings. */
data class NodeConfigState(
    val config: NodeConfig,
    /** APP = saved from the app, BUILD = compiled in, NONE = never configured. */
    val source: String,
    /** Why the node does not transmit, or null if it may. */
    val txBlocked: String?,
)

enum class ConfigSaveState { IDLE, SENDING, PRESS_BUTTON, SAVED }
