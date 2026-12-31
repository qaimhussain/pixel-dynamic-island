package com.example.dynamicisland

import android.app.Notification
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * Extracts running/paused timer and stopwatch state from Google Clock and standard Android
 * chronometer/countdown notifications, including all matching Pause/Resume/Reset/Stop actions.
 */
object TimerNotificationParser {

    private const val TAG = "DynamicIsland"
    private const val GOOGLE_CLOCK_PACKAGE = "com.google.android.deskclock"

    fun parse(sbn: StatusBarNotification, receivedWallMs: Long): IslandContent? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras ?: return null

        val pkg = sbn.packageName
        val channelId = notification.channelId.orEmpty()
        val category = notification.category.orEmpty()
        val key = sbn.key.orEmpty()
        val usesChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        val isCountDown = extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty().trim()
        val isOngoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0

        val isGoogleClock = pkg == GOOGLE_CLOCK_PACKAGE
        val actionTitles = notification.actions.orEmpty().map { it.title?.toString().orEmpty() }
        if (isGoogleClock) {
            val postDeltaMs = receivedWallMs - sbn.postTime
            Log.d(
                TAG,
                "CLOCK_POSTED postTime=${sbn.postTime} received=$receivedWallMs " +
                    "delta=${postDeltaMs}ms ch='$channelId' cat='$category' ongoing=$isOngoing " +
                    "chrono=$usesChronometer cd=$isCountDown when=${notification.`when`} " +
                    "title='$title' text='$text' actions=$actionTitles"
            )
        }

        val combined = "$channelId $category $key $title $text $subText".lowercase()

        // Ignore upcoming-alarm reminders from Google Clock.
        if (isGoogleClock && (
                combined.contains("upcoming") ||
                    (channelId.contains("alarm", ignoreCase = true) &&
                        !combined.contains("timer") &&
                        !combined.contains("stopwatch"))
                )
        ) {
            return null
        }

        val looksLikeStopwatch = combined.contains("stopwatch") ||
            (isGoogleClock && usesChronometer && !isCountDown)

        val looksLikeTimer = combined.contains("timer") ||
            (usesChronometer && isCountDown) ||
            (isGoogleClock && isOngoing && !looksLikeStopwatch &&
                (category == Notification.CATEGORY_ALARM ||
                    channelId.contains("timer", ignoreCase = true)))

        if (!looksLikeTimer && !looksLikeStopwatch) return null
        if (!isOngoing && !isGoogleClock && !isCountDown) return null

        val isStopwatch = looksLikeStopwatch && !isCountDown
        val nowMs = receivedWallMs
        val rawWhen = notification.`when`

        // Filter only real Pause / Resume / Reset / Stop actions that exist on the notification.
        val matchingActions = notification.actions.orEmpty().mapNotNull { action ->
            val rawTitle = action.title?.toString()?.trim().orEmpty()
            val intent = action.actionIntent ?: return@mapNotNull null
            val lower = rawTitle.lowercase()
            val isControl = lower.contains("pause") ||
                lower.contains("resume") ||
                lower.contains("start") ||
                lower.contains("reset") ||
                lower.contains("stop") ||
                lower.contains("delete") ||
                lower.contains("dismiss")
            if (isControl) TimerAction(label = rawTitle, intent = intent) else null
        }

        val hasResume = matchingActions.any {
            val l = it.label.lowercase()
            l.contains("resume") || l.contains("start")
        }
        val isPaused = hasResume || (!usesChronometer && combined.contains("paused"))

        val targetWallMs: Long
        val hasLiveClock: Boolean
        when {
            isPaused -> {
                targetWallMs = rawWhen.coerceAtLeast(0L)
                hasLiveClock = false
            }

            !isStopwatch && isCountDown && rawWhen > nowMs -> {
                targetWallMs = rawWhen
                hasLiveClock = true
            }

            !isStopwatch && usesChronometer && rawWhen > nowMs -> {
                targetWallMs = rawWhen
                hasLiveClock = true
            }

            isStopwatch && rawWhen > 0L -> {
                targetWallMs = rawWhen
                hasLiveClock = true
            }

            isStopwatch && sbn.postTime > 0L -> {
                targetWallMs = sbn.postTime
                hasLiveClock = true
            }

            else -> {
                targetWallMs = rawWhen.coerceAtLeast(0L)
                hasLiveClock = false
            }
        }

        val label = when {
            title.isNotBlank() -> title
            text.isNotBlank() -> text
            isStopwatch -> "Stopwatch"
            else -> "Timer"
        }

        val pausedText = if (isPaused) {
            listOf(title, text, subText)
                .firstOrNull { it.contains(":") }
                ?: "Paused"
        } else {
            null
        }

        return IslandContent(
            title = label,
            subtitle = if (isPaused) "Paused" else if (isStopwatch) "Running" else "Counting down",
            sourcePackage = pkg,
            contentIntent = notification.contentIntent,
            timer = TimerInfo(
                notificationKey = sbn.key,
                label = label,
                targetWallMs = targetWallMs,
                isCountDown = !isStopwatch,
                isStopwatch = isStopwatch,
                hasLiveClock = hasLiveClock,
                isPaused = isPaused,
                pausedText = pausedText,
                postedWallMs = sbn.postTime,
                receivedWallMs = receivedWallMs,
                actions = matchingActions,
            )
        )
    }
}
