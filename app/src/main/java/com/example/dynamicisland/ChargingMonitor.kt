package com.example.dynamicisland

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/**
 * Listens for power connect/disconnect broadcasts and pushes a 3-second
 * charging event with the current battery percentage into [IslandStateController].
 * Zero polling.
 */
class ChargingMonitor(private val context: Context) {

    private var registered = false

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_POWER_CONNECTED -> {
                    IslandStateController.showCharging(readCurrentBatteryInfo())
                }

                Intent.ACTION_POWER_DISCONNECTED -> {
                    IslandStateController.clearCharging()
                }
            }
        }
    }

    fun start() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        context.registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        registered = true
    }

    fun stop() {
        if (registered) {
            runCatching { context.unregisterReceiver(powerReceiver) }
            registered = false
        }
        IslandStateController.clearCharging()
    }

    private fun readCurrentBatteryInfo(): ChargingInfo {
        val batteryIntent = context.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = if (level >= 0 && scale > 0) {
            ((level * 100f) / scale).toInt().coerceIn(0, 100)
        } else {
            0
        }
        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val isAc = plugged == BatteryManager.BATTERY_PLUGGED_AC
        return ChargingInfo(
            batteryPercent = percent,
            isFastCharging = isAc,
        )
    }
}
