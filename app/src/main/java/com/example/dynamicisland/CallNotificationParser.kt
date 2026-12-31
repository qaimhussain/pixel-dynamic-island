package com.example.dynamicisland

import android.app.Notification
import android.service.notification.StatusBarNotification

/**
 * Extracts incoming / ongoing call state from system notifications.
 * Only inspects notifications categorized as calls or using CallStyle.
 */
object CallNotificationParser {

    fun parse(sbn: StatusBarNotification): IslandContent? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras ?: return null
        val template = extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()

        val isCall = notification.category == Notification.CATEGORY_CALL ||
            template.contains("CallStyle", ignoreCase = true)
        if (!isCall) return null

        val callerName = extras.getCharSequence(Notification.EXTRA_TITLE)
            ?.toString()
            ?.takeIf { it.isNotBlank() }
            ?: "Call"

        val text = extras.getCharSequence(Notification.EXTRA_TEXT)
            ?.toString()
            ?.takeIf { it.isNotBlank() }

        val callType = extras.getInt("android.callType", -1)
        val isIncoming = callType == 1 ||
            (notification.flags and Notification.FLAG_INSISTENT) != 0 ||
            text?.contains("incoming", ignoreCase = true) == true

        val actions = notification.actions.orEmpty()
        val firstAction = actions.getOrNull(0)
        val secondAction = actions.getOrNull(1)

        val usesChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        val startedAtWallMs = if (usesChronometer && !isIncoming && notification.`when` > 0L) {
            notification.`when`
        } else {
            null
        }

        val statusText = text ?: if (isIncoming) "Incoming call" else "Ongoing call"

        return IslandContent(
            title = callerName,
            subtitle = statusText,
            sourcePackage = sbn.packageName,
            contentIntent = notification.contentIntent,
            call = CallInfo(
                notificationKey = sbn.key,
                callerName = callerName,
                statusText = statusText,
                isIncoming = isIncoming,
                startedAtWallMs = startedAtWallMs,
                primaryActionLabel = firstAction?.title?.toString(),
                primaryActionIntent = firstAction?.actionIntent,
                secondaryActionLabel = secondAction?.title?.toString(),
                secondaryActionIntent = secondAction?.actionIntent,
            )
        )
    }
}
