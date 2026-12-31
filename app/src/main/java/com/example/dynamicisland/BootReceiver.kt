package com.example.dynamicisland

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log

/**
 * Ensures the NotificationListenerService rebinds promptly after device reboot / unlock.
 * Android restarts the enabled AccessibilityService automatically.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_USER_UNLOCKED
        ) {
            return
        }

        Log.d(TAG, "BootReceiver received $action")
        runCatching {
            val expected = ComponentName(context, IslandNotificationListenerService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            val isEnabled = enabled.split(':')
                .mapNotNull { ComponentName.unflattenFromString(it) }
                .any { it == expected }

            if (isEnabled) {
                NotificationListenerService.requestRebind(expected)
            }
        }.onFailure { error ->
            Log.e(TAG, "BootReceiver requestRebind failed", error)
        }
    }

    companion object {
        private const val TAG = "DynamicIsland"
    }
}
