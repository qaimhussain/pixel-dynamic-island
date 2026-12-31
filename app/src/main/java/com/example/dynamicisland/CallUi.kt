package com.example.dynamicisland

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
import androidx.compose.foundation.layout.width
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

@Composable
fun CompactCallContent(
    call: CallInfo,
    isScreenOn: Boolean,
) {
    val accent = if (call.isIncoming) Color(0xFF34C759) else Color(0xFF30D158)
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(call.startedAtWallMs, isScreenOn) {
        if (!isScreenOn || call.startedAtWallMs == null) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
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
                .size(10.dp)
                .clip(CircleShape)
                .background(accent)
        )
        Text(
            text = if (call.startedAtWallMs != null) {
                formatDurationMs((nowMs - call.startedAtWallMs).coerceAtLeast(0L))
            } else if (call.isIncoming) {
                "Call"
            } else {
                "Live"
            },
            color = accent,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
fun ExpandedCallContent(
    call: CallInfo,
    onActionTriggered: () -> Unit,
) {
    val accent = Color(0xFF34C759)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(accent)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = call.callerName,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = call.statusText,
                    color = Color(0xFFA8A8A8),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (call.primaryActionIntent != null || call.secondaryActionIntent != null) {
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                call.primaryActionIntent?.let { intent ->
                    val label = call.primaryActionLabel ?: "Action"
                    CallActionPill(
                        label = label,
                        background = if (label.contains("answer", ignoreCase = true) ||
                            label.contains("accept", ignoreCase = true)
                        ) {
                            Color(0xFF34C759)
                        } else {
                            Color(0xFFFF453A)
                        },
                        modifier = Modifier.weight(1f),
                        onClick = {
                            runCatching { intent.send() }
                            onActionTriggered()
                        }
                    )
                }
                call.secondaryActionIntent?.let { intent ->
                    val label = call.secondaryActionLabel ?: "Action"
                    CallActionPill(
                        label = label,
                        background = if (label.contains("answer", ignoreCase = true) ||
                            label.contains("accept", ignoreCase = true)
                        ) {
                            Color(0xFF34C759)
                        } else {
                            Color(0xFFFF453A)
                        },
                        modifier = Modifier.weight(1f),
                        onClick = {
                            runCatching { intent.send() }
                            onActionTriggered()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun CallActionPill(
    label: String,
    background: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .height(30.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(background)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun formatDurationMs(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%d:%02d".format(minutes, seconds)
}
