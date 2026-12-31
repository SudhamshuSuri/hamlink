package com.openradio.twrmessenger.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openradio.twrmessenger.model.Message
import com.openradio.twrmessenger.model.MessageDirection
import com.openradio.twrmessenger.model.MessageStatus

/**
 * One chat bubble. Outgoing bubbles are right-aligned and show the delivery status label
 * and a small spinner while in flight; incoming ones are left-aligned and show the sender's
 * callsign. [onSenderClick] is called when that callsign is tapped.
 */
@Composable
fun MessageBubble(
    message: Message,
    modifier: Modifier = Modifier,
    onSenderClick: ((String) -> Unit)? = null,
) {
    val outgoing = message.direction == MessageDirection.OUTGOING
    val bubbleColor = if (outgoing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.tertiaryContainer
    val contentColor = if (outgoing) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onTertiaryContainer
    val shape = if (outgoing) {
        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 4.dp)
    } else {
        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 4.dp, bottomEnd = 18.dp)
    }
    val accent = if (outgoing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val sender = message.from
            val openChat = if (sender != null && onSenderClick != null) {
                Modifier.clickable(onClickLabel = "Message $sender") { onSenderClick(sender) }.padding(vertical = 6.dp)
            } else {
                Modifier
            }
            Text(
                text = if (outgoing) "You" else sender.orEmpty(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = accent,
                modifier = openChat,
            )
        }
        Surface(
            color = bubbleColor,
            contentColor = contentColor,
            shape = shape,
        ) {
            Column(modifier = Modifier.widthIn(max = 320.dp).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = contentColor,
                )
                Spacer(Modifier.size(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = formatClockTime(message.timestamp),
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor.copy(alpha = 0.7f),
                    )
                    Spacer(Modifier.width(6.dp))
                    if (outgoing) {
                        OutgoingStatusLabel(message)
                    } else {
                        Text(
                            text = "Received",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = contentColor.copy(alpha = 0.85f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OutgoingStatusLabel(message: Message) {
    val status = message.status ?: MessageStatus.QUEUED
    val inFlight = !status.isTerminal
    val statusColor = when (status) {
        MessageStatus.FAILED -> MaterialTheme.colorScheme.error
        MessageStatus.DELIVERED -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
    }
    if (inFlight) {
        CircularProgressIndicator(
            modifier = Modifier.size(10.dp),
            strokeWidth = 1.5.dp,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
        )
        Spacer(Modifier.width(4.dp))
    }
    val label = if (status == MessageStatus.FAILED && !message.detail.isNullOrBlank()) {
        "${status.label} · ${message.detail}"
    } else {
        status.label
    }
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = statusColor,
        textAlign = TextAlign.End,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}
