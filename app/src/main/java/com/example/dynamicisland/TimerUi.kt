package com.example.dynamicisland

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private const val TAG = "DynamicIsland"

@Composable
fun CompactTimerContent(
    timer: TimerInfo,
    isScreenOn: Boolean,
    isHidden: Boolean,
) {
    val accent = if (timer.isStopwatch) Color(0xFF64D2FF) else Color(0xFFFF9F0A)
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(timer.notificationKey, timer.postedWallMs) {
        val shownMs = System.currentTimeMillis()
        Log.d(
            TAG,
            "ISLAND_TIMER_SHOWN postToShow=${shownMs - timer.postedWallMs}ms " +
                "recvToShow=${shownMs - timer.receivedWallMs}ms"
        )
    }

    LaunchedEffect(timer.targetWallMs, timer.hasLiveClock, timer.isPaused, isScreenOn, isHidden) {
        if (!isScreenOn || isHidden || !timer.hasLiveClock || timer.isPaused) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    val displayText = when {
        timer.isPaused -> timer.pausedText ?: "Paused"
        timer.hasLiveClock -> {
            val elapsedOrRemainingMs = if (timer.isCountDown) {
                (timer.targetWallMs - nowMs).coerceAtLeast(0L)
            } else {
                (nowMs - timer.targetWallMs).coerceAtLeast(0L)
            }
            formatTimerMs(elapsedOrRemainingMs)
        }
        timer.isStopwatch -> "SW"
        else -> "Timer"
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(accent)
        )
        Text(
            text = displayText,
            color = accent,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
fun ExpandedTimerContent(
    timer: TimerInfo,
    isScreenOn: Boolean,
    isHidden: Boolean,
    onActionTriggered: () -> Unit,
) {
    val accent = if (timer.isStopwatch) Color(0xFF64D2FF) else Color(0xFFFF9F0A)
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(timer.targetWallMs, timer.hasLiveClock, timer.isPaused, isScreenOn, isHidden) {
        if (!isScreenOn || isHidden || !timer.hasLiveClock || timer.isPaused) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    val displayText = when {
        timer.isPaused -> timer.pausedText ?: "Paused"
        timer.hasLiveClock -> {
            val elapsedOrRemainingMs = if (timer.isCountDown) {
                (timer.targetWallMs - nowMs).coerceAtLeast(0L)
            } else {
                (nowMs - timer.targetWallMs).coerceAtLeast(0L)
            }
            formatTimerMs(elapsedOrRemainingMs)
        }
        timer.isStopwatch -> "Running"
        else -> "Active"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = timer.label,
                color = Color(0xFFA8A8A8),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = displayText,
                color = accent,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }

        if (timer.actions.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                timer.actions.forEach { action ->
                    val lower = action.label.lowercase()
                    val bgColor = when {
                        lower.contains("stop") || lower.contains("delete") || lower.contains("dismiss") ->
                            Color(0xFFFF453A)
                        lower.contains("pause") || lower.contains("resume") || lower.contains("start") ->
                            accent
                        else -> Color(0xFF2C2C2E)
                    }
                    val fgColor = if (bgColor == accent) Color.Black else Color.White

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(30.dp)
                            .clip(RoundedCornerShape(15.dp))
                            .background(bgColor)
                            .clickable {
                                runCatching { action.intent.send() }
                                onActionTriggered()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = action.label,
                            color = fgColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

private fun formatTimerMs(timeMs: Long): String {
    val totalSeconds = (timeMs / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%02d:%02d".format(minutes, seconds)
    }
}
