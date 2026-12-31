package com.openradio.twrmessenger.model

/** LOCAL_STATUS event (or STATUS READ): live state of the directly connected T-TWR node. */
data class LocalStatus(
    val callsign: String,
    val firmwareVersion: String,
    val bleState: String,
    val radioState: String,
    val batteryMv: Int?,
    val batteryPercent: Int?,
    val uptimeSeconds: Long,
    val lastRxAgoSeconds: Long?,
    /** Local phone wall-clock time (ms) when this status was received. */
    val updatedAt: Long,
)

/** PEER_STATUS event: last known state of another station, relayed over RF. */
data class PeerStatus(
    val requestId: String,
    val callsign: String,
    val batteryMv: Int,
    val batteryPercent: Int?,
    val uptimeSeconds: Long,
    val firmwareVersion: String,
    val radioState: String,
    /** Local phone wall-clock time (ms) when this status was received. */
    val receivedAt: Long,
)

/** Local (BLE) and remote (RF) node status shown on the Device Info screen. */
data class DeviceStatus(
    val local: LocalStatus? = null,
    val remote: PeerStatus? = null,
)
