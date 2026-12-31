package com.example.dynamicisland

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Monitors active media sessions via [MediaSessionManager] and [MediaController.Callback].
 * Purely event-driven with zero polling. Caches album art and gradient colors strictly per track.
 */
class MediaSessionMonitor(
    context: Context,
    private val listenerComponent: ComponentName,
) {
    private val mediaSessionManager = context.getSystemService(MediaSessionManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    // Keep album art gradient extraction off the main thread.
    private val colorExecutor = Executors.newSingleThreadExecutor()

    private var activeController: MediaController? = null
    private var sessionsListenerRegistered = false

    // Reload album art and gradient ONLY when the track itself changes.
    private var cachedTrackId: String? = null
    private var cachedAlbumArt: Bitmap? = null
    private var cachedAccentArgb: Int = Color.rgb(0x34, 0xC7, 0x59)
    private var cachedSecondaryArgb: Int = Color.rgb(0x16, 0x1A, 0x1E)

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            selectActiveController(controllers.orEmpty())
        }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            pushMediaState()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            pushMediaState()
        }

        override fun onSessionDestroyed() {
            refreshActiveSessions()
        }
    }

    fun start() {
        if (!sessionsListenerRegistered) {
            runCatching {
                mediaSessionManager.addOnActiveSessionsChangedListener(
                    sessionsChangedListener,
                    listenerComponent,
                    mainHandler
                )
                sessionsListenerRegistered = true
            }
        }
        refreshActiveSessions()
    }

    fun stop() {
        detachActiveController()
        if (sessionsListenerRegistered) {
            runCatching {
                mediaSessionManager.removeOnActiveSessionsChangedListener(sessionsChangedListener)
            }
            sessionsListenerRegistered = false
        }
        clearTrackCache()
        mainHandler.post { IslandStateController.clearMedia() }
    }

    private fun detachActiveController() {
        activeController?.let { old ->
            runCatching { old.unregisterCallback(controllerCallback) }
        }
        activeController = null
    }

    private fun clearTrackCache() {
        cachedTrackId = null
        cachedAlbumArt = null
        cachedAccentArgb = Color.rgb(0x34, 0xC7, 0x59)
        cachedSecondaryArgb = Color.rgb(0x16, 0x1A, 0x1E)
    }

    private fun refreshActiveSessions() {
        val controllers = runCatching {
            mediaSessionManager.getActiveSessions(listenerComponent)
        }.getOrDefault(emptyList())
        selectActiveController(controllers)
    }

    private fun selectActiveController(controllers: List<MediaController>) {
        val next = controllers.firstOrNull { isPlayingOrBuffering(it.playbackState) }
            ?: controllers.firstOrNull()

        if (next?.sessionToken != activeController?.sessionToken) {
            detachActiveController()
            activeController = next
            activeController?.let {
                runCatching { it.registerCallback(controllerCallback, mainHandler) }
            }
        }

        if (activeController == null) {
            clearTrackCache()
            mainHandler.post { IslandStateController.clearMedia() }
        } else {
            pushMediaState()
        }
    }

    private fun pushMediaState() {
        val controller = activeController ?: run {
            clearTrackCache()
            mainHandler.post { IslandStateController.clearMedia() }
            return
        }

        val playbackState = controller.playbackState
        val metadata = controller.metadata
        val stateCode = playbackState?.state ?: PlaybackState.STATE_NONE

        if (stateCode == PlaybackState.STATE_NONE || stateCode == PlaybackState.STATE_STOPPED) {
            mainHandler.post { IslandStateController.clearMedia() }
            return
        }

        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?.takeIf { it.isNotBlank() }
            ?: "Playing media"

        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                ?.takeIf { it.isNotBlank() }
            ?: ""

        val durationMs = (metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
            .coerceAtLeast(0L)
        val trackId = "${controller.packageName}|$title|$artist|$durationMs"

        if (trackId != cachedTrackId) {
            cachedTrackId = trackId
            val freshArt = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            cachedAlbumArt = freshArt
            extractColorsAsync(trackId, freshArt)
        } else if (cachedAlbumArt == null) {
            // Some players emit album art slightly after initial track title metadata.
            val lateArt = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            if (lateArt != null) {
                cachedAlbumArt = lateArt
                extractColorsAsync(trackId, lateArt)
            }
        }

        val positionMs = (playbackState?.position ?: 0L).coerceAtLeast(0L)
        val lastUpdateMs = playbackState?.lastPositionUpdateTime ?: 0L
        val playbackSpeed = (playbackState?.playbackSpeed ?: 1f).let { if (it == 0f) 1f else it }
        val isPlaying = stateCode == PlaybackState.STATE_PLAYING ||
            stateCode == PlaybackState.STATE_BUFFERING
        val actions = playbackState?.actions ?: 0L
        val canSeek = (actions and PlaybackState.ACTION_SEEK_TO) != 0L && durationMs > 0L
        val canSkipNext = (actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L
        val canSkipPrevious = (actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L

        val mediaInfo = MediaPlaybackInfo(
            trackId = trackId,
            title = title,
            artist = artist,
            albumArt = cachedAlbumArt,
            accentColorArgb = cachedAccentArgb,
            secondaryColorArgb = cachedSecondaryArgb,
            isPlaying = isPlaying,
            canSeek = canSeek,
            canSkipNext = canSkipNext,
            canSkipPrevious = canSkipPrevious,
            durationMs = durationMs,
            positionMs = positionMs,
            playbackSpeed = playbackSpeed,
            lastPositionUpdateElapsedMs = lastUpdateMs,
            onPrevious = { controller.transportControls.skipToPrevious() },
            onPlayPause = {
                val current = controller.playbackState?.state
                if (current == PlaybackState.STATE_PLAYING ||
                    current == PlaybackState.STATE_BUFFERING
                ) {
                    controller.transportControls.pause()
                } else {
                    controller.transportControls.play()
                }
            },
            onNext = { controller.transportControls.skipToNext() },
            onSeekTo = { position -> controller.transportControls.seekTo(position) },
        )

        val item = IslandContent(
            title = title,
            subtitle = artist,
            sourcePackage = controller.packageName,
            contentIntent = controller.sessionActivity,
            media = mediaInfo,
        )

        mainHandler.post { IslandStateController.updateMedia(item) }
    }

    private fun isPlayingOrBuffering(state: PlaybackState?): Boolean =
        state?.state == PlaybackState.STATE_PLAYING ||
            state?.state == PlaybackState.STATE_BUFFERING

    private fun extractColorsAsync(trackId: String, bitmap: Bitmap?) {
        if (bitmap == null) {
            cachedAccentArgb = Color.rgb(0x34, 0xC7, 0x59)
            cachedSecondaryArgb = Color.rgb(0x16, 0x1A, 0x1E)
            return
        }
        colorExecutor.execute {
            val (primary, secondary) = extractAlbumGradientColors(bitmap)
            mainHandler.post {
                if (cachedTrackId == trackId) {
                    cachedAccentArgb = primary
                    cachedSecondaryArgb = secondary
                    pushMediaState()
                }
            }
        }
    }

    private fun extractAlbumGradientColors(bitmap: Bitmap?): Pair<Int, Int> {
        val fallbackAccent = Color.rgb(0x34, 0xC7, 0x59)
        val fallbackSecondary = Color.rgb(0x16, 0x1A, 0x1E)
        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) {
            return fallbackAccent to fallbackSecondary
        }

        return runCatching {
            val scaled = Bitmap.createScaledBitmap(bitmap, 16, 16, true)
            val hsv = FloatArray(3)
            var bestColor = fallbackAccent
            var bestScore = 0f
            var bestHue = -1f
            var secondColor = fallbackSecondary
            var secondScore = 0f

            for (y in 0 until scaled.height) {
                for (x in 0 until scaled.width) {
                    val pixel = scaled.getPixel(x, y)
                    if (Color.alpha(pixel) < 128) continue
                    Color.colorToHSV(pixel, hsv)
                    val sat = hsv[1]
                    val value = hsv[2]
                    if (sat < 0.22f || value < 0.20f) continue
                    val score = sat * value
                    if (score > bestScore) {
                        bestScore = score
                        bestHue = hsv[0]
                        val brightHsv = floatArrayOf(hsv[0], sat, value.coerceAtLeast(0.68f))
                        bestColor = Color.HSVToColor(brightHsv)
                    } else if (bestHue >= 0f) {
                        val hueDiff = abs(hsv[0] - bestHue)
                        val wrappedDiff = minOf(hueDiff, 360f - hueDiff)
                        if (wrappedDiff > 28f && score > secondScore) {
                            secondScore = score
                            val darkHsv = floatArrayOf(
                                hsv[0],
                                sat.coerceAtMost(0.75f),
                                value.coerceIn(0.28f, 0.55f)
                            )
                            secondColor = Color.HSVToColor(darkHsv)
                        }
                    }
                }
            }

            if (secondScore == 0f) {
                Color.colorToHSV(bestColor, hsv)
                hsv[1] = (hsv[1] * 0.7f).coerceAtMost(0.7f)
                hsv[2] = 0.28f
                secondColor = Color.HSVToColor(hsv)
            }

            if (scaled !== bitmap) scaled.recycle()
            bestColor to secondColor
        }.getOrDefault(fallbackAccent to fallbackSecondary)
    }
}
