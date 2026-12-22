package com.n4231.bluetoothlemusicremotecontroller.media

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.n4231.bluetoothlemusicremotecontroller.ble.BlePermissionHelper
import com.n4231.bluetoothlemusicremotecontroller.data.model.AudioOutputInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Monitors the active audio output path (Bluetooth A2DP/BLE Audio + battery via reflection,
 * USB DAC, Wired headphones, or Built-in speaker) across API 21..35.
 */
class AudioOutputMonitor(
    private val context: Context
) {
    companion object {
        private const val TAG = "AudioOutputMonitor"
        private const val ACTION_BATTERY_LEVEL_CHANGED =
            "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothA2dp: BluetoothA2dp? = null
    private var isStarted = false
    private var receiverRegistered = false

    private var audioDeviceCallback: Any? = null

    private val _audioOutput = MutableStateFlow(
        AudioOutputInfo(
            type = AudioOutputInfo.TYPE_SPEAKER,
            name = "端末スピーカー",
            battery = -1
        )
    )
    val audioOutput: StateFlow<AudioOutputInfo> = _audioOutput.asStateFlow()

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile == BluetoothProfile.A2DP) {
                bluetoothA2dp = proxy as? BluetoothA2dp
                refreshCurrentOutput()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.A2DP) {
                bluetoothA2dp = null
                refreshCurrentOutput()
            }
        }
    }

    private val routingBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            refreshCurrentOutput()
        }
    }

    fun start() {
        if (isStarted) {
            refreshCurrentOutput()
            return
        }
        isStarted = true

        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter
        bluetoothAdapter = adapter
        if (adapter != null) {
            try {
                adapter.getProfileProxy(context, profileListener, BluetoothProfile.A2DP)
            } catch (e: Exception) {
                Log.w(TAG, "getProfileProxy(A2DP) failed", e)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            registerApi23AudioCallback()
        }

        registerRoutingBroadcasts()
        refreshCurrentOutput()
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            unregisterApi23AudioCallback()
        }
        unregisterRoutingBroadcasts()

        val proxy = bluetoothA2dp
        bluetoothA2dp = null
        if (proxy != null) {
            try {
                bluetoothAdapter?.closeProfileProxy(BluetoothProfile.A2DP, proxy)
            } catch (_: Exception) {
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun registerApi23AudioCallback() {
        if (audioDeviceCallback != null) return
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                refreshCurrentOutput()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                refreshCurrentOutput()
            }
        }
        audioDeviceCallback = cb
        audioManager.registerAudioDeviceCallback(cb, mainHandler)
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun unregisterApi23AudioCallback() {
        val cb = audioDeviceCallback as? AudioDeviceCallback ?: return
        audioDeviceCallback = null
        try {
            audioManager.unregisterAudioDeviceCallback(cb)
        } catch (_: Exception) {
        }
    }

    private fun registerRoutingBroadcasts() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_HEADSET_PLUG)
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(ACTION_BATTERY_LEVEL_CHANGED)
        }
        try {
            ContextCompat.registerReceiver(
                context,
                routingBroadcastReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            receiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Failed registering audio routing receiver", e)
        }
    }

    private fun unregisterRoutingBroadcasts() {
        if (!receiverRegistered) return
        receiverRegistered = false
        try {
            context.unregisterReceiver(routingBroadcastReceiver)
        } catch (_: Exception) {
        }
    }

    fun refreshCurrentOutput(): AudioOutputInfo {
        val resolved = queryCurrentOutput()
        _audioOutput.value = resolved
        return resolved
    }

    @SuppressLint("MissingPermission")
    private fun queryCurrentOutput(): AudioOutputInfo {
        val (deviceBattery, isCharging) = queryDeviceBattery()
        val base = queryAudioRoutingOnly()
        return base.copy(
            deviceBattery = deviceBattery,
            isDeviceCharging = isCharging
        )
    }

    private fun queryDeviceBattery(): Pair<Int, Boolean> {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (intent == null) return -1 to false
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val pct = if (level >= 0 && scale > 0) {
                ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
            } else {
                -1
            }
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            pct to charging
        } catch (_: Exception) {
            -1 to false
        }
    }

    @SuppressLint("MissingPermission")
    private fun queryAudioRoutingOnly(): AudioOutputInfo {
        val hasBtConnectPerm = BlePermissionHelper.hasConnectPermission(context)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)

            // 1. Check Bluetooth A2DP / BLE Audio
            val btDeviceInfo = devices.firstOrNull { isBluetoothAudioType(it.type) }
            if (btDeviceInfo != null) {
                val a2dpDevice = if (hasBtConnectPerm) {
                    try {
                        bluetoothA2dp?.connectedDevices?.firstOrNull()
                    } catch (_: SecurityException) {
                        null
                    }
                } else {
                    null
                }
                val resolvedName = resolveBluetoothDeviceName(a2dpDevice, btDeviceInfo)
                val battery = resolveBatteryLevel(a2dpDevice)
                val suffix = a2dpDevice?.address?.takeLast(5) ?: ""
                return AudioOutputInfo(
                    type = AudioOutputInfo.TYPE_BLUETOOTH,
                    name = resolvedName,
                    battery = battery,
                    addressSuffix = suffix
                )
            }

            // 2. Check USB DAC / USB Headset
            val usbDeviceInfo = devices.firstOrNull { isUsbAudioType(it.type) }
            if (usbDeviceInfo != null) {
                val productName = usbDeviceInfo.productName?.toString()?.trim().orEmpty()
                val label = if (productName.isNotBlank() && productName != Build.MODEL) {
                    productName
                } else {
                    "USB DAC / オーディオ"
                }
                return AudioOutputInfo(
                    type = AudioOutputInfo.TYPE_USB,
                    name = label,
                    battery = -1
                )
            }

            // 3. Check Wired Headset / Headphones
            val wiredDeviceInfo = devices.firstOrNull { isWiredAudioType(it.type) }
            if (wiredDeviceInfo != null) {
                return AudioOutputInfo(
                    type = AudioOutputInfo.TYPE_WIRED,
                    name = "有線オーディオ",
                    battery = -1
                )
            }
        } else {
            // API 21..22 Fallback
            val a2dpDevice = if (hasBtConnectPerm) {
                try {
                    bluetoothA2dp?.connectedDevices?.firstOrNull()
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }
            if (a2dpDevice != null) {
                val name = try {
                    a2dpDevice.name ?: "Bluetooth オーディオ"
                } catch (_: SecurityException) {
                    "Bluetooth オーディオ"
                }
                return AudioOutputInfo(
                    type = AudioOutputInfo.TYPE_BLUETOOTH,
                    name = name,
                    battery = resolveBatteryLevel(a2dpDevice),
                    addressSuffix = a2dpDevice.address?.takeLast(5) ?: ""
                )
            }

            @Suppress("DEPRECATION")
            if (audioManager.isWiredHeadsetOn) {
                return AudioOutputInfo(
                    type = AudioOutputInfo.TYPE_WIRED,
                    name = "有線オーディオ",
                    battery = -1
                )
            }
        }

        return AudioOutputInfo(
            type = AudioOutputInfo.TYPE_SPEAKER,
            name = "端末スピーカー",
            battery = -1
        )
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun isBluetoothAudioType(type: Int): Boolean {
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        ) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                type == AudioDeviceInfo.TYPE_BLE_SPEAKER
            ) {
                return true
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (type == AudioDeviceInfo.TYPE_BLE_BROADCAST) {
                return true
            }
        }
        return false
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun isUsbAudioType(type: Int): Boolean {
        if (type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        ) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (type == AudioDeviceInfo.TYPE_USB_HEADSET) {
                return true
            }
        }
        return false
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun isWiredAudioType(type: Int): Boolean {
        return type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            type == AudioDeviceInfo.TYPE_LINE_ANALOG ||
            type == AudioDeviceInfo.TYPE_LINE_DIGITAL
    }

    @RequiresApi(Build.VERSION_CODES.M)
    @SuppressLint("MissingPermission")
    private fun resolveBluetoothDeviceName(
        a2dpDevice: BluetoothDevice?,
        info: AudioDeviceInfo
    ): String {
        if (a2dpDevice != null && BlePermissionHelper.hasConnectPermission(context)) {
            val btName = try {
                a2dpDevice.name
            } catch (_: SecurityException) {
                null
            }
            if (!btName.isNullOrBlank()) return btName
        }
        val prodName = info.productName?.toString()?.trim()
        if (!prodName.isNullOrBlank() && prodName != Build.MODEL) {
            return prodName
        }
        return "Bluetooth オーディオ"
    }

    private fun resolveBatteryLevel(device: BluetoothDevice?): Int {
        if (device == null || !BlePermissionHelper.hasConnectPermission(context)) return -1
        return try {
            val method = device.javaClass.getMethod("getBatteryLevel")
            val level = (method.invoke(device) as? Int) ?: -1
            if (level in 0..100) level else -1
        } catch (_: Exception) {
            -1
        }
    }
}
