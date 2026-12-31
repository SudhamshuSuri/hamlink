package com.openradio.twrmessenger.model

/** Local node identity as announced by NODE_READY (or INFO READ). */
data class NodeInfo(
    val callsign: String,
    val ssid: Int,
    val firmwareVersion: String,
    val bleName: String,
    val protocolVersion: Int,
)
