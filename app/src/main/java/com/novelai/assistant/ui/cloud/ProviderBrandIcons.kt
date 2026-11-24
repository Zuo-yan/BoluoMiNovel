package com.novelai.assistant.ui.cloud

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/** 标准 Google 四色矢量图标 */
@Composable
internal fun GoogleBrandIcon(modifier: Modifier = Modifier.size(20.dp)) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeWidth = w * 0.20f
        val inset = strokeWidth / 2f + w * 0.04f
        val arcSize = Size(w - inset * 2f, h - inset * 2f)
        val arcTopLeft = Offset(inset, inset)
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Butt)

        // 红色（顶部）
        drawArc(
            color = Color(0xFFEA4335),
            startAngle = -145f,
            sweepAngle = 105f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = stroke
        )
        // 黄色（左下）
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 140f,
            sweepAngle = 78f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = stroke
        )
        // 绿色（底部）
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 42f,
            sweepAngle = 102f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = stroke
        )
        // 蓝色（右侧弧线 + 横杠）
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = -6f,
            sweepAngle = 52f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = stroke
        )
        val barTop = h * 0.50f - strokeWidth * 0.45f
        val barPath = Path().apply {
            moveTo(w * 0.50f, barTop)
            lineTo(w - inset + strokeWidth * 0.48f, barTop)
            lineTo(w - inset + strokeWidth * 0.48f, barTop + strokeWidth * 0.92f)
            lineTo(w * 0.50f, barTop + strokeWidth * 0.92f)
            close()
        }
        drawPath(barPath, color = Color(0xFF4285F4))
    }
}

/** 标准 Microsoft 四色方块矢量图标 */
@Composable
internal fun MicrosoftBrandIcon(modifier: Modifier = Modifier.size(20.dp)) {
    Canvas(modifier = modifier) {
        val gap = size.width * 0.08f
        val pad = size.width * 0.06f
        val cellW = (size.width - pad * 2f - gap) / 2f
        val cellH = (size.height - pad * 2f - gap) / 2f
        val cellSize = Size(cellW, cellH)
        val radius = CornerRadius(size.width * 0.04f, size.width * 0.04f)

        drawRoundRect(
            color = Color(0xFFF25022),
            topLeft = Offset(pad, pad),
            size = cellSize,
            cornerRadius = radius
        )
        drawRoundRect(
            color = Color(0xFF7FBA00),
            topLeft = Offset(pad + cellW + gap, pad),
            size = cellSize,
            cornerRadius = radius
        )
        drawRoundRect(
            color = Color(0xFF00A4EF),
            topLeft = Offset(pad, pad + cellH + gap),
            size = cellSize,
            cornerRadius = radius
        )
        drawRoundRect(
            color = Color(0xFFFFB900),
            topLeft = Offset(pad + cellW + gap, pad + cellH + gap),
            size = cellSize,
            cornerRadius = radius
        )
    }
}

@Composable
internal fun ProviderBrandIcon(
    provider: String,
    modifier: Modifier = Modifier.size(20.dp)
) {
    when (provider) {
        "google" -> GoogleBrandIcon(modifier)
        "microsoft" -> MicrosoftBrandIcon(modifier)
    }
}
