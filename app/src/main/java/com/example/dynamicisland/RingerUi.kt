package com.example.dynamicisland

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun CompactRingerContent(ringer: RingerInfo) {
    val (accent, label) = when (ringer.mode) {
        RingerModeType.SILENT -> Color(0xFFFF453A) to "Silent"
        RingerModeType.VIBRATE -> Color(0xFFFF9F0A) to "Vibrate"
        RingerModeType.RING -> Color(0xFF34C759) to "Ring"
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        BellGlyph(color = accent, mode = ringer.mode)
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
private fun BellGlyph(color: Color, mode: RingerModeType) {
    Canvas(modifier = Modifier.size(14.dp)) {
        val w = size.width
        val h = size.height
        val bell = Path().apply {
            moveTo(w * 0.50f, h * 0.10f)
            cubicTo(w * 0.28f, h * 0.12f, w * 0.20f, h * 0.34f, w * 0.18f, h * 0.66f)
            lineTo(w * 0.10f, h * 0.78f)
            lineTo(w * 0.90f, h * 0.78f)
            lineTo(w * 0.82f, h * 0.66f)
            cubicTo(w * 0.80f, h * 0.34f, w * 0.72f, h * 0.12f, w * 0.50f, h * 0.10f)
            close()
        }
        drawPath(bell, color)
        drawCircle(color = color, radius = w * 0.10f, center = Offset(w * 0.50f, h * 0.88f))

        when (mode) {
            RingerModeType.SILENT -> {
                drawLine(
                    color = Color.Black,
                    start = Offset(w * 0.14f, h * 0.14f),
                    end = Offset(w * 0.86f, h * 0.86f),
                    strokeWidth = w * 0.14f,
                    cap = StrokeCap.Round
                )
            }

            RingerModeType.VIBRATE -> {
                val stroke = Stroke(width = w * 0.10f, cap = StrokeCap.Round)
                drawLine(color, Offset(w * 0.04f, h * 0.30f), Offset(w * 0.04f, h * 0.62f), stroke.width, stroke.cap)
                drawLine(color, Offset(w * 0.96f, h * 0.30f), Offset(w * 0.96f, h * 0.62f), stroke.width, stroke.cap)
            }

            RingerModeType.RING -> Unit
        }
    }
}
