package com.example.dynamicisland

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun CompactChargingContent(
    charging: ChargingInfo,
    isScreenOn: Boolean,
) {
    val accent = Color(0xFF34C759)
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChargingBolt(color = accent, sizeDp = 12)
            Spacer(modifier = Modifier.width(5.dp))
            BatteryFillGlyph(
                percent = charging.batteryPercent,
                color = accent,
                animate = isScreenOn,
                width = 24.dp,
                height = 12.dp,
            )
        }
        Text(
            text = "${charging.batteryPercent}%",
            color = accent,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
fun ExpandedChargingContent(
    charging: ChargingInfo,
    isScreenOn: Boolean,
) {
    val accent = Color(0xFF34C759)
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        BatteryFillGlyph(
            percent = charging.batteryPercent,
            color = accent,
            animate = isScreenOn,
            width = 38.dp,
            height = 18.dp,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(
                text = if (charging.isFastCharging) "Charging" else "Power connected",
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "${charging.batteryPercent}% battery",
                color = accent,
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun BatteryFillGlyph(
    percent: Int,
    color: Color,
    animate: Boolean,
    width: Dp,
    height: Dp,
) {
    var targetFill by remember(percent) { mutableFloatStateOf(if (animate) 0f else percent / 100f) }
    LaunchedEffect(percent, animate) {
        targetFill = (percent / 100f).coerceIn(0f, 1f)
    }

    val animatedFill by animateFloatAsState(
        targetValue = targetFill,
        animationSpec = spring(
            dampingRatio = 0.8f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "batteryFill"
    )

    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .width(width)
                .height(height)
                .clip(RoundedCornerShape(4.dp))
                .border(1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(4.dp))
                .padding(2.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedFill.coerceAtLeast(0.08f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(color)
            )
        }
        Spacer(modifier = Modifier.width(1.5.dp))
        Box(
            modifier = Modifier
                .width(2.dp)
                .height(height * 0.42f)
                .clip(RoundedCornerShape(topEnd = 1.dp, bottomEnd = 1.dp))
                .background(color.copy(alpha = 0.55f))
        )
    }
}

@Composable
private fun ChargingBolt(
    color: Color,
    sizeDp: Int,
) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.58f, 0f)
            lineTo(w * 0.14f, h * 0.55f)
            lineTo(w * 0.48f, h * 0.55f)
            lineTo(w * 0.40f, h)
            lineTo(w * 0.86f, h * 0.43f)
            lineTo(w * 0.52f, h * 0.43f)
            close()
        }
        drawPath(path, color)
    }
}
