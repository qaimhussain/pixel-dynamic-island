package com.example.dynamicisland

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
fun CompactFlashlightContent(flashlight: FlashlightInfo) {
    val accent = if (flashlight.isOn) Color(0xFFFFD60A) else Color(0xFF8E8E93)
    val label = if (flashlight.isOn) "On" else "Off"

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        FlashlightGlyph(color = accent, isOn = flashlight.isOn)
        Text(
            text = label,
            color = accent,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
fun ExpandedFlashlightContent(
    flashlight: FlashlightInfo,
    onInteraction: () -> Unit,
) {
    val accent = Color(0xFFFFD60A)
    val showSlider = flashlight.maxStrengthLevel > 1

    if (!showSlider) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FlashlightGlyph(
                    color = if (flashlight.isOn) accent else Color(0xFF8E8E93),
                    isOn = flashlight.isOn,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Flashlight",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (flashlight.isOn) accent else Color(0xFF2C2C2E))
                    .clickable {
                        onInteraction()
                        flashlight.onToggle()
                    }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (flashlight.isOn) "On" else "Off",
                    color = if (flashlight.isOn) Color.Black else Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        return
    }

    val displayedLevel = if (flashlight.isOn) flashlight.strengthLevel else 0
    val pct = ((displayedLevel.toFloat() / flashlight.maxStrengthLevel) * 100f).roundToInt()

    // iPhone-style vertical torch card growing downward from the camera pill.
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = if (flashlight.isOn) "$pct%" else "Off",
            color = if (flashlight.isOn) accent else Color(0xFF8E8E93),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )

        VerticalTorchSlider(
            level = displayedLevel,
            maxLevel = flashlight.maxStrengthLevel,
            accent = accent,
            isOn = flashlight.isOn,
            onLevelSelected = { nextLevel ->
                onInteraction()
                if (nextLevel <= 0) {
                    flashlight.onTurnOff()
                } else {
                    flashlight.onSetStrength(nextLevel)
                }
            }
        )

        Text(
            text = "Slide down to turn off",
            color = Color(0xFF7A7A80),
            fontSize = 10.sp,
        )
    }
}

@Composable
private fun VerticalTorchSlider(
    level: Int,
    maxLevel: Int,
    accent: Color,
    isOn: Boolean,
    onLevelSelected: (Int) -> Unit,
) {
    val view = LocalView.current
    var trackHeightPx by remember { mutableIntStateOf(1) }
    var lastEmittedLevel by remember { mutableIntStateOf(level) }
    var isDragging by remember { mutableStateOf(false) }

    val targetFraction = (level.toFloat() / maxLevel.coerceAtLeast(1)).coerceIn(0f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
        label = "torchVerticalFill"
    )
    val displayFraction = if (isDragging) targetFraction else animatedFraction

    fun handleY(y: Float) {
        // Fill bottom (0) to top (maxLevel).
        val ratioFromBottom = (1f - (y / trackHeightPx.coerceAtLeast(1))).coerceIn(0f, 1f)
        val mapped = (ratioFromBottom * maxLevel).roundToInt().coerceIn(0, maxLevel)
        if (mapped != lastEmittedLevel) {
            lastEmittedLevel = mapped
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onLevelSelected(mapped)
        }
    }

    Box(
        modifier = Modifier
            .width(72.dp)
            .height(152.dp)
            .clip(RoundedCornerShape(32.dp))
            .background(Color(0xFF242426))
            .onSizeChanged { trackHeightPx = it.height }
            .pointerInput(maxLevel) {
                detectTapGestures { offset ->
                    lastEmittedLevel = -1
                    handleY(offset.y)
                }
            }
            .pointerInput(maxLevel) {
                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        lastEmittedLevel = level
                        handleY(offset.y)
                    },
                    onDragEnd = { isDragging = false },
                    onDragCancel = { isDragging = false },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        handleY(change.position.y)
                    }
                )
            },
        contentAlignment = Alignment.BottomCenter
    ) {
        // Vertical fill growing strictly from bottom to top.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(displayFraction)
                .background(accent)
        )

        // Centered flashlight glyph shifting contrast cleanly over filled/unfilled regions.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = 18.dp),
            contentAlignment = Alignment.BottomCenter
        ) {
            FlashlightGlyph(
                color = if (displayFraction > 0.28f && isOn) Color.Black else Color.White,
                isOn = isOn,
                sizeDp = 24,
            )
        }
    }
}

@Composable
internal fun FlashlightGlyph(color: Color, isOn: Boolean, sizeDp: Int = 14) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val w = size.width
        val h = size.height
        val head = Path().apply {
            moveTo(w * 0.22f, h * 0.14f)
            lineTo(w * 0.78f, h * 0.14f)
            lineTo(w * 0.64f, h * 0.44f)
            lineTo(w * 0.36f, h * 0.44f)
            close()
        }
        drawPath(head, color)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.38f, h * 0.46f),
            size = Size(w * 0.24f, h * 0.46f),
            cornerRadius = CornerRadius(w * 0.08f, w * 0.08f)
        )
    }
}
