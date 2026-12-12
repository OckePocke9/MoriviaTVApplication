package com.morivia.tv.data

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

/** Which loudspeakers the sound goes to now, as a name a sound delay can be remembered under. */
// Newer device types are plain numbers; on an older system they simply never match.
@android.annotation.SuppressLint("InlinedApi")
fun audioOutputKey(context: Context): String {
    val devices = context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    // What is plugged in or paired takes the sound before the television's own speakers.
    val order = listOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        26, 27, // Bluetooth LE headset and speaker
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        29, // HDMI eARC
        AudioDeviceInfo.TYPE_HDMI_ARC,
        AudioDeviceInfo.TYPE_HDMI,
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
    )
    val device = order.firstNotNullOfOrNull { type -> devices.firstOrNull { it.type == type } } ?: return "default"
    return "${device.type}:${device.productName}"
}
