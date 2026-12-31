package com.openradio.twrmessenger.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.openradio.twrmessenger.ble.BleConnectionPhase
import com.openradio.twrmessenger.ble.BleConnectionState
import com.openradio.twrmessenger.ble.BlePermissions
import com.openradio.twrmessenger.ble.ScannedDevice
import com.openradio.twrmessenger.ui.components.ConnectionIndicator
import com.openradio.twrmessenger.ui.components.bleIndicatorLevel
import com.openradio.twrmessenger.ui.components.bleStatusText
import com.openradio.twrmessenger.viewmodel.ChatViewModel

@Composable
fun DeviceDiscoveryScreen(
    viewModel: ChatViewModel,
    onNavigateToChat: () -> Unit,
) {
    val context = LocalContext.current
    val devices by viewModel.scanResults.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val connection by viewModel.connectionState.collectAsStateWithLifecycle()

    var hasPermissions by remember { mutableStateOf(BlePermissions.hasAllPermissions(context)) }
    var scanAfterGrant by rememberSaveable { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasPermissions = BlePermissions.hasAllPermissions(context)
        if (hasPermissions && scanAfterGrant) {
            scanAfterGrant = false
            viewModel.startScan()
        }
    }

    // Re-check when returning to this screen (e.g. from system settings).
    LifecycleResumeEffect(Unit) {
        hasPermissions = BlePermissions.hasAllPermissions(context)
        onPauseOrDispose { }
    }

    DisposableEffect(Unit) {
        onDispose { viewModel.stopScan() }
    }

    fun requestScan() {
        if (BlePermissions.hasAllPermissions(context)) {
            hasPermissions = true
            viewModel.startScan()
        } else {
            scanAfterGrant = true
            permissionLauncher.launch(BlePermissions.requiredRuntimePermissions())
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
            Text(
                text = "Device Discovery",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Tap your own T-TWR to connect. Its name (TWR-XXXX) is on its display.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        ConnectionSummary(state = connection)

        if (!hasPermissions) {
            PermissionCard(
                onGrant = {
                    scanAfterGrant = true
                    permissionLauncher.launch(BlePermissions.requiredRuntimePermissions())
                },
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )
        }

        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { if (isScanning) viewModel.stopScan() else requestScan() },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        ) {
            Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (isScanning) "Stop scan" else "Scan for T-TWR nodes")
        }
        if (isScanning) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
            )
        }

        if (devices.isEmpty()) {
            EmptyDiscovery(isScanning = isScanning, hasPermissions = hasPermissions)
        } else {
            Spacer(Modifier.height(6.dp))
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(devices, key = { it.address }) { device ->
                    DeviceRow(
                        device = device,
                        connection = connection,
                        onClick = {
                            viewModel.connect(device)
                            onNavigateToChat()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectionSummary(state: BleConnectionState, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ConnectionIndicator(
                label = "BLE",
                value = bleStatusText(state),
                level = bleIndicatorLevel(state),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.deviceName ?: "No node selected",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val detail = when {
                    state.phase == BleConnectionPhase.CONNECTED ->
                        "${state.address ?: "—"} · MTU ${state.mtu ?: 23}"
                    state.message != null && state.address == null -> state.message
                    state.address != null -> state.message ?: state.address
                    else -> "Tap a discovered node to connect"
                }
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (state.isBusy) {
                Spacer(Modifier.width(8.dp))
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }
    }
}

@Composable
private fun PermissionCard(onGrant: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Bluetooth permission required",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "TWR Messenger needs Nearby devices permission (Android 12+) or Location permission " +
                    "(Android 8–11) to scan for and connect to your T-TWR node. No other permissions are used.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            TextButton(onClick = onGrant) {
                Text("Grant permission", color = MaterialTheme.colorScheme.onErrorContainer, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun EmptyDiscovery(isScanning: Boolean, hasPermissions: Boolean) {
    Box(
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = when {
                isScanning -> "Scanning for T-TWR nodes…\nMake sure the node is powered on and advertising."
                !hasPermissions -> "Grant Bluetooth permission, then tap Scan."
                else -> "No T-TWR nodes found yet.\nTap Scan to look for nearby nodes."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun DeviceRow(
    device: ScannedDevice,
    connection: BleConnectionState,
    onClick: () -> Unit,
) {
    val isActive = connection.address == device.address &&
        connection.phase != BleConnectionPhase.DISCONNECTED
    val isConnected = isActive && connection.isConnected

    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isActive) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name ?: "TWR node",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = device.address,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (isActive) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = bleStatusText(connection),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            RssiIndicator(rssi = device.rssi)
            Spacer(Modifier.width(12.dp))
            when {
                isConnected -> Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = "Connected",
                    tint = Color(0xFF2FB37A),
                    modifier = Modifier.size(22.dp),
                )
                isActive && connection.isBusy -> CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                )
            }
        }
    }
}

/** Four-bar RSSI indicator plus the raw dBm value reported by the scanner. */
@Composable
private fun RssiIndicator(rssi: Int, modifier: Modifier = Modifier) {
    val bars = when {
        rssi >= -60 -> 4
        rssi >= -75 -> 3
        rssi >= -90 -> 2
        else -> 1
    }
    val activeColor = when (bars) {
        4, 3 -> Color(0xFF2FB37A)
        2 -> Color(0xFFE0A32E)
        else -> MaterialTheme.colorScheme.error
    }
    Column(modifier = modifier, horizontalAlignment = Alignment.End) {
        Row(
            modifier = Modifier.height(18.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            for (bar in 1..4) {
                Box(
                    modifier = Modifier
                        .padding(horizontal = 1.dp)
                        .width(4.dp)
                        .height((4 + bar * 3).dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(if (bar <= bars) activeColor else MaterialTheme.colorScheme.outlineVariant)
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = "$rssi dBm",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
