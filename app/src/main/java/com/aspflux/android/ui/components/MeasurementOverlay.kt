package com.aspflux.android.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import com.aspflux.android.domain.model.PipelineResult
import com.aspflux.android.domain.model.Point2D

/**
 * Renders detected AprilTags, asparagus effective green centerlines, tip/cut markers,
 * diameter measurement segments, and crisp metric labels aligned with the underlying image.
 */
@Composable
fun MeasurementOverlay(
    result: PipelineResult?,
    modifier: Modifier = Modifier,
    fitCenter: Boolean = true
) {
    Canvas(modifier = modifier) {
        if (result == null || result.imageWidth <= 0 || result.imageHeight <= 0) return@Canvas

        val imgW = result.imageWidth.toFloat()
        val imgH = result.imageHeight.toFloat()
        val scale = if (fitCenter) {
            minOf(size.width / imgW, size.height / imgH)
        } else {
            maxOf(size.width / imgW, size.height / imgH)
        }
        val offsetX = (size.width - imgW * scale) * 0.5f
        val offsetY = (size.height - imgH * scale) * 0.5f

        fun mapPt(pt: Point2D): Offset = Offset(
            x = offsetX + pt.x.toFloat() * scale,
            y = offsetY + pt.y.toFloat() * scale
        )

        val matchedIds = result.calibration.matchedTagIds.toSet()

        // 1. AprilTags
        for (tag in result.detectedTags) {
            val tagColor = if (tag.tagId in matchedIds) Color(0xFF4ADE80) else Color(0xFFFB923C)
            if (tag.cornersPx.size == 4) {
                val path = Path().apply {
                    val p0 = mapPt(tag.cornersPx[0])
                    moveTo(p0.x, p0.y)
                    for (i in 1 until 4) {
                        val p = mapPt(tag.cornersPx[i])
                        lineTo(p.x, p.y)
                    }
                    close()
                }
                drawPath(path, color = tagColor, style = Stroke(width = 3.5f))
            }
        }

        val textPaint = android.graphics.Paint().apply {
            color = android.graphics.Color.WHITE
            textSize = 32f
            isAntiAlias = true
            isFakeBoldText = true
            setShadowLayer(4f, 1f, 1f, android.graphics.Color.BLACK)
        }

        // 2. Asparagus Spears
        for (spear in result.spears) {
            if (spear.centerlinePx.size >= 2) {
                val path = Path().apply {
                    val start = mapPt(spear.centerlinePx.first())
                    moveTo(start.x, start.y)
                    for (i in 1 until spear.centerlinePx.size) {
                        val p = mapPt(spear.centerlinePx[i])
                        lineTo(p.x, p.y)
                    }
                }
                drawPath(path, color = Color(0xFF22C55E), style = Stroke(width = 5f))
            }

            // Tip (Yellow) & Cut Boundary (Red)
            val tipOffset = mapPt(spear.tipPointPx)
            val cutOffset = mapPt(spear.cutBoundaryPointPx)
            drawCircle(color = Color(0xFFFACC15), radius = 8f, center = tipOffset)
            drawCircle(color = Color(0xFFEF4444), radius = 8f, center = cutOffset)

            // Diameter segment (Magenta)
            drawLine(
                color = Color(0xFFE879F9),
                start = mapPt(spear.diameterLineStartPx),
                end = mapPt(spear.diameterLineEndPx),
                strokeWidth = 6f
            )

            // Metric label near tip
            val label = "#${spear.id} L:${"%.1f".format(spear.effectiveLengthMm)} D:${"%.1f".format(spear.diameterMm)}"
            drawContext.canvas.nativeCanvas.drawText(
                label,
                tipOffset.x + 12f,
                (tipOffset.y - 10f).coerceAtLeast(36f),
                textPaint
            )
        }
    }
}
