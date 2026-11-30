package com.aspflux.android.domain.calibration

import com.aspflux.android.domain.model.CalibrationGuidePose
import com.aspflux.android.domain.model.ChessboardSpec
import com.aspflux.android.domain.model.NormPoint
import com.aspflux.android.domain.model.PoseAlignmentFeedback
import com.aspflux.android.domain.model.ProjectedGuideMesh
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin 3D perspective projection and alignment evaluation for the guided
 * camera intrinsics calibration wizard.
 */
object CalibrationGuideGeometry {

    private const val VIRTUAL_FOCAL = 1.9f
    private const val VIRTUAL_Z0 = 2.6f

    /**
     * 24-pose guided calibration plan covering full image plane (center, 4 corners, 4 edges),
     * multiple scales (near/mid/far), and rich 3D orientations (pitch, yaw, roll, diagonal tilts).
     */
    fun defaultGuidePoses(): List<CalibrationGuidePose> = listOf(
        // --- Phase 1: Flat / Fronto-parallel coverage (5 poses) ---
        CalibrationGuidePose(0, "中央正面（中距）", "将标定板水平正对画面中央", "平正无倾角", 0.50f, 0.50f, 0.52f, 0f, 0f, 0f),
        CalibrationGuidePose(1, "左上角正面", "将标定板移至画面左上区域", "平正无倾角", 0.32f, 0.30f, 0.42f, 0f, 0f, 0f),
        CalibrationGuidePose(2, "右上角正面", "将标定板移至画面右上区域", "平正无倾角", 0.68f, 0.30f, 0.42f, 0f, 0f, 0f),
        CalibrationGuidePose(3, "右下角正面", "将标定板移至画面右下区域", "平正无倾角", 0.68f, 0.70f, 0.42f, 0f, 0f, 0f),
        CalibrationGuidePose(4, "左下角正面", "将标定板移至画面左下区域", "平正无倾角", 0.32f, 0.70f, 0.42f, 0f, 0f, 0f),

        // --- Phase 2: Scale & Edge coverage (4 poses) ---
        CalibrationGuidePose(5, "中央近景（放大）", "靠近标定板使其占满中央大部分区域", "平正近距", 0.50f, 0.50f, 0.70f, 0f, 0f, 0f),
        CalibrationGuidePose(6, "中央远景（缩小）", "拉远距离使标定板位于中央偏小范围", "平正远距", 0.50f, 0.50f, 0.34f, 0f, 0f, 0f),
        CalibrationGuidePose(7, "顶部中央", "将标定板移至画面上方中央", "轻微前倾 12°", 0.50f, 0.25f, 0.46f, 12f, 0f, 0f),
        CalibrationGuidePose(8, "底部中央", "将标定板移至画面下方中央", "轻微后仰 12°", 0.50f, 0.75f, 0.46f, -12f, 0f, 0f),

        // --- Phase 3: Pure Pitch & Yaw tilts (6 poses) ---
        CalibrationGuidePose(9, "顶部远离（前倾）", "标定板顶部向远离相机方向倾斜", "俯仰前倾 +28°", 0.50f, 0.48f, 0.54f, 28f, 0f, 0f),
        CalibrationGuidePose(10, "底部远离（后仰）", "标定板底部向远离相机方向倾斜", "俯仰后仰 -28°", 0.50f, 0.52f, 0.54f, -28f, 0f, 0f),
        CalibrationGuidePose(11, "右侧远离（右偏）", "标定板右侧向远离相机方向转动", "水平右偏 +30°", 0.50f, 0.50f, 0.54f, 0f, 30f, 0f),
        CalibrationGuidePose(12, "左侧远离（左偏）", "标定板左侧向远离相机方向转动", "水平左偏 -30°", 0.50f, 0.50f, 0.54f, 0f, -30f, 0f),
        CalibrationGuidePose(13, "左侧边缘 + 右偏", "移至画面左侧并让右侧远离相机", "偏航 +24°", 0.30f, 0.50f, 0.46f, 0f, 24f, 0f),
        CalibrationGuidePose(14, "右侧边缘 + 左偏", "移至画面右侧并让左侧远离相机", "偏航 -24°", 0.70f, 0.50f, 0.46f, 0f, -24f, 0f),

        // --- Phase 4: Corner + Combined 3D Tilts (6 poses) ---
        CalibrationGuidePose(15, "左上角 + 复合倾角", "移至左上角，顶部和右侧略微远离", "前倾 +20° / 右偏 +20°", 0.33f, 0.32f, 0.44f, 20f, 20f, -8f),
        CalibrationGuidePose(16, "右上角 + 复合倾角", "移至右上角，顶部和左侧略微远离", "前倾 +20° / 左偏 -20°", 0.67f, 0.32f, 0.44f, 20f, -20f, 8f),
        CalibrationGuidePose(17, "右下角 + 复合倾角", "移至右下角，底部和左侧略微远离", "后仰 -20° / 左偏 -20°", 0.67f, 0.68f, 0.44f, -20f, -20f, -8f),
        CalibrationGuidePose(18, "左下角 + 复合倾角", "移至左下角，底部和右侧略微远离", "后仰 -20° / 右偏 +20°", 0.33f, 0.68f, 0.44f, -20f, 20f, 8f),
        CalibrationGuidePose(19, "顺时针滚转 + 前倾", "顺时针旋转约 20° 同时顶部远离", "滚转 +20° / 前倾 +22°", 0.50f, 0.50f, 0.50f, 22f, 0f, 20f),
        CalibrationGuidePose(20, "逆时针滚转 + 后仰", "逆时针旋转约 20° 同时底部远离", "滚转 -20° / 后仰 -22°", 0.50f, 0.50f, 0.50f, -22f, 0f, -20f),

        // --- Phase 5: Steep Perspective & Edge Stress (3 poses) ---
        CalibrationGuidePose(21, "顶部 + 右偏大倾角", "移至上方并明显向右偏转", "前倾 +18° / 右偏 +28°", 0.48f, 0.28f, 0.46f, 18f, 28f, 0f),
        CalibrationGuidePose(22, "底部 + 左偏大倾角", "移至下方并明显向左偏转", "后仰 -18° / 左偏 -28°", 0.52f, 0.72f, 0.46f, -18f, -28f, 0f),
        CalibrationGuidePose(23, "中央大角度对角倾斜", "在中央摆出明显的对角透视倾角", "前倾 +26° / 左偏 -26°", 0.50f, 0.50f, 0.56f, 26f, -26f, 12f)
    )

    /**
     * Projects the 3D target chessboard (outer contour + internal grid) into normalized [0, 1]
     * viewport coordinates so the user can pre-visualize both position and 3D tilt angle.
     *
     * @param viewportAspect width / height of the preview viewport (e.g. 0.75f for 3:4 portrait)
     */
    fun projectGuideMesh(
        pose: CalibrationGuidePose,
        spec: ChessboardSpec,
        viewportAspect: Float
    ): ProjectedGuideMesh {
        val safeAspect = viewportAspect.coerceIn(0.3f, 3.0f)
        val boardAspect = spec.boardAspectRatio

        // Base 3D half-width and half-height (scaled so flat projection width ~ pose.scale)
        val flatScaleFactor = VIRTUAL_Z0 / VIRTUAL_FOCAL
        val halfW = (pose.scale * 0.5f) * flatScaleFactor
        val halfH = halfW / boardAspect

        val rx = (pose.pitchDeg * PI / 180.0).toFloat()
        val ry = (pose.yawDeg * PI / 180.0).toFloat()
        val rz = (pose.rollDeg * PI / 180.0).toFloat()

        val cx = cos(rx); val sx = sin(rx)
        val cy = cos(ry); val sy = sin(ry)
        val cz = cos(rz); val sz = sin(rz)

        fun projectLocal(lx: Float, ly: Float): Pair<NormPoint, Float> {
            // 1. Pitch around X: positive pitch tilts top (ly < 0) away (+z)
            val y1 = ly * cx
            val z1 = -ly * sx
            val x1 = lx

            // 2. Yaw around Y: positive yaw tilts right (lx > 0) away (+z)
            val x2 = x1 * cy + z1 * sy
            val y2 = y1
            val z2 = x1 * sy + z1 * cy

            // 3. Roll around Z: clockwise in screen coords (x right, y down)
            val x3 = x2 * cz - y2 * sz
            val y3 = x2 * sz + y2 * cz
            val z3 = z2 + VIRTUAL_Z0

            val px = VIRTUAL_FOCAL * (x3 / z3)
            val py = VIRTUAL_FOCAL * (y3 / z3)

            // Convert from isotropic x-width units to normalized viewport (x in [0,1], y in [0,1])
            val nx = pose.centerXNorm + px
            val ny = pose.centerYNorm + py * safeAspect
            return NormPoint(nx, ny) to z3
        }

        // Outer corners: TL, TR, BR, BL
        val cornerLocals = listOf(
            -halfW to -halfH,
            halfW to -halfH,
            halfW to halfH,
            -halfW to halfH
        )
        val projectedCorners = cornerLocals.map { (lx, ly) -> projectLocal(lx, ly) }
        val outerQuad = projectedCorners.map { it.first }
        val depths = projectedCorners.map { it.second }

        // Internal grid lines (every 2 squares for clean, uncluttered 3D perspective cues)
        val gridLines = mutableListOf<Pair<NormPoint, NormPoint>>()
        val cols = spec.squaresX
        val rows = spec.squaresY
        for (c in 1 until cols) {
            val t = c.toFloat() / cols.toFloat()
            val lx = -halfW + 2f * halfW * t
            gridLines.add(projectLocal(lx, -halfH).first to projectLocal(lx, halfH).first)
        }
        for (r in 1 until rows) {
            val t = r.toFloat() / rows.toFloat()
            val ly = -halfH + 2f * halfH * t
            gridLines.add(projectLocal(-halfW, ly).first to projectLocal(halfW, ly).first)
        }

        return ProjectedGuideMesh(
            outerQuad = outerQuad,
            cornerDepths = depths,
            gridLines = gridLines
        )
    }

    /** Maximum normalized corner RMS movement between consecutive preview frames to count as stationary (0.3% of viewport). */
    const val STEADY_MOTION_THRESHOLD_NORM = 0.003f

    /**
     * Evaluates how well a detected chessboard quad matches the target guide quad,
     * and checks whether the board is physically stationary relative to [previousQuadNorm].
     * Invariant to 180-degree corner order reversal and cyclic corner shifts.
     */
    fun evaluateAlignment(
        detectedQuadNorm: List<NormPoint>,
        targetQuadNorm: List<NormPoint>,
        detectedCornersNorm: List<NormPoint> = emptyList(),
        previousQuadNorm: List<NormPoint> = emptyList()
    ): PoseAlignmentFeedback {
        if (detectedQuadNorm.size != 4 || targetQuadNorm.size != 4) {
            return PoseAlignmentFeedback(
                detected = false,
                aligned = false,
                steady = false,
                motionNorm = 1f,
                matchScore = 0f,
                guidanceText = "请将棋盘格完整置于画面内"
            )
        }

        val detCenter = centroid(detectedQuadNorm)
        val tgtCenter = centroid(targetQuadNorm)
        val dx = tgtCenter.x - detCenter.x
        val dy = tgtCenter.y - detCenter.y
        val centerDist = hypot(dx, dy)

        val detArea = quadArea(detectedQuadNorm).coerceAtLeast(1e-6f)
        val tgtArea = quadArea(targetQuadNorm).coerceAtLeast(1e-6f)
        val scaleRatio = sqrt(detArea / tgtArea)

        val minCornerRms = minMatchedCornerRms(detectedQuadNorm, targetQuadNorm)

        // Frame-to-frame corner motion (invariant to corner order flips)
        val motionNorm = if (previousQuadNorm.size == 4) {
            minMatchedCornerRms(detectedQuadNorm, previousQuadNorm)
        } else {
            1f
        }
        val steady = motionNorm < STEADY_MOTION_THRESHOLD_NORM

        // Score in [0, 1]: 1.0 is exact match
        val score = (1f - (minCornerRms / 0.18f)).coerceIn(0f, 1f)

        val aligned = centerDist < 0.085f &&
            scaleRatio in 0.72f..1.35f &&
            minCornerRms < 0.095f

        val guidance = when {
            aligned && steady -> "已对准且静止，即将自动拍摄..."
            aligned && !steady -> "已对准，请保持绝对静止..."
            centerDist >= 0.085f -> {
                if (abs(dx) >= abs(dy)) {
                    if (dx > 0f) "请将标定板向右移动" else "请将标定板向左移动"
                } else {
                    if (dy > 0f) "请将标定板向下移动" else "请将标定板向上移动"
                }
            }
            scaleRatio < 0.72f -> "标定板偏小，请靠近一些"
            scaleRatio > 1.35f -> "标定板偏大，请远离一些"
            else -> "位置接近，请微调倾角以贴合透视轮廓"
        }

        return PoseAlignmentFeedback(
            detected = true,
            aligned = aligned,
            steady = steady,
            motionNorm = motionNorm,
            matchScore = score,
            guidanceText = guidance,
            detectedQuadNorm = detectedQuadNorm,
            detectedCornersNorm = detectedCornersNorm
        )
    }

    /**
     * Computes the minimum RMS corner distance across all 4 cyclic rotations and both winding
     * directions of `detected` against `target`.
     */
    fun minMatchedCornerRms(detected: List<NormPoint>, target: List<NormPoint>): Float {
        var best = Float.MAX_VALUE
        val candidates = listOf(detected, detected.reversed())
        for (cand in candidates) {
            for (shift in 0 until 4) {
                var sumSq = 0f
                for (i in 0 until 4) {
                    val a = cand[(i + shift) % 4]
                    val b = target[i]
                    val ex = a.x - b.x
                    val ey = a.y - b.y
                    sumSq += ex * ex + ey * ey
                }
                val rms = sqrt(sumSq / 4f)
                best = min(best, rms)
            }
        }
        return best
    }

    fun centroid(pts: List<NormPoint>): NormPoint {
        val sx = pts.sumOf { it.x.toDouble() }.toFloat()
        val sy = pts.sumOf { it.y.toDouble() }.toFloat()
        return NormPoint(sx / pts.size, sy / pts.size)
    }

    fun quadArea(pts: List<NormPoint>): Float {
        var area = 0f
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            area += a.x * b.y - b.x * a.y
        }
        return abs(area) * 0.5f
    }

    /**
     * Automatically selects the worst calibration samples for targeted retake.
     * Includes all samples with reprojection error >= [errorThresholdPx], clamped to [[minCount], [maxCount]]
     * (and never exceeding total sample count), ranked by descending reprojection error.
     */
    fun selectWorstSampleIndicesForRetake(
        perSampleErrorsPx: List<Double>,
        errorThresholdPx: Double = 1.0,
        minCount: Int = 3,
        maxCount: Int = 6
    ): List<Int> {
        if (perSampleErrorsPx.isEmpty()) return emptyList()
        val ranked = perSampleErrorsPx.withIndex().sortedByDescending { it.value }
        val overThresholdCount = ranked.count { it.value >= errorThresholdPx }
        val targetCount = overThresholdCount
            .coerceIn(minCount, maxCount)
            .coerceAtMost(perSampleErrorsPx.size)
        return ranked.take(targetCount).map { it.index }
    }
}
