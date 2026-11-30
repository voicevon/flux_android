package com.aspflux.android.ui.calibration

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import com.aspflux.android.domain.calibration.CalibrationGuideGeometry
import com.aspflux.android.domain.model.CalibrationGuidePose
import com.aspflux.android.domain.model.ChessboardSpec
import com.aspflux.android.domain.model.NormPoint
import com.aspflux.android.domain.model.PoseAlignmentFeedback
import kotlin.math.abs

/**
 * Draws the 3D-projected target chessboard contour (position + perspective tilt angle),
 * depth-coded near/far edges, internal grid perspective cues, live detected chessboard
 * corners/outline, and auto-capture stability ring.
 */
@Composable
fun CalibrationGuideOverlay(
    pose: CalibrationGuidePose,
    spec: ChessboardSpec,
    feedback: PoseAlignmentFeedback,
    previewWidth: Int,
    previewHeight: Int,
    holdProgress: Float,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val imgW = if (previewWidth > 0) previewWidth.toFloat() else size.width
        val imgH = if (previewHeight > 0) previewHeight.toFloat() else size.height
        val scale = minOf(size.width / imgW, size.height / imgH)
        val drawW = imgW * scale
        val drawH = imgH * scale
        val offsetX = (size.width - drawW) * 0.5f
        val offsetY = (size.height - drawH) * 0.5f
        val viewportAspect = if (drawH > 1f) drawW / drawH else 0.75f

        fun toCanvas(pt: NormPoint): Offset = Offset(
            x = offsetX + pt.x * drawW,
            y = offsetY + pt.y * drawH
        )

        val mesh = CalibrationGuideGeometry.projectGuideMesh(
            pose = pose,
            spec = spec,
            viewportAspect = viewportAspect
        )

        val guideColor = when {
            feedback.aligned -> Color(0xFF22C55E)      // Bright green: aligned!
            feedback.detected -> Color(0xFFFACC15)     // Amber: detected, adjust pose
            else -> Color(0xFF38BDF8)                  // Cyan: searching
        }

        // 1. Subtle translucent fill inside target 3D quad
        val quadPts = mesh.outerQuad.map(::toCanvas)
        if (quadPts.size == 4) {
            val fillPath = Path().apply {
                moveTo(quadPts[0].x, quadPts[0].y)
                lineTo(quadPts[1].x, quadPts[1].y)
                lineTo(quadPts[2].x, quadPts[2].y)
                lineTo(quadPts[3].x, quadPts[3].y)
                close()
            }
            drawPath(
                path = fillPath,
                color = guideColor.copy(alpha = if (feedback.aligned) 0.22f else 0.12f)
            )
        }

        // 2. Internal perspective grid lines (conveys 3D tilt angle clearly)
        val gridColor = guideColor.copy(alpha = 0.38f)
        for ((a, b) in mesh.gridLines) {
            drawLine(
                color = gridColor,
                start = toCanvas(a),
                end = toCanvas(b),
                strokeWidth = 1.6f
            )
        }

        // 3. Depth-coded outer edges (closer edge = thicker solid, farther edge = thinner dashed)
        val isTilted = abs(pose.pitchDeg) > 4f || abs(pose.yawDeg) > 4f
        val minZ = mesh.cornerDepths.minOrNull() ?: 2.6f
        val maxZ = mesh.cornerDepths.maxOrNull() ?: 2.6f
        val zSpan = (maxZ - minZ).coerceAtLeast(1e-4f)
        val dashedEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 12f), 0f)

        var closestEdgeIdx = -1
        var closestEdgeZ = Float.MAX_VALUE
        var farthestEdgeIdx = -1
        var farthestEdgeZ = -Float.MAX_VALUE

        for (i in 0 until 4) {
            val next = (i + 1) % 4
            val avgZ = (mesh.cornerDepths[i] + mesh.cornerDepths[next]) * 0.5f
            if (avgZ < closestEdgeZ) {
                closestEdgeZ = avgZ
                closestEdgeIdx = i
            }
            if (avgZ > farthestEdgeZ) {
                farthestEdgeZ = avgZ
                farthestEdgeIdx = i
            }
        }

        for (i in 0 until 4) {
            val next = (i + 1) % 4
            val avgZ = (mesh.cornerDepths[i] + mesh.cornerDepths[next]) * 0.5f
            val depthNorm = if (isTilted) ((avgZ - minZ) / zSpan).coerceIn(0f, 1f) else 0.5f
            val strokeW = if (isTilted) (7.5f - depthNorm * 4.5f) else 5.5f
            val isFar = isTilted && depthNorm > 0.65f

            drawLine(
                color = guideColor.copy(alpha = if (isFar) 0.72f else 1.0f),
                start = quadPts[i],
                end = quadPts[next],
                strokeWidth = strokeW,
                cap = StrokeCap.Round,
                pathEffect = if (isFar) dashedEffect else null
            )
        }

        // 4. Corner anchor circles
        for (i in quadPts.indices) {
            val p = quadPts[i]
            drawCircle(color = Color.White, radius = 9f, center = p)
            drawCircle(color = guideColor, radius = 6f, center = p)
        }

        // 5. Near / Far edge labels when tilted so the user immediately knows tilt direction
        if (isTilted && closestEdgeIdx >= 0 && farthestEdgeIdx >= 0) {
            val edgeLabelPaint = android.graphics.Paint().apply {
                color = android.graphics.Color.WHITE
                textSize = 26f
                isAntiAlias = true
                isFakeBoldText = true
                textAlign = android.graphics.Paint.Align.CENTER
                setShadowLayer(4f, 1f, 1f, android.graphics.Color.BLACK)
            }
            val nearA = quadPts[closestEdgeIdx]
            val nearB = quadPts[(closestEdgeIdx + 1) % 4]
            val nearMid = Offset((nearA.x + nearB.x) * 0.5f, (nearA.y + nearB.y) * 0.5f)
            drawContext.canvas.nativeCanvas.drawText(
                "近边",
                nearMid.x,
                nearMid.y - 10f,
                edgeLabelPaint
            )

            val farA = quadPts[farthestEdgeIdx]
            val farB = quadPts[(farthestEdgeIdx + 1) % 4]
            val farMid = Offset((farA.x + farB.x) * 0.5f, (farA.y + farB.y) * 0.5f)
            drawContext.canvas.nativeCanvas.drawText(
                "远边",
                farMid.x,
                farMid.y - 10f,
                edgeLabelPaint
            )
        }

        // 6. Live detected chessboard overlay (outer quad + inner corners)
        if (feedback.detected && feedback.detectedQuadNorm.size == 4) {
            val detPts = feedback.detectedQuadNorm.map(::toCanvas)
            val detPath = Path().apply {
                moveTo(detPts[0].x, detPts[0].y)
                lineTo(detPts[1].x, detPts[1].y)
                lineTo(detPts[2].x, detPts[2].y)
                lineTo(detPts[3].x, detPts[3].y)
                close()
            }
            val detColor = if (feedback.aligned) Color(0xFF4ADE80) else Color(0xFFFDE047)
            drawPath(path = detPath, color = detColor, style = Stroke(width = 4f))

            for (pt in feedback.detectedCornersNorm) {
                drawCircle(
                    color = detColor,
                    radius = 4f,
                    center = toCanvas(pt)
                )
            }
        }

        // 7. Auto-capture hold stability ring at target center
        val centerCanvas = toCanvas(NormPoint(pose.centerXNorm, pose.centerYNorm))
        drawCircle(
            color = guideColor.copy(alpha = 0.6f),
            radius = 8f,
            center = centerCanvas,
            style = Stroke(width = 2.5f)
        )
        if (holdProgress > 0.01f) {
            val ringR = 34f
            drawArc(
                color = Color(0xFF22C55E),
                startAngle = -90f,
                sweepAngle = 360f * holdProgress.coerceIn(0f, 1f),
                useCenter = false,
                topLeft = Offset(centerCanvas.x - ringR, centerCanvas.y - ringR),
                size = Size(ringR * 2f, ringR * 2f),
                style = Stroke(width = 7f, cap = StrokeCap.Round)
            )
        }
    }
}
