package com.example.dynamicisland

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager

/**
 * Listens for [AudioManager.RINGER_MODE_CHANGED_ACTION] and triggers a 2s temporary
 * Silent / Vibrate / Ring indicator in [IslandStateController]. Zero polling.
 */
class RingerMonitor(private val context: Context) {

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var registered = false
    private var lastMode: Int = AudioManager.RINGER_MODE_NORMAL

    private val ringerReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != AudioManager.RINGER_MODE_CHANGED_ACTION) return
            val newMode = intent.getIntExtra(
                AudioManager.EXTRA_RINGER_MODE,
                audioManager.ringerMode
            )
            // Skip duplicate sticky broadcast fired immediately on registration.
            if (newMode == lastMode) return
            lastMode = newMode

            val mapped = when (newMode) {
                AudioManager.RINGER_MODE_SILENT -> RingerModeType.SILENT
                AudioManager.RINGER_MODE_VIBRATE -> RingerModeType.VIBRATE
                else -> RingerModeType.RING
            }
            IslandStateController.showRingerMode(mapped)
        }
    }

    fun start() {
        if (registered) return
        lastMode = audioManager.ringerMode
        val filter = IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION)
        context.registerReceiver(ringerReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        registered = true
    }

    fun stop() {
        if (registered) {
            runCatching { context.unregisterReceiver(ringerReceiver) }
            registered = false
        }
    }
}
