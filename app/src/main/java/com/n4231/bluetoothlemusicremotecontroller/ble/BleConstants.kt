package com.n4231.bluetoothlemusicremotecontroller.ble

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.serialization.json.Json
import java.util.UUID

object BleConstants {
    val SERVICE_UUID: UUID = UUID.fromString("7f8e0001-3b2a-4d1c-9e5f-102030405000")
    val CHAR_COMMAND_UUID: UUID = UUID.fromString("7f8e0002-3b2a-4d1c-9e5f-102030405000")
    val CHAR_METADATA_UUID: UUID = UUID.fromString("7f8e0003-3b2a-4d1c-9e5f-102030405000")
    val CHAR_PLAYBACK_STATE_UUID: UUID = UUID.fromString("7f8e0004-3b2a-4d1c-9e5f-102030405000")
    val CHAR_AUDIO_OUTPUT_UUID: UUID = UUID.fromString("7f8e0005-3b2a-4d1c-9e5f-102030405000")
    val CHAR_ARTWORK_CHUNK_UUID: UUID = UUID.fromString("7f8e0006-3b2a-4d1c-9e5f-102030405000")
    val CHAR_ARTWORK_CONTROL_UUID: UUID = UUID.fromString("7f8e0007-3b2a-4d1c-9e5f-102030405000")
    val CHAR_PLAYBACK_QUEUE_UUID: UUID = UUID.fromString("7f8e0008-3b2a-4d1c-9e5f-102030405000")

    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val TARGET_MTU = 512
    const val DEFAULT_MTU = 23
    const val BASELINE_MTU_FOR_240 = 251

    // Compact 5-byte manufacturer data flag in primary BLE AdvertiseData (total 26 bytes <= 31-byte limit)
    const val MANUFACTURER_ID = 0x4231
    const val PAIRING_MODE_OFF_BYTE: Byte = 0x00
    const val PAIRING_MODE_ON_BYTE: Byte = 0x01
    const val PAIRING_MODE_DURATION_SEC = 60

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
}

enum class PeripheralSupportStatus {
    SUPPORTED,
    BLUETOOTH_DISABLED,
    UNSUPPORTED
}

object BlePermissionHelper {

    fun hasConnectPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun hasScanPermission(context: Context): Boolean {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                hasConnectPermission(context) &&
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.BLUETOOTH_SCAN
                    ) == PackageManager.PERMISSION_GRANTED
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
            }
            else -> true
        }
    }

    fun hasAdvertisePermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hasConnectPermission(context) &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_ADVERTISE
                ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun hasPostNotificationsPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun getRequiredRuntimePermissions(): List<String> {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.POST_NOTIFICATIONS
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> listOf(
                Manifest.permission.ACCESS_FINE_LOCATION
            )
            else -> emptyList()
        }
    }

    fun hasAllRuntimePermissions(context: Context): Boolean {
        val perms = getRequiredRuntimePermissions()
        if (perms.isEmpty()) return true
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.M..Build.VERSION_CODES.P) {
            return hasScanPermission(context)
        }
        return perms.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun isBluetoothEnabled(context: Context): Boolean {
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return try {
            btManager?.adapter?.isEnabled == true
        } catch (_: SecurityException) {
            false
        }
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        return try {
            NotificationManagerCompat.getEnabledListenerPackages(context)
                .contains(context.packageName)
        } catch (_: Exception) {
            false
        }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        } else {
            true
        }
    }

    fun checkPeripheralSupport(context: Context): PeripheralSupportStatus {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            return PeripheralSupportStatus.UNSUPPORTED
        }
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter ?: return PeripheralSupportStatus.UNSUPPORTED
        val enabled = try {
            adapter.isEnabled
        } catch (_: SecurityException) {
            false
        }
        if (!enabled) {
            return PeripheralSupportStatus.BLUETOOTH_DISABLED
        }
        return try {
            if (adapter.isMultipleAdvertisementSupported && adapter.bluetoothLeAdvertiser != null) {
                PeripheralSupportStatus.SUPPORTED
            } else {
                PeripheralSupportStatus.UNSUPPORTED
            }
        } catch (_: Exception) {
            PeripheralSupportStatus.UNSUPPORTED
        }
    }
}
