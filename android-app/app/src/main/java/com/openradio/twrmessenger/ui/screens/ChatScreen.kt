package com.openradio.twrmessenger.ui.screens

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.openradio.twrmessenger.ble.BleConnectionPhase
import com.openradio.twrmessenger.ble.BleConnectionState
import com.openradio.twrmessenger.model.Chat
import com.openradio.twrmessenger.model.EVERYBODY
import com.openradio.twrmessenger.model.LocalStatus
import com.openradio.twrmessenger.model.Message
import com.openradio.twrmessenger.model.MessageDirection
import com.openradio.twrmessenger.model.NodeInfo
import com.openradio.twrmessenger.model.Station
import com.openradio.twrmessenger.protocol.BleProtocol
import com.openradio.twrmessenger.ui.components.CallsignField
import com.openradio.twrmessenger.ui.components.ConnectionIndicator
import com.openradio.twrmessenger.ui.components.MessageBubble
import com.openradio.twrmessenger.ui.components.bleIndicatorLevel
import com.openradio.twrmessenger.ui.components.bleStatusText
import com.openradio.twrmessenger.ui.components.rfIndicatorLevel
import com.openradio.twrmessenger.viewmodel.ChatViewModel

@Composable
fun ChatScreen(viewModel: ChatViewModel) {
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val connection by viewModel.connectionState.collectAsStateWithLifecycle()
    val nodeInfo by viewModel.nodeInfo.collectAsStateWithLifecycle()
    val status by viewModel.deviceStatus.collectAsStateWithLifecycle()
    val chats by viewModel.chats.collectAsStateWithLifecycle()
    val activeChat by viewModel.activeChat.collectAsStateWithLifecycle()
    // Every chat keeps its own draft, so a draft for one station can never go to everybody.
    val chatStates = rememberSaveableStateHolder()

    val connected = connection.isConnected
    val localStatus = status.local
    val radioState = localStatus?.radioState
    val outgoingInFlight = messages.any {
        it.direction == MessageDirection.OUTGOING && it.status?.isTerminal == false
    }
    Column(modifier = Modifier.fillMaxSize()) {
        // ---- Top bar: title, connected node identity, BLE + RF state, in-flight progress ----
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            shadowElevation = 2.dp,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(
                        text = "TWR Messenger",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = nodeSubtitle(nodeInfo, localStatus, connection),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ConnectionIndicator(
                            label = "BLE",
                            value = bleStatusText(connection),
                            level = bleIndicatorLevel(connection),
                        )
                        ConnectionIndicator(
                            label = "RF",
                            value = radioState ?: "Unknown",
                            level = rfIndicatorLevel(radioState, connected),
                        )
                    }
                }
                ChatSelector(chats, activeChat, localStatus?.callsign ?: nodeInfo?.callsign, viewModel::openChat)
                if (outgoingInFlight) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(3.dp))
                }
            }
        }

        chatStates.SaveableStateProvider(activeChat) {
            Conversation(
                chat = activeChat,
                messages = messages.filter { it.chat == activeChat },
                connected = connected,
                onSend = viewModel::sendMessage,
                onOpenChat = { viewModel.openChat(it) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** "Everyone", one chip per station and a button to write to another station. */
@Composable
private fun ChatSelector(
    chats: List<Chat>,
    activeChat: String,
    ownStation: String?,
    onOpen: (String) -> Boolean,
) {
    var askStation by rememberSaveable { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        chats.forEach { chat ->
            val name = if (chat.station == EVERYBODY) "Everyone" else chat.station
            FilterChip(
                selected = chat.station == activeChat,
                onClick = { onOpen(chat.station) },
                label = { Text(if (chat.unread > 0) "$name (${chat.unread})" else name) },
            )
        }
        AssistChip(onClick = { askStation = true }, label = { Text("+ Callsign") })
    }
    if (askStation) {
        var input by rememberSaveable { mutableStateOf("") }
        val station = Station.parse(input)
        val isOwn = station != null && station == ownStation
        AlertDialog(
            onDismissRequest = { askStation = false },
            title = { Text("Message one station") },
            text = {
                CallsignField(
                    value = input,
                    onValueChange = { input = it },
                    label = "Callsign, e.g. VU2ABC",
                    error = if (isOwn) "That is your own station" else null,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { if (onOpen(input)) askStation = false },
                    enabled = station != null && !isOwn,
                ) { Text("Open chat") }
            },
            dismissButton = { TextButton(onClick = { askStation = false }) { Text("Cancel") } },
        )
    }
}

/** Message list and composer of one chat. */
@Composable
private fun Conversation(
    chat: String,
    messages: List<Message>,
    connected: Boolean,
    onSend: (String) -> Boolean,
    onOpenChat: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val toEverybody = chat == EVERYBODY
    val byteCount = BleProtocol.utf8ByteCount(draft)
    val validationError = if (draft.isEmpty()) null else BleProtocol.textValidationError(draft)
    val canSend = connected && draft.isNotEmpty() && BleProtocol.isValidText(draft)

    fun submit() {
        if (canSend && onSend(draft)) draft = ""
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // ---- Message list ----
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty()) {
                Text(
                    text = when {
                        !connected -> "No messages yet.\nOpen Devices to connect to your T-TWR."
                        toEverybody -> "No messages yet.\nEvery T-TWR on this frequency receives what you send here. " +
                            "Nobody confirms it."
                        else -> "No messages yet.\n$chat confirms what you send here. " +
                            "It is not private: anyone on the frequency can read it."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(messages, key = { it.id }) { message ->
                        MessageBubble(
                            message = message,
                            onSenderClick = if (toEverybody) onOpenChat else null,
                        )
                    }
                }
            }
        }

        // ---- Composer ----
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            shadowElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier.weight(1f),
                        placeholder = {
                            Text(
                                when {
                                    !connected -> "Connect to a node to send"
                                    toEverybody -> "Message everyone"
                                    else -> "Message $chat"
                                },
                            )
                        },
                        maxLines = 4,
                        shape = RoundedCornerShape(24.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submit() }),
                    )
                    Spacer(Modifier.width(8.dp))
                    FilledIconButton(
                        onClick = { submit() },
                        enabled = canSend,
                        modifier = Modifier.padding(bottom = 4.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send message")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 4.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val counterIsError = byteCount > BleProtocol.MAX_TEXT_BYTES || validationError != null
                    Text(
                        text = "$byteCount/${BleProtocol.MAX_TEXT_BYTES} bytes",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (counterIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = when {
                            !connected -> "Disconnected · sending disabled"
                            validationError != null -> validationError
                            else -> "UTF-8 encoded"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            !connected -> MaterialTheme.colorScheme.error
                            validationError != null -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

private fun nodeSubtitle(
    nodeInfo: NodeInfo?,
    localStatus: LocalStatus?,
    connection: BleConnectionState,
): String {
    val callsign = localStatus?.callsign ?: nodeInfo?.callsign
    return when {
        callsign != null -> nodeInfo?.let { "$callsign · ${it.bleName}" } ?: callsign
        connection.isConnected -> "Connected · waiting for node info"
        connection.phase == BleConnectionPhase.RECONNECTING ->
            "Reconnecting to ${connection.deviceName ?: connection.address ?: "node"}…"
        connection.phase == BleConnectionPhase.CONNECTING -> "Connecting…"
        connection.isBusy -> "Connecting…"
        else -> "Not connected"
    }
}
