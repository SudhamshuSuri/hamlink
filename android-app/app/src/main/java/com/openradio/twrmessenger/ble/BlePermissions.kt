package com.openradio.twrmessenger.ble

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Runtime BLE permissions (BLE_PROTOCOL.md §5):
 *  - API 31+: BLUETOOTH_SCAN + BLUETOOTH_CONNECT
 *  - API 26-30: ACCESS_FINE_LOCATION (scanning) + BLUETOOTH / BLUETOOTH_ADMIN (normal permissions)
 */
object BlePermissions {

    fun requiredRuntimePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun hasScanPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            granted(context, Manifest.permission.BLUETOOTH_SCAN)
        } else {
            granted(context, Manifest.permission.ACCESS_FINE_LOCATION) &&
                granted(context, Manifest.permission.BLUETOOTH) &&
                granted(context, Manifest.permission.BLUETOOTH_ADMIN)
        }

    fun hasConnectPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            granted(context, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            granted(context, Manifest.permission.BLUETOOTH) &&
                granted(context, Manifest.permission.BLUETOOTH_ADMIN)
        }

    fun hasAllPermissions(context: Context): Boolean =
        hasScanPermission(context) && hasConnectPermission(context)

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
