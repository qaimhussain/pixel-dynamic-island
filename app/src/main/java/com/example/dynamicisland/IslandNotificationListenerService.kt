package com.example.dynamicisland

import android.content.ComponentName
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * Routes system notifications and media session callbacks into [IslandStateController].
 * - Calls: parsed via [CallNotificationParser]
 * - Timers/Stopwatch: parsed via [TimerNotificationParser]
 * - Media: monitored via [MediaSessionMonitor]
 * (General notification pop-ups are disabled; this service remains strictly for calls, timers, and media.)
 */
class IslandNotificationListenerService : NotificationListenerService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var mediaSessionMonitor: MediaSessionMonitor

    override fun onCreate() {
        super.onCreate()
        val componentName = ComponentName(this, IslandNotificationListenerService::class.java)
        mediaSessionMonitor = MediaSessionMonitor(this, componentName)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching { mediaSessionMonitor.start() }.onFailure {
            Log.e(TAG, "mediaSessionMonitor.start failed", it)
        }
        runCatching { activeNotifications }.getOrNull()?.forEach { sbn ->
            runCatching { handlePosted(sbn) }
                .onFailure { Log.e(TAG, "initial scan failed", it) }
        }
    }

    override fun onListenerDisconnected() {
        runCatching { mediaSessionMonitor.stop() }.onFailure {
            Log.e(TAG, "mediaSessionMonitor.stop failed", it)
        }
        postMainImmediate { IslandStateController.clearNotifications() }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        runCatching { mediaSessionMonitor.stop() }.onFailure {
            Log.e(TAG, "mediaSessionMonitor.stop failed", it)
        }
        postMainImmediate { IslandStateController.clearNotifications() }
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        if (sbn != null) {
            runCatching { handlePosted(sbn) }
                .onFailure { Log.e(TAG, "handlePosted failed", it) }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        postMainImmediate {
            runCatching {
                IslandStateController.clearCallByKey(key)
                IslandStateController.clearTimerByKey(key)
            }.onFailure { Log.e(TAG, "onNotificationRemoved failed", it) }
        }
    }

    private fun handlePosted(sbn: StatusBarNotification) {
        val receivedWallMs = System.currentTimeMillis()
        val call = CallNotificationParser.parse(sbn)
        if (call != null) {
            postMainImmediate { IslandStateController.setCall(call) }
            return
        }

        val timer = TimerNotificationParser.parse(sbn, receivedWallMs)
        if (timer != null) {
            postMainImmediate {
                IslandStateController.setTimer(timer)
                val info = timer.timer
                if (info != null) {
                    val now = System.currentTimeMillis()
                    Log.d(
                        TAG,
                        "ISLAND_TIMER_SET postToSet=${now - info.postedWallMs}ms " +
                            "recvToSet=${now - info.receivedWallMs}ms label='${info.label}' " +
                            "paused=${info.isPaused} actions=${info.actions.map { it.label }}"
                    )
                }
            }
        }
    }

    private fun postMainImmediate(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.postAtFrontOfQueue(action)
        }
    }

    companion object {
        private const val TAG = "DynamicIsland"
    }
}
