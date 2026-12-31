package com.openradio.twrmessenger.model

/** Direction of a chat bubble relative to this phone. */
enum class MessageDirection { INCOMING, OUTGOING }

/**
 * One chat bubble. [status] is only meaningful for outgoing messages (null for incoming ones).
 * [detail] carries the optional MESSAGE_STATE detail (e.g. "NO_RADIO_ACK") or a local failure reason.
 */
data class Message(
    val id: String,
    val text: String,
    val direction: MessageDirection,
    /** The conversation it belongs to: [EVERYBODY] or the other station. */
    val chat: String,
    val timestamp: Long,
    val status: MessageStatus? = null,
    val from: String? = null,
    val detail: String? = null,
)
