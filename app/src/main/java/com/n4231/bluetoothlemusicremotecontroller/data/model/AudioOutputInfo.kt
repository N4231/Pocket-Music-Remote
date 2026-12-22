package com.n4231.bluetoothlemusicremotecontroller.data.model

import kotlinx.serialization.Serializable

@Serializable
data class AudioOutputInfo(
    val type: String = TYPE_UNKNOWN,
    val name: String = "未検出",
    val battery: Int = -1,
    val addressSuffix: String = "",
    val deviceBattery: Int = -1,
    val isDeviceCharging: Boolean = false
) {
    companion object {
        const val TYPE_BLUETOOTH = "bluetooth"
        const val TYPE_WIRED = "wired"
        const val TYPE_USB = "usb"
        const val TYPE_SPEAKER = "speaker"
        const val TYPE_UNKNOWN = "unknown"
    }
}
