package com.openradio.twrmessenger.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * BLE scan for T-TWR nodes. The hardware filter is intentionally left open and results are
 * filtered in software: a device is a T-TWR node if its advertisement contains the TWR service
 * UUID or its name starts with "TWR-" (BLE_PROTOCOL.md §1, §5).
 */
class BleScanner(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onDeviceFound: (ScannedDevice) -> Unit,
    private val onScanStateChanged: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private var scanning = false
    private var callback: ScanCallback? = null
    private var autoStopJob: Job? = null

    @SuppressLint("MissingPermission")
    fun start() {
        if (scanning) return
        val adapter = adapter
        if (adapter == null) {
            onError("Bluetooth is not supported on this device")
            return
        }
        if (!BlePermissions.hasScanPermission(context)) {
            onError("Bluetooth scan permission is required")
            return
        }
        if (!adapter.isEnabled) {
            onError("Bluetooth is turned off. Turn it on to scan for T-TWR nodes.")
            return
        }
        val leScanner = try {
            adapter.bluetoothLeScanner
        } catch (e: SecurityException) {
            null
        }
        if (leScanner == null) {
            onError("BLE scanner is unavailable. Make sure Bluetooth is turned on.")
            return
        }

        val scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handleResult(result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach(::handleResult)
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "BLE scan failed with error code $errorCode")
                scanning = false
                callback = null
                autoStopJob?.cancel()
                autoStopJob = null
                onScanStateChanged(false)
                onError("BLE scan failed (error $errorCode)")
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()

        try {
            leScanner.startScan(null, settings, scanCallback)
        } catch (e: SecurityException) {
            onError("Bluetooth scan permission is required")
            return
        } catch (e: IllegalStateException) {
            onError("BLE scanner is unavailable. Make sure Bluetooth is turned on.")
            return
        }
        callback = scanCallback
        scanning = true
        onScanStateChanged(true)
        autoStopJob = scope.launch {
            delay(SCAN_DURATION_MS)
            if (scanning) stop()
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        autoStopJob?.cancel()
        autoStopJob = null
        val activeCallback = callback
        callback = null
        if (!scanning && activeCallback == null) return
        scanning = false
        onScanStateChanged(false)
        if (activeCallback == null) return
        try {
            adapter?.bluetoothLeScanner?.stopScan(activeCallback)
        } catch (e: SecurityException) {
            Log.w(TAG, "stopScan without permission", e)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "stopScan failed", e)
        }
    }

    private fun handleResult(result: ScanResult) {
        val record = result.scanRecord
        val deviceName = safeDeviceName(result.device)
        val recordName = record?.deviceName
        val advertisedUuid = record?.serviceUuids?.any { it.uuid == BleUuids.SERVICE } == true
        val nameMatches = deviceName?.startsWith(BleUuids.TWR_NAME_PREFIX) == true ||
            recordName?.startsWith(BleUuids.TWR_NAME_PREFIX) == true
        if (!advertisedUuid && !nameMatches) return

        val name = deviceName?.takeIf { it.isNotBlank() } ?: recordName?.takeIf { it.isNotBlank() }
        onDeviceFound(
            ScannedDevice(
                address = result.device.address,
                name = name,
                rssi = result.rssi,
                lastSeenAt = System.currentTimeMillis(),
            )
        )
    }

    private fun safeDeviceName(device: android.bluetooth.BluetoothDevice): String? = try {
        device.name
    } catch (e: SecurityException) {
        null
    }

    private companion object {
        const val TAG = "BleScanner"
        const val SCAN_DURATION_MS = 20_000L
    }
}
