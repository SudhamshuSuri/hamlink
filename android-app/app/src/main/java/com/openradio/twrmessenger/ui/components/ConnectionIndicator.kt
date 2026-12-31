package com.openradio.twrmessenger.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openradio.twrmessenger.ble.BleConnectionPhase
import com.openradio.twrmessenger.ble.BleConnectionState

enum class IndicatorLevel { OK, WARN, ERROR, OFF }

private val OkColor = Color(0xFF2FB37A)
private val WarnColor = Color(0xFFE0A32E)

/** Small status pill with a colored dot, e.g. "BLE Connected" or "RF RX_IDLE". */
@Composable
fun ConnectionIndicator(
    label: String,
    value: String,
    level: IndicatorLevel,
    modifier: Modifier = Modifier,
) {
    val dotColor = when (level) {
        IndicatorLevel.OK -> OkColor
        IndicatorLevel.WARN -> WarnColor
        IndicatorLevel.ERROR -> MaterialTheme.colorScheme.error
        IndicatorLevel.OFF -> MaterialTheme.colorScheme.outline
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Short app-side BLE status text for [state]. */
fun bleStatusText(state: BleConnectionState): String = when (state.phase) {
    BleConnectionPhase.DISCONNECTED -> "Disconnected"
    BleConnectionPhase.CONNECTING -> "Connecting…"
    BleConnectionPhase.DISCOVERING_SERVICES -> "Discovering services…"
    BleConnectionPhase.NEGOTIATING_MTU -> "Negotiating MTU…"
    BleConnectionPhase.SUBSCRIBING -> "Subscribing…"
    BleConnectionPhase.CONNECTED -> "Connected"
    BleConnectionPhase.RECONNECTING -> "Reconnecting…"
}

fun bleIndicatorLevel(state: BleConnectionState): IndicatorLevel = when (state.phase) {
    BleConnectionPhase.CONNECTED -> IndicatorLevel.OK
    BleConnectionPhase.DISCONNECTED -> if (state.message != null) IndicatorLevel.ERROR else IndicatorLevel.OFF
    else -> IndicatorLevel.WARN
}

/** RF link level derived from LOCAL_STATUS.radioState; offline when BLE is not connected. */
fun rfIndicatorLevel(radioState: String?, connected: Boolean): IndicatorLevel {
    if (!connected) return IndicatorLevel.OFF
    return when (radioState) {
        null -> IndicatorLevel.OFF
        "ERROR" -> IndicatorLevel.ERROR
        "TX_PENDING", "TX_ACTIVE", "WAITING_FOR_ACK", "PROCESSING_FRAME", "RX_FRAME", "BOOT", "BOARD_INIT", "RADIO_INIT" -> IndicatorLevel.WARN
        else -> IndicatorLevel.OK
    }
}
