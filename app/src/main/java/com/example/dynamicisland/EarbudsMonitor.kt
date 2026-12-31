package com.example.dynamicisland

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * Detects newly connected earbuds / headphones via [AudioDeviceCallback].
 * Requires NO Bluetooth runtime permission and performs zero polling.
 */
class EarbudsMonitor(context: Context) {

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var registered = false
    private var hasSeenInitialSnapshot = false
    private val knownDeviceIds = mutableSetOf<Int>()

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            val devices = addedDevices.orEmpty().filter { isSupportedHeadset(it) }
            if (!hasSeenInitialSnapshot) {
                hasSeenInitialSnapshot = true
                devices.forEach { knownDeviceIds.add(it.id) }
                return
            }

            val newlyConnected = devices.lastOrNull { knownDeviceIds.add(it.id) } ?: return
            val name = newlyConnected.productName?.toString()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: if (isWired(newlyConnected.type)) "Headphones" else "Earbuds"

            IslandStateController.showEarbudsConnected(name)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            removedDevices.orEmpty().forEach { knownDeviceIds.remove(it.id) }
        }
    }

    fun start() {
        if (registered) return
        hasSeenInitialSnapshot = false
        knownDeviceIds.clear()
        audioManager.registerAudioDeviceCallback(callback, mainHandler)
        registered = true
    }

    fun stop() {
        if (registered) {
            runCatching { audioManager.unregisterAudioDeviceCallback(callback) }
            registered = false
        }
        hasSeenInitialSnapshot = false
        knownDeviceIds.clear()
    }

    private fun isSupportedHeadset(device: AudioDeviceInfo): Boolean {
        if (!device.isSink) return false
        return when (device.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET -> true
            else -> false
        }
    }

    private fun isWired(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET
}
