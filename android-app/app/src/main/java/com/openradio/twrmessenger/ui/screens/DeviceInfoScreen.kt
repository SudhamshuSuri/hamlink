package com.openradio.twrmessenger.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.openradio.twrmessenger.model.EVERYBODY
import com.openradio.twrmessenger.model.Station
import com.openradio.twrmessenger.ui.components.CallsignField
import com.openradio.twrmessenger.ui.components.ConnectionIndicator
import com.openradio.twrmessenger.ui.components.DeviceStatusCard
import com.openradio.twrmessenger.ui.components.NO_VALUE
import com.openradio.twrmessenger.ui.components.StatusRow
import com.openradio.twrmessenger.ui.components.bleIndicatorLevel
import com.openradio.twrmessenger.ui.components.bleStatusText
import com.openradio.twrmessenger.ui.components.formatDateTime
import com.openradio.twrmessenger.ui.components.formatUptime
import com.openradio.twrmessenger.ui.components.rfIndicatorLevel
import com.openradio.twrmessenger.viewmodel.ChatViewModel

@Composable
fun DeviceInfoScreen(viewModel: ChatViewModel) {
    val connection by viewModel.connectionState.collectAsStateWithLifecycle()
    val nodeInfo by viewModel.nodeInfo.collectAsStateWithLifecycle()
    val status by viewModel.deviceStatus.collectAsStateWithLifecycle()
    val requestPending by viewModel.peerStatusRequestPending.collectAsStateWithLifecycle()

    val local = status.local
    val remote = status.remote
    val connected = connection.isConnected

    // Default: the station of the open chat, else the last other station of this session.
    val chats by viewModel.chats.collectAsStateWithLifecycle()
    val activeChat by viewModel.activeChat.collectAsStateWithLifecycle()
    var station by rememberSaveable {
        mutableStateOf(
            activeChat.takeIf { it != EVERYBODY }
                ?: viewModel.messages.value.lastOrNull { it.from != null }?.from
                ?: chats.last().station.takeIf { it != EVERYBODY }.orEmpty(),
        )
    }

    // LOCAL NODE: LOCAL_STATUS is authoritative; NODE_READY fills identity fields before it arrives.
    val localCallsign = local?.callsign ?: nodeInfo?.callsign
    val localFirmware = local?.firmwareVersion ?: nodeInfo?.firmwareVersion
    val localBleStatus = buildString {
        append(bleStatusText(connection))
        if (connected) {
            connection.mtu?.let { append(" · MTU $it") }
            local?.bleState?.let { append(" · node $it") }
        }
    }
    val localRows = listOf(
        StatusRow("Callsign", localCallsign ?: NO_VALUE),
        StatusRow("BLE name", nodeInfo?.bleName ?: NO_VALUE),
        StatusRow("BLE status", localBleStatus),
        StatusRow("Radio state", local?.radioState ?: NO_VALUE),
        StatusRow("Battery voltage", local?.batteryMv?.let { "$it mV" } ?: NO_VALUE),
        StatusRow("Battery level", local?.batteryPercent?.let { "$it %" } ?: NO_VALUE),
        StatusRow("Uptime", formatUptime(local?.uptimeSeconds)),
        StatusRow("Firmware", localFirmware ?: NO_VALUE),
    )

    // OTHER STATION: only from PEER_STATUS; absent fields stay "—" (never fabricated).
    val remoteRadioState = remote?.radioState
    val remoteRows = listOf(
        StatusRow("Callsign", remote?.callsign ?: NO_VALUE),
        StatusRow("Radio state", remoteRadioState ?: NO_VALUE),
        StatusRow("Battery voltage", remote?.batteryMv?.let { "$it mV" } ?: NO_VALUE),
        StatusRow("Battery level", remote?.batteryPercent?.let { "$it %" } ?: NO_VALUE),
        StatusRow("Uptime", formatUptime(remote?.uptimeSeconds)),
        StatusRow("Firmware", remote?.firmwareVersion ?: NO_VALUE),
        StatusRow("Last status", remote?.let { formatDateTime(it.receivedAt) } ?: NO_VALUE),
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        Text(
            text = "Device Info",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Your T-TWR is connected over Bluetooth. The status of another station is fetched by radio " +
                "when you ask for it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))

        DeviceStatusCard(
            title = "YOUR T-TWR",
            subtitle = "Direct BLE connection",
            accent = MaterialTheme.colorScheme.primary,
            rows = localRows,
            badge = {
                ConnectionIndicator(
                    label = "BLE",
                    value = bleStatusText(connection),
                    level = bleIndicatorLevel(connection),
                )
            },
            footer = when {
                local != null -> "LOCAL_STATUS received ${formatDateTime(local.updatedAt)}" +
                    (local.lastRxAgoSeconds?.let { " · last RF RX $it s ago" } ?: "")
                connected -> "Waiting for LOCAL_STATUS from the node…"
                else -> "No LOCAL_STATUS received yet."
            },
        )

        Spacer(Modifier.height(14.dp))

        DeviceStatusCard(
            title = "OTHER STATION",
            subtitle = "Status relayed over RF",
            accent = MaterialTheme.colorScheme.tertiary,
            rows = remoteRows,
            badge = {
                ConnectionIndicator(
                    label = "RF",
                    value = remoteRadioState ?: "Unknown",
                    level = rfIndicatorLevel(remoteRadioState, connected),
                )
            },
            footer = if (remote != null) {
                "Last answer received; refreshed only when you ask again."
            } else {
                "No status received yet. Enter a callsign below and ask for it."
            },
        )

        Spacer(Modifier.height(14.dp))

        CallsignField(
            value = station,
            onValueChange = { station = it },
            label = "Callsign of the other station",
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { viewModel.requestPeerStatus(station) },
            enabled = connected && !requestPending && Station.parse(station) != null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (requestPending) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = LocalContentColor.current,
                )
                Spacer(Modifier.width(8.dp))
                Text("Waiting for the answer…")
            } else {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Ask for its status")
            }
        }
        if (!connected) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Connect to your T-TWR first.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
