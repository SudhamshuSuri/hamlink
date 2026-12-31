package com.openradio.twrmessenger.data

import com.openradio.twrmessenger.model.Message
import com.openradio.twrmessenger.model.MessageDirection
import com.openradio.twrmessenger.model.MessageStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * In-memory chat history (no database, by design). All state transitions of outgoing messages
 * and incoming-message deduplication live here so they can be unit tested without Android.
 */
class MessageRepository {

    private val _messages = MutableStateFlow<List<Message>>(emptyList())
    val messages: StateFlow<List<Message>> = _messages.asStateFlow()

    // Outgoing IDs written to the node that have not received any MESSAGE_STATE yet. The node's
    // ERROR envelope carries no messageId, so an ERROR is attributed to the oldest such message.
    private val unconfirmedOutgoing = ArrayDeque<String>()

    @Synchronized
    fun addOutgoing(id: String, text: String, chat: String, now: Long): Message {
        val message = Message(
            id = id,
            text = text,
            direction = MessageDirection.OUTGOING,
            chat = chat,
            timestamp = now,
            status = MessageStatus.QUEUED,
            from = null,
            detail = null,
        )
        _messages.update { it + message }
        unconfirmedOutgoing.addLast(id)
        return message
    }

    /**
     * Adds an incoming bubble unless [id] is already shown (dedupe by messageId, including
     * replays after reconnect). Returns true if a new bubble was added.
     */
    @Synchronized
    fun addIncoming(id: String, from: String, text: String, chat: String, now: Long): Boolean {
        if (_messages.value.any { it.id == id }) return false
        val message = Message(
            id = id,
            text = text,
            direction = MessageDirection.INCOMING,
            chat = chat,
            timestamp = now,
            status = null,
            from = from,
            detail = null,
        )
        _messages.update { it + message }
        return true
    }

    /**
     * Applies a node MESSAGE_STATE to the matching outgoing bubble. Unknown IDs, incoming bubbles
     * and messages already in a terminal state (DELIVERED / FAILED / SENT) are left untouched.
     * Returns true if the bubble was updated.
     */
    @Synchronized
    fun applyMessageState(id: String, status: MessageStatus, detail: String?): Boolean {
        unconfirmedOutgoing.remove(id)
        var changed = false
        _messages.update { list ->
            val index = list.indexOfFirst { it.id == id && it.direction == MessageDirection.OUTGOING }
            if (index < 0 || list[index].status?.isTerminal == true) {
                changed = false
                list
            } else {
                val current = list[index]
                val updated = current.copy(status = status, detail = detail ?: current.detail)
                changed = true
                list.toMutableList().also { it[index] = updated }
            }
        }
        return changed
    }

    /** Marks an outgoing message FAILED, e.g. when the GATT write could not be completed. */
    @Synchronized
    fun markSendFailed(id: String, reason: String) {
        unconfirmedOutgoing.remove(id)
        _messages.update { list ->
            val index = list.indexOfFirst { it.id == id && it.direction == MessageDirection.OUTGOING }
            if (index < 0 || list[index].status?.isTerminal == true) {
                list
            } else {
                list.toMutableList().also {
                    it[index] = it[index].copy(status = MessageStatus.FAILED, detail = reason)
                }
            }
        }
    }

    /**
     * Marks the oldest outgoing message that has not received any node feedback as FAILED and
     * returns its ID. Used when the node answers with an ERROR (QUEUE_FULL, BUSY, ...).
     */
    @Synchronized
    fun failOldestUnconfirmed(reason: String): String? {
        while (unconfirmedOutgoing.isNotEmpty()) {
            val id = unconfirmedOutgoing.removeFirst()
            val message = _messages.value.firstOrNull { it.id == id && it.direction == MessageDirection.OUTGOING }
            if (message != null && message.status?.isTerminal == false) {
                markSendFailed(id, reason)
                return id
            }
        }
        return null
    }

    @Synchronized
    fun findById(id: String): Message? = _messages.value.firstOrNull { it.id == id }
}
