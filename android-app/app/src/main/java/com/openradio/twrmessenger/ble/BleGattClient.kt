package com.openradio.twrmessenger.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.openradio.twrmessenger.ble.BleFragmentCodec.DEFAULT_MTU
import com.openradio.twrmessenger.ble.BleFragmentCodec.MIN_MTU
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Native Android BLE central (GATT client) for one T-TWR node.
 *
 * Responsibilities:
 *  - connect, discover the TWR service, request MTU 247 (fallback 23), subscribe to EVENT (CCCD 0x2902 = 0x0001)
 *  - fragment outgoing envelopes and write each fragment with Write With Response, sequentially
 *  - reassemble incoming EVENT/STATUS notifications with the 3000 ms timeout bookkeeping
 *  - best-effort auto-reconnect after an unexpected disconnect
 *
 * The class never throws on malformed input or missing GATT objects; problems are surfaced as a
 * DISCONNECTED connection state plus a notice.
 */
class BleGattClient(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private val _connectionState = MutableStateFlow(BleConnectionState())
    val connectionState: StateFlow<BleConnectionState> = _connectionState.asStateFlow()

    private val envelopeChannel = Channel<ByteArray>(Channel.UNLIMITED)
    val incomingEnvelopes: Flow<ByteArray> = envelopeChannel.receiveAsFlow()

    private val noticeChannel = Channel<String>(Channel.UNLIMITED)
    val notices: Flow<String> = noticeChannel.receiveAsFlow()

    private val reassembler = BleFragmentReassembler()
    private val transferIds = TransferIdGenerator()
    private val writeMutex = Mutex()

    private val lock = Any()
    private var generation = 0
    private var gatt: BluetoothGatt? = null
    private var targetAddress: String? = null
    private var targetName: String? = null
    private var manualDisconnect = false
    private var reconnectAttempt = 0
    private var reconnectJob: Job? = null
    private var reassemblyTimeoutJob: Job? = null

    @Volatile
    private var currentMtu: Int = DEFAULT_MTU

    // At most one outstanding GATT operation of each kind; completed by the callbacks below.
    private var servicesDeferred: CompletableDeferred<Boolean>? = null
    private var mtuDeferred: CompletableDeferred<Int>? = null
    private var descriptorDeferred: CompletableDeferred<Boolean>? = null
    private var writeDeferred: CompletableDeferred<Boolean>? = null

    // ------------------------------------------------------------------ public API

    /** Connects to [address]; replaces any current connection and cancels pending reconnect attempts. */
    fun connect(address: String, name: String?) {
        reconnectJob?.cancel()
        reconnectJob = null
        val gen: Int
        synchronized(lock) {
            manualDisconnect = false
            reconnectAttempt = 0
            targetAddress = address
            targetName = name
            generation++
            gen = generation
        }
        failPendingOperations()
        resetReassembly()
        val previous = synchronized(lock) { gatt.also { gatt = null } }
        closeQuietly(previous)
        openGatt(gen, address, name, isReconnect = false)
    }

    /** Manual disconnect: forgets the target and stops auto-reconnect. */
    fun disconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
        val previous: BluetoothGatt?
        synchronized(lock) {
            manualDisconnect = true
            generation++
            targetAddress = null
            targetName = null
            reconnectAttempt = 0
            previous = gatt
            gatt = null
        }
        failPendingOperations()
        resetReassembly()
        closeQuietly(previous)
        _connectionState.value = BleConnectionState(BleConnectionPhase.DISCONNECTED)
    }

    /**
     * Writes one complete envelope to COMMAND, fragmented for the negotiated MTU. Every fragment
     * uses Write With Response and the next fragment is only written after the previous
     * onCharacteristicWrite reported success. Calls are serialized with a mutex.
     */
    suspend fun sendEnvelope(envelope: ByteArray): Boolean {
        if (envelope.isEmpty() || envelope.size > BleFragmentCodec.MAX_ENVELOPE) return false
        return writeMutex.withLock {
            if (_connectionState.value.phase != BleConnectionPhase.CONNECTED) return@withLock false
            val gen = synchronized(lock) { generation }
            val mtu = currentMtu
            val fragments = try {
                BleFragmentCodec.encode(envelope, mtu, transferIds.next())
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Cannot fragment envelope (${envelope.size} bytes, MTU $mtu)", e)
                return@withLock false
            }
            for (fragment in fragments) {
                if (!isCurrent(gen) || _connectionState.value.phase != BleConnectionPhase.CONNECTED) {
                    return@withLock false
                }
                if (!writeFragment(gen, fragment)) return@withLock false
            }
            true
        }
    }

    // ------------------------------------------------------------------ connection setup

    private fun openGatt(gen: Int, address: String, name: String?, isReconnect: Boolean) {
        val adapter = adapter
        if (adapter == null) {
            failSetup(gen, "Bluetooth is not supported on this device")
            return
        }
        if (!BlePermissions.hasConnectPermission(appContext)) {
            failSetup(gen, "Bluetooth connect permission is required")
            return
        }
        if (!adapter.isEnabled) {
            failSetup(gen, "Bluetooth is turned off")
            return
        }
        val device: BluetoothDevice = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            failSetup(gen, "Invalid Bluetooth address: $address")
            return
        } catch (e: SecurityException) {
            failSetup(gen, "Bluetooth connect permission is required")
            return
        }

        currentMtu = DEFAULT_MTU
        _connectionState.value = BleConnectionState(
            phase = if (isReconnect) BleConnectionPhase.RECONNECTING else BleConnectionPhase.CONNECTING,
            address = address,
            deviceName = name,
            message = if (isReconnect) "Reconnecting (attempt $reconnectAttempt/$MAX_RECONNECT_ATTEMPTS)…" else null,
        )

        val newGatt: BluetoothGatt? = try {
            device.connectGatt(appContext, false, GattCallback(gen), BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            null
        } catch (e: RuntimeException) {
            Log.w(TAG, "connectGatt failed", e)
            null
        }
        if (newGatt == null) {
            handleLinkLost(gen, "Could not start GATT connection", "Could not start GATT connection to ${name ?: address}")
            return
        }
        val stale: BluetoothGatt?
        synchronized(lock) {
            if (gen != generation) {
                stale = newGatt
            } else {
                stale = gatt
                gatt = newGatt
            }
        }
        closeQuietly(stale)
    }

    private fun onGattConnected(gen: Int, g: BluetoothGatt) {
        if (!setPhase(gen, BleConnectionPhase.DISCOVERING_SERVICES)) return
        try {
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        } catch (e: SecurityException) {
            Log.w(TAG, "requestConnectionPriority without permission", e)
        } catch (e: RuntimeException) {
            Log.w(TAG, "requestConnectionPriority failed", e)
        }
        scope.launch { setupGatt(gen, g) }
    }

    private suspend fun setupGatt(gen: Int, g: BluetoothGatt) {
        try {
            // 1. Service discovery.
            if (!discoverServices(gen, g)) {
                if (isCurrent(gen)) failSetup(gen, "Service discovery failed")
                return
            }
            val service = g.getService(BleUuids.SERVICE)
            if (service == null) {
                failSetup(gen, "T-TWR service not found on this device")
                return
            }
            val eventCharacteristic = service.getCharacteristic(BleUuids.EVENT)
            val commandCharacteristic = service.getCharacteristic(BleUuids.COMMAND)
            if (eventCharacteristic == null || commandCharacteristic == null) {
                failSetup(gen, "T-TWR EVENT/COMMAND characteristics are missing")
                return
            }

            // 2. ATT MTU 247, falling back to the default 23 if the request fails or times out.
            if (!setPhase(gen, BleConnectionPhase.NEGOTIATING_MTU)) return
            val mtu = negotiateMtu(gen, g)
            if (!isCurrent(gen)) return
            currentMtu = mtu.coerceAtLeast(MIN_MTU)
            Log.d(TAG, "ATT MTU for ${g.device.address}: $currentMtu")

            // 3. Enable EVENT notifications: CCCD 0x2902 = 0x0001.
            if (!setPhase(gen, BleConnectionPhase.SUBSCRIBING)) return
            val cccd = eventCharacteristic.getDescriptor(BleUuids.CCCD)
            if (cccd == null) {
                failSetup(gen, "EVENT characteristic has no CCCD descriptor")
                return
            }
            val notifyEnabled = try {
                g.setCharacteristicNotification(eventCharacteristic, true)
            } catch (e: SecurityException) {
                false
            }
            if (!notifyEnabled) {
                failSetup(gen, "Could not enable EVENT notifications")
                return
            }
            // Start clean before subscribing: the node may notify right after the CCCD write, and a
            // reset afterwards could drop the first fragments of NODE_READY.
            resetReassembly()
            if (!writeCccd(gen, g, cccd)) {
                if (isCurrent(gen)) failSetup(gen, "Node did not accept the EVENT subscription")
                return
            }
            if (!isCurrent(gen)) return

            val connectedState = synchronized(lock) {
                if (gen != generation) return
                reconnectAttempt = 0
                BleConnectionState(
                    phase = BleConnectionPhase.CONNECTED,
                    address = targetAddress,
                    deviceName = targetName,
                    mtu = currentMtu,
                )
            }
            _connectionState.value = connectedState
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "GATT setup failed", e)
            if (isCurrent(gen)) failSetup(gen, "Connection setup failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun discoverServices(gen: Int, g: BluetoothGatt): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        synchronized(lock) {
            if (gen != generation) return false
            servicesDeferred?.complete(false)
            servicesDeferred = deferred
        }
        val started = try {
            g.discoverServices()
        } catch (e: SecurityException) {
            false
        }
        if (!started) {
            clearServicesDeferred(deferred)
            return false
        }
        return withTimeoutOrNull(SERVICES_TIMEOUT_MS) { deferred.await() } ?: false
    }

    /** Requests ATT MTU 247; returns the granted MTU or 23 when the request fails / times out. */
    private suspend fun negotiateMtu(gen: Int, g: BluetoothGatt): Int {
        val deferred = CompletableDeferred<Int>()
        synchronized(lock) {
            if (gen != generation) return DEFAULT_MTU
            mtuDeferred?.complete(DEFAULT_MTU)
            mtuDeferred = deferred
        }
        val requested = try {
            g.requestMtu(REQUESTED_MTU)
        } catch (e: SecurityException) {
            false
        }
        if (!requested) {
            clearMtuDeferred(deferred)
            return DEFAULT_MTU
        }
        val granted = withTimeoutOrNull(MTU_TIMEOUT_MS) { deferred.await() } ?: DEFAULT_MTU
        return if (granted >= MIN_MTU) granted else DEFAULT_MTU
    }

    @Suppress("DEPRECATION")
    private suspend fun writeCccd(gen: Int, g: BluetoothGatt, descriptor: BluetoothGattDescriptor): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        synchronized(lock) {
            if (gen != generation) return false
            descriptorDeferred?.complete(false)
            descriptorDeferred = deferred
        }
        val started = try {
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(descriptor)
        } catch (e: SecurityException) {
            false
        } catch (e: RuntimeException) {
            false
        }
        if (!started) {
            clearDescriptorDeferred(deferred)
            return false
        }
        return withTimeoutOrNull(DESCRIPTOR_TIMEOUT_MS) { deferred.await() } ?: false
    }

    // ------------------------------------------------------------------ writing

    @Suppress("DEPRECATION")
    private suspend fun writeFragment(gen: Int, fragment: ByteArray): Boolean {
        val g: BluetoothGatt?
        val characteristic: BluetoothGattCharacteristic?
        synchronized(lock) {
            if (gen != generation) return false
            g = gatt
            characteristic = g?.getService(BleUuids.SERVICE)?.getCharacteristic(BleUuids.COMMAND)
        }
        if (g == null || characteristic == null) return false

        val deferred = CompletableDeferred<Boolean>()
        synchronized(lock) {
            if (gen != generation) return false
            writeDeferred?.complete(false)
            writeDeferred = deferred
        }
        val started = try {
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            characteristic.value = fragment
            g.writeCharacteristic(characteristic)
        } catch (e: SecurityException) {
            false
        } catch (e: RuntimeException) {
            false
        }
        if (!started) {
            clearWriteDeferred(deferred)
            return false
        }

        val result = withTimeoutOrNull(WRITE_TIMEOUT_MS) { deferred.await() }
        synchronized(lock) { if (writeDeferred === deferred) writeDeferred = null }
        if (result == null) {
            // No onCharacteristicWrite arrived: the GATT operation queue is out of sync, so drop
            // the link (unexpected-disconnect path) rather than let a stale callback complete the
            // next fragment's write.
            handleLinkLost(gen, "Write With Response timed out", "Message write timed out")
            return false
        }
        return result
    }

    // ------------------------------------------------------------------ notifications

    private fun handleNotification(characteristicUuid: UUID, value: ByteArray) {
        if (characteristicUuid != BleUuids.EVENT && characteristicUuid != BleUuids.STATUS) return
        val result = reassembler.accept(value, SystemClock.elapsedRealtime(), currentMtu)
        when (result) {
            is ReassemblyResult.Complete -> {
                reassemblyTimeoutJob?.cancel()
                reassemblyTimeoutJob = null
                envelopeChannel.trySend(result.payload)
            }
            is ReassemblyResult.InProgress -> scheduleReassemblyTimeout()
            is ReassemblyResult.Rejected -> {
                reassemblyTimeoutJob?.cancel()
                reassemblyTimeoutJob = null
                Log.w(TAG, "Discarded ${characteristicUuid} fragment: ${result.error}")
            }
        }
    }

    private fun scheduleReassemblyTimeout() {
        val remaining = reassembler.remainingTimeoutMs(SystemClock.elapsedRealtime()) ?: return
        reassemblyTimeoutJob?.cancel()
        reassemblyTimeoutJob = scope.launch {
            delay(remaining.coerceAtLeast(1L))
            if (reassembler.expireIfTimedOut(SystemClock.elapsedRealtime())) {
                Log.w(TAG, "Inbound transfer timed out after ${BleFragmentCodec.REASSEMBLY_TIMEOUT_MS} ms")
            }
        }
    }

    private fun resetReassembly() {
        reassembler.reset()
        reassemblyTimeoutJob?.cancel()
        reassemblyTimeoutJob = null
    }

    // ------------------------------------------------------------------ disconnect / reconnect

    private fun onGattDisconnected(gen: Int, status: Int) {
        val wasConnected = _connectionState.value.phase == BleConnectionPhase.CONNECTED
        val manual: Boolean
        val address: String?
        val name: String?
        val previous: BluetoothGatt?
        synchronized(lock) {
            if (gen != generation) return
            manual = manualDisconnect
            address = targetAddress
            name = targetName
            previous = gatt
            gatt = null
        }
        failPendingOperations()
        resetReassembly()
        closeQuietly(previous)
        if (manual || address == null) {
            _connectionState.value = BleConnectionState(BleConnectionPhase.DISCONNECTED)
            return
        }
        val reason = if (status == BluetoothGatt.GATT_SUCCESS) "Connection lost" else "Connection lost (GATT status $status)"
        Log.w(TAG, "$reason for $address")
        val notice = if (wasConnected) "Connection to ${name ?: address} lost" else null
        handleLinkLost(gen, reason, notice)
    }

    /**
     * Unexpected loss of the current connection (disconnect, setup failure or write timeout):
     * invalidates the generation, notifies the user once if [userNotice] is non-null and schedules
     * a bounded number of reconnect attempts.
     */
    private fun handleLinkLost(gen: Int, logReason: String, userNotice: String?) {
        var attempt = 0
        var exhausted = false
        var newGen = gen
        var address: String? = null
        var name: String? = null
        val previous: BluetoothGatt?
        synchronized(lock) {
            if (gen != generation) return
            generation++
            newGen = generation
            address = targetAddress
            name = targetName
            previous = gatt
            gatt = null
            if (manualDisconnect || targetAddress == null) {
                exhausted = true
            } else if (reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) {
                exhausted = true
                targetAddress = null
            } else {
                reconnectAttempt++
                attempt = reconnectAttempt
            }
        }
        failPendingOperations()
        resetReassembly()
        closeQuietly(previous)
        Log.w(TAG, "$logReason; auto-reconnect ${if (exhausted) "stopped" else "attempt $attempt/$MAX_RECONNECT_ATTEMPTS"}")
        if (userNotice != null) noticeChannel.trySend(userNotice)

        val target = address
        if (exhausted || target == null) {
            reconnectJob?.cancel()
            reconnectJob = null
            if (target != null) noticeChannel.trySend("Could not reconnect to ${name ?: target}")
            _connectionState.value = BleConnectionState(
                phase = BleConnectionPhase.DISCONNECTED,
                address = target,
                deviceName = name,
                message = if (target != null) "Connection lost. Tap the device to reconnect." else null,
            )
            return
        }
        val finalGen = newGen
        _connectionState.value = BleConnectionState(
            phase = BleConnectionPhase.RECONNECTING,
            address = target,
            deviceName = name,
            message = "Reconnecting (attempt $attempt/$MAX_RECONNECT_ATTEMPTS)…",
        )
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(RECONNECT_DELAY_MS * attempt)
            val stillWanted = synchronized(lock) {
                !manualDisconnect && targetAddress == target && generation == finalGen
            }
            if (stillWanted) openGatt(finalGen, target, name, isReconnect = true)
        }
    }

    private fun failSetup(gen: Int, message: String) {
        val previous: BluetoothGatt?
        synchronized(lock) {
            if (gen != generation) return
            generation++
            targetAddress = null
            targetName = null
            reconnectAttempt = 0
            previous = gatt
            gatt = null
        }
        failPendingOperations()
        resetReassembly()
        closeQuietly(previous)
        Log.w(TAG, "Connection setup failed: $message")
        _connectionState.value = BleConnectionState(
            phase = BleConnectionPhase.DISCONNECTED,
            message = message,
        )
        noticeChannel.trySend(message)
    }

    // ------------------------------------------------------------------ callback plumbing

    private inner class GattCallback(private val gen: Int) : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (!isCurrent(gen)) {
                closeQuietly(g)
                return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> onGattConnected(gen, g)
                BluetoothProfile.STATE_DISCONNECTED -> onGattDisconnected(gen, status)
                else -> Unit
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (isCurrent(gen)) completeServices(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (!isCurrent(gen)) return
            completeMtu(if (status == BluetoothGatt.GATT_SUCCESS) mtu else DEFAULT_MTU)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (isCurrent(gen) && descriptor.uuid == BleUuids.CCCD) {
                completeDescriptor(status == BluetoothGatt.GATT_SUCCESS)
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (isCurrent(gen) && characteristic.uuid == BleUuids.COMMAND) {
                completeWrite(status == BluetoothGatt.GATT_SUCCESS)
            }
        }

        // Old callback, used by Android 8-12 (API < 33).
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (!isCurrent(gen)) return
            val value = characteristic.value ?: return
            handleNotification(characteristic.uuid, value)
        }

        // New callback, used by Android 13+ (API 33+). It intentionally does not call the old
        // overload (and does not call super), so each notification is handled exactly once.
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (!isCurrent(gen)) return
            handleNotification(characteristic.uuid, value)
        }
    }

    private fun isCurrent(gen: Int): Boolean = synchronized(lock) { gen == generation }

    private fun setPhase(gen: Int, phase: BleConnectionPhase): Boolean {
        val state = synchronized(lock) {
            if (gen != generation) return false
            BleConnectionState(phase = phase, address = targetAddress, deviceName = targetName)
        }
        _connectionState.value = state
        return true
    }

    private fun completeServices(success: Boolean) {
        val deferred = synchronized(lock) { servicesDeferred.also { servicesDeferred = null } }
        deferred?.complete(success)
    }

    private fun completeMtu(mtu: Int) {
        val deferred = synchronized(lock) { mtuDeferred.also { mtuDeferred = null } }
        deferred?.complete(mtu)
    }

    private fun completeDescriptor(success: Boolean) {
        val deferred = synchronized(lock) { descriptorDeferred.also { descriptorDeferred = null } }
        deferred?.complete(success)
    }

    private fun completeWrite(success: Boolean) {
        val deferred = synchronized(lock) { writeDeferred.also { writeDeferred = null } }
        deferred?.complete(success)
    }

    private fun failPendingOperations() {
        val services: CompletableDeferred<Boolean>?
        val mtu: CompletableDeferred<Int>?
        val descriptor: CompletableDeferred<Boolean>?
        val write: CompletableDeferred<Boolean>?
        synchronized(lock) {
            services = servicesDeferred.also { servicesDeferred = null }
            mtu = mtuDeferred.also { mtuDeferred = null }
            descriptor = descriptorDeferred.also { descriptorDeferred = null }
            write = writeDeferred.also { writeDeferred = null }
        }
        services?.complete(false)
        mtu?.complete(DEFAULT_MTU)
        descriptor?.complete(false)
        write?.complete(false)
    }

    private fun clearServicesDeferred(deferred: CompletableDeferred<Boolean>) {
        synchronized(lock) { if (servicesDeferred === deferred) servicesDeferred = null }
    }

    private fun clearMtuDeferred(deferred: CompletableDeferred<Int>) {
        synchronized(lock) { if (mtuDeferred === deferred) mtuDeferred = null }
    }

    private fun clearDescriptorDeferred(deferred: CompletableDeferred<Boolean>) {
        synchronized(lock) { if (descriptorDeferred === deferred) descriptorDeferred = null }
    }

    private fun clearWriteDeferred(deferred: CompletableDeferred<Boolean>) {
        synchronized(lock) { if (writeDeferred === deferred) writeDeferred = null }
    }

    @SuppressLint("MissingPermission")
    private fun closeQuietly(g: BluetoothGatt?) {
        if (g == null) return
        try {
            g.disconnect()
        } catch (e: Exception) {
            // Already disconnected or never connected.
        }
        try {
            g.close()
        } catch (e: Exception) {
            // Already closed.
        }
    }

    private companion object {
        const val TAG = "BleGattClient"
        const val REQUESTED_MTU = 247
        const val SERVICES_TIMEOUT_MS = 10_000L
        const val MTU_TIMEOUT_MS = 3_000L
        const val DESCRIPTOR_TIMEOUT_MS = 5_000L
        const val WRITE_TIMEOUT_MS = 5_000L
        const val RECONNECT_DELAY_MS = 2_000L
        const val MAX_RECONNECT_ATTEMPTS = 3
    }
}
