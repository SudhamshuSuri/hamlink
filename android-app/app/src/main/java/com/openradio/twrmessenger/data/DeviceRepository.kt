package com.openradio.twrmessenger.data

import com.openradio.twrmessenger.model.DeviceStatus
import com.openradio.twrmessenger.model.LocalStatus
import com.openradio.twrmessenger.model.NodeConfigState
import com.openradio.twrmessenger.model.NodeInfo
import com.openradio.twrmessenger.model.PeerStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Holds the identity/status of the local T-TWR node and the last status received from another station. */
class DeviceRepository {

    private val _nodeInfo = MutableStateFlow<NodeInfo?>(null)
    val nodeInfo: StateFlow<NodeInfo?> = _nodeInfo.asStateFlow()

    private val _nodeConfig = MutableStateFlow<NodeConfigState?>(null)
    val nodeConfig: StateFlow<NodeConfigState?> = _nodeConfig.asStateFlow()

    private val _status = MutableStateFlow(DeviceStatus())
    val status: StateFlow<DeviceStatus> = _status.asStateFlow()

    @Synchronized
    fun setNodeInfo(info: NodeInfo) {
        _nodeInfo.value = info
    }

    @Synchronized
    fun setNodeConfig(config: NodeConfigState?) {
        _nodeConfig.value = config
    }

    @Synchronized
    fun setLocalStatus(status: LocalStatus) {
        _status.update { it.copy(local = status) }
    }

    @Synchronized
    fun setPeerStatus(status: PeerStatus) {
        _status.update { it.copy(remote = status) }
    }

    /** Clears everything learned from the previously connected local node (used when connecting). */
    @Synchronized
    fun reset() {
        _nodeInfo.value = null
        _nodeConfig.value = null
        _status.value = DeviceStatus()
    }
}
