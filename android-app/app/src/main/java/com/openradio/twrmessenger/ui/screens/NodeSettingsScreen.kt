package com.openradio.twrmessenger.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.openradio.twrmessenger.model.ConfigSaveState
import com.openradio.twrmessenger.model.NodeConfig
import com.openradio.twrmessenger.model.NodeConfigState
import com.openradio.twrmessenger.ui.components.CallsignField
import com.openradio.twrmessenger.viewmodel.ChatViewModel

/** Station and radio settings of the connected node. Saving needs a button press on the board. */
@Composable
fun NodeSettingsScreen(viewModel: ChatViewModel) {
    val connection by viewModel.connectionState.collectAsStateWithLifecycle()
    val state by viewModel.nodeConfig.collectAsStateWithLifecycle()
    val saveState by viewModel.configSaveState.collectAsStateWithLifecycle()

    LaunchedEffect(connection.isConnected) {
        if (connection.isConnected) viewModel.loadNodeConfig()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Node settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        val current = state
        when {
            !connection.isConnected -> Hint("Connect to a T-TWR node to see and change its settings.")
            current == null -> Hint("Reading settings from the node…")
            else -> SettingsForm(current, saveState, viewModel::saveNodeConfig)
        }
    }
}

@Composable
private fun SettingsForm(current: NodeConfigState, saveState: ConfigSaveState, onSave: (NodeConfig) -> Unit) {
    val c = current.config
    // A node that was never configured reports placeholders; show empty fields instead.
    val fresh = current.source == "NONE"
    var callsign by rememberSaveable(current) { mutableStateOf(if (fresh) "" else c.callsign) }
    var ssid by rememberSaveable(current) { mutableStateOf(c.ssid.toString()) }
    var frequency by rememberSaveable(current) { mutableStateOf(if (fresh) "" else NodeConfig.formatMhz(c.freqHz)) }
    var lowPower by rememberSaveable(current) { mutableStateOf(c.lowPower) }
    var txEnable by rememberSaveable(current) { mutableStateOf(c.txEnable) }
    var drive by rememberSaveable(current) { mutableStateOf(c.drive.toString()) }
    var volume by rememberSaveable(current) { mutableStateOf(c.volume.toString()) }

    val edited = NodeConfig(
        callsign = callsign.trim().uppercase(),
        ssid = ssid.toIntOrNull() ?: -1,
        freqHz = NodeConfig.parseMhz(frequency) ?: 0L,
        lowPower = lowPower,
        txEnable = txEnable,
        drive = drive.toIntOrNull() ?: 0,
        volume = volume.toIntOrNull() ?: 0,
    )
    val problem = edited.problem()

    Text(
        text = if (current.txBlocked == null) "Transmission is ON" else "Transmission is OFF: ${current.txBlocked}",
        style = MaterialTheme.typography.titleSmall,
        color = if (current.txBlocked == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    )
    CallsignRow("Your callsign", callsign, { callsign = it }, ssid, { ssid = it })
    Hint("SSID: leave at 0, unless you run several boards with one callsign. Then give each its own number.")
    OutlinedTextField(
        value = frequency,
        onValueChange = { frequency = it.take(9) },
        label = { Text("Frequency in MHz, same on all boards") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(),
    )
    if (edited.inSatelliteSegment) {
        Text(
            "145.8-146 MHz is the satellite segment in the IARU Region 3 band plan. Please choose another frequency.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        NumberField("Audio level 1-1000", drive, { drive = it }, Modifier.weight(1f))
        NumberField("RX volume 1-8", volume, { volume = it }, Modifier.weight(1f))
    }
    SwitchRow("Low power", "Off = high power", lowPower) { lowPower = it }
    SwitchRow(
        "Allow transmission",
        "Only with a licensed operator, the antenna connected and an authorised frequency",
        txEnable,
    ) { txEnable = it }

    if (problem != null) {
        Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    Button(
        onClick = { onSave(edited) },
        enabled = problem == null && saveState == ConfigSaveState.IDLE && (fresh || edited != c),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            when (saveState) {
                ConfigSaveState.IDLE -> "Save to T-TWR"
                ConfigSaveState.SENDING -> "Sending…"
                ConfigSaveState.PRESS_BUTTON -> "Now press PTT on the T-TWR"
                ConfigSaveState.SAVED -> "Saved, restarting…"
            },
        )
    }
    Hint("The T-TWR shows the new settings. Check them there and press its PTT button within 60 seconds to save.")
}

@Composable
private fun CallsignRow(
    label: String,
    callsign: String,
    onCallsign: (String) -> Unit,
    ssid: String,
    onSsid: (String) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CallsignField(callsign, onCallsign, label, Modifier.weight(1f))
        NumberField("SSID", ssid, onSsid, Modifier.width(96.dp))
    }
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = { text -> onChange(text.filter { it in '0'..'9' }.take(4)) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            Hint(detail)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
