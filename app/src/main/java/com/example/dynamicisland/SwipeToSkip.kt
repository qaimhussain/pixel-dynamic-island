package com.example.dynamicisland

import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs

enum class SwipeSkipDirection {
    NEXT,
    PREVIOUS,
}

/**
 * In-process gesture & visual pull state for Swipe-to-Skip on the compact music pill.
 * Disabled by default: when [enabled] is false, no drag listeners or animations run.
 */
object SwipeToSkipController {
    private const val TAG = "SwipeToSkip"

    const val TRIGGER_DISTANCE_DP = 24f
    const val MAX_PULL_DP = 16f
    const val FAST_FLING_DP_PER_SEC = 420f

    var enabled by mutableStateOf(false)
        private set

    var dragOffsetPx by mutableFloatStateOf(0f)
        private set

    var isDragging by mutableStateOf(false)
        private set

    fun applyEnabled(value: Boolean) {
        enabled = value
        if (!value) {
            reset()
        }
    }

    fun updateDrag(offsetPx: Float) {
        isDragging = true
        dragOffsetPx = offsetPx
    }

    fun reset() {
        isDragging = false
        dragOffsetPx = 0f
    }

    /**
     * Softly resists the pill's visual displacement and caps it strictly at [MAX_PULL_DP].
     * Never used for trigger detection — trigger always uses raw finger distance.
     */
    fun applyResistance(rawDxPx: Float, density: Float): Float {
        if (density <= 0f) return 0f
        val maxPullPx = MAX_PULL_DP * density
        val resisted = rawDxPx / (1f + abs(rawDxPx) / (maxPullPx * 2.2f))
        return resisted.coerceIn(-maxPullPx, maxPullPx)
    }

    fun resolveDirection(
        rawDxPx: Float,
        rawVelocityXPxPerSec: Float,
        density: Float,
    ): SwipeSkipDirection? {
        if (density <= 0f) return null
        val thresholdPx = TRIGGER_DISTANCE_DP * density
        val flingThresholdPx = FAST_FLING_DP_PER_SEC * density
        return when {
            rawDxPx <= -thresholdPx || rawVelocityXPxPerSec <= -flingThresholdPx -> SwipeSkipDirection.NEXT
            rawDxPx >= thresholdPx || rawVelocityXPxPerSec >= flingThresholdPx -> SwipeSkipDirection.PREVIOUS
            else -> null
        }
    }

    internal fun logDrag(message: String) {
        Log.d(TAG, message)
    }
}

/**
 * Handles horizontal swipe gestures on the compact touch window ONLY when
 * [SwipeToSkipController.enabled] is true and music is the active compact pill.
 *
 * - Measures raw finger distance (event.rawX - downRawX), never the pill's resisted offset.
 * - Triggers once when raw drag reaches 24dp (even if finger leaves the pill area or cancels later),
 *   or on a quick flick on release even if shorter than 24dp.
 * - Fires one haptic tick right at the trigger point.
 * - Leaves taps and long presses intact using scaledTouchSlop.
 */
class SwipeToSkipTouchHandler(view: View) {
    private val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop
    private val density = view.resources.displayMetrics.density

    private var downRawX = 0f
    private var downRawY = 0f
    private var horizontalActive = false
    private var hasSkippedThisDrag = false

    // Lightweight raw-coordinate ring buffer for accurate rawX velocity even outside pill bounds.
    private val sampleRawX = FloatArray(6)
    private val sampleTimeMs = LongArray(6)
    private var sampleCount = 0
    private var sampleWriteIdx = 0

    fun onTouch(view: View, event: MotionEvent): Boolean {
        if (!SwipeToSkipController.enabled ||
            IslandStateController.state != IslandState.COMPACT ||
            IslandStateController.content?.media == null
        ) {
            cleanup()
            return false
        }

        val media = IslandStateController.content?.media ?: return false
        val thresholdPx = SwipeToSkipController.TRIGGER_DISTANCE_DP * density
        val flingThresholdPx = SwipeToSkipController.FAST_FLING_DP_PER_SEC * density

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cleanup()
                downRawX = event.rawX
                downRawY = event.rawY
                recordSample(event.rawX, event.eventTime)
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                recordSample(event.rawX, event.eventTime)
                val rawDx = event.rawX - downRawX
                val rawDy = event.rawY - downRawY

                if (!horizontalActive) {
                    if (abs(rawDx) > touchSlop && abs(rawDx) > abs(rawDy)) {
                        horizontalActive = true
                        SwipeToSkipController.logDrag(
                            "START rawDx=${formatDp(rawDx)}dp (${rawDx.toInt()}px) " +
                                "slop=${touchSlop}px threshold=${SwipeToSkipController.TRIGGER_DISTANCE_DP}dp (${thresholdPx.toInt()}px)"
                        )
                    } else {
                        return false
                    }
                }

                // Cap pill visual movement to 16dp max; keep measuring rawDx independently.
                val visualOffset = SwipeToSkipController.applyResistance(rawDx, density)
                SwipeToSkipController.updateDrag(visualOffset)

                if (!hasSkippedThisDrag && abs(rawDx) >= thresholdPx) {
                    val direction = if (rawDx < 0f) SwipeSkipDirection.NEXT else SwipeSkipDirection.PREVIOUS
                    tryFireSkipOnce(
                        view = view,
                        media = media,
                        direction = direction,
                        reason = "distance",
                        rawDx = rawDx,
                        rawVx = 0f,
                        thresholdPx = thresholdPx,
                        flingThresholdPx = flingThresholdPx,
                    )
                }
                return true
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                recordSample(event.rawX, event.eventTime)
                if (!horizontalActive) {
                    cleanup()
                    return false
                }

                val rawDx = event.rawX - downRawX
                val rawVx = computeRawVelocityX()

                // Allow quick shorter flicks to trigger on release if drag didn't already fire.
                if (event.actionMasked == MotionEvent.ACTION_UP && !hasSkippedThisDrag) {
                    val direction = SwipeToSkipController.resolveDirection(
                        rawDxPx = rawDx,
                        rawVelocityXPxPerSec = rawVx,
                        density = density,
                    )
                    if (direction != null) {
                        tryFireSkipOnce(
                            view = view,
                            media = media,
                            direction = direction,
                            reason = "flick",
                            rawDx = rawDx,
                            rawVx = rawVx,
                            thresholdPx = thresholdPx,
                            flingThresholdPx = flingThresholdPx,
                        )
                    } else {
                        SwipeToSkipController.logDrag(
                            "NO_SKIP action=UP rawDx=${formatDp(rawDx)}dp (${rawDx.toInt()}px) " +
                                "threshold=${SwipeToSkipController.TRIGGER_DISTANCE_DP}dp (${thresholdPx.toInt()}px) " +
                                "vx=${formatDp(rawVx)}dp/s fling=${SwipeToSkipController.FAST_FLING_DP_PER_SEC}dp/s"
                        )
                    }
                } else if (event.actionMasked == MotionEvent.ACTION_CANCEL && !hasSkippedThisDrag) {
                    SwipeToSkipController.logDrag(
                        "CANCEL rawDx=${formatDp(rawDx)}dp (${rawDx.toInt()}px) " +
                            "threshold=${SwipeToSkipController.TRIGGER_DISTANCE_DP}dp (${thresholdPx.toInt()}px)"
                    )
                }

                cleanup()
                return true
            }
        }
        return false
    }

    private fun tryFireSkipOnce(
        view: View,
        media: MediaPlaybackInfo,
        direction: SwipeSkipDirection,
        reason: String,
        rawDx: Float,
        rawVx: Float,
        thresholdPx: Float,
        flingThresholdPx: Float,
    ) {
        val canSkip = when (direction) {
            SwipeSkipDirection.NEXT -> media.canSkipNext
            SwipeSkipDirection.PREVIOUS -> media.canSkipPrevious
        }
        if (!canSkip) {
            SwipeToSkipController.logDrag(
                "BLOCKED dir=$direction reason=$reason rawDx=${formatDp(rawDx)}dp canSkip=false"
            )
            return
        }
        hasSkippedThisDrag = true
        SwipeToSkipController.logDrag(
            "TRIGGER dir=$direction reason=$reason rawDx=${formatDp(rawDx)}dp (${rawDx.toInt()}px) " +
                "threshold=${SwipeToSkipController.TRIGGER_DISTANCE_DP}dp (${thresholdPx.toInt()}px) " +
                "vx=${formatDp(rawVx)}dp/s flingThreshold=${SwipeToSkipController.FAST_FLING_DP_PER_SEC}dp/s (${flingThresholdPx.toInt()}px/s)"
        )
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        when (direction) {
            SwipeSkipDirection.NEXT -> media.onNext()
            SwipeSkipDirection.PREVIOUS -> media.onPrevious()
        }
    }

    private fun recordSample(rawX: Float, eventTimeMs: Long) {
        sampleRawX[sampleWriteIdx] = rawX
        sampleTimeMs[sampleWriteIdx] = eventTimeMs
        sampleWriteIdx = (sampleWriteIdx + 1) % sampleRawX.size
        if (sampleCount < sampleRawX.size) sampleCount++
    }

    private fun computeRawVelocityX(): Float {
        if (sampleCount < 2) return 0f
        val oldestIdx = (sampleWriteIdx - sampleCount + sampleRawX.size) % sampleRawX.size
        val newestIdx = (sampleWriteIdx - 1 + sampleRawX.size) % sampleRawX.size
        val dtMs = sampleTimeMs[newestIdx] - sampleTimeMs[oldestIdx]
        if (dtMs <= 0L) return 0f
        return (sampleRawX[newestIdx] - sampleRawX[oldestIdx]) * (1_000f / dtMs.toFloat())
    }

    private fun formatDp(px: Float): String =
        if (density > 0f) String.format("%.1f", px / density) else "0.0"

    fun cleanup() {
        horizontalActive = false
        hasSkippedThisDrag = false
        sampleCount = 0
        sampleWriteIdx = 0
        SwipeToSkipController.reset()
    }
}
