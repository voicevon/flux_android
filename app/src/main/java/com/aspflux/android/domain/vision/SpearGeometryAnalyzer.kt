package com.aspflux.android.domain.vision

import com.aspflux.android.domain.model.AlgorithmConfig
import com.aspflux.android.domain.model.Point2D
import com.aspflux.android.domain.model.SpearMeasurement
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Separates multiple non-overlapping asparagus spears from the binary green mask,
 * extracts a smooth ordered centerline for each spear, distinguishes tip vs green-white
 * cut boundary, and computes exact metric effective length and configurable-position diameter.
 */
class SpearGeometryAnalyzer {

    fun analyzeSpears(
        greenMask: Mat,
        homography: Homography2D,
        config: AlgorithmConfig
    ): List<SpearMeasurement> {
        val labels = Mat()
        val stats = Mat()
        val centroids = Mat()
        val numLabels = Imgproc.connectedComponentsWithStats(greenMask, labels, stats, centroids)

        val maskWidth = greenMask.cols()
        val maskHeight = greenMask.rows()
        val labelData = IntArray(maskWidth * maskHeight)
        labels.get(0, 0, labelData)

        val results = mutableListOf<SpearMeasurement>()

        for (labelId in 1 until numLabels) {
            val left = stats.get(labelId, Imgproc.CC_STAT_LEFT)[0].toInt()
            val top = stats.get(labelId, Imgproc.CC_STAT_TOP)[0].toInt()
            val width = stats.get(labelId, Imgproc.CC_STAT_WIDTH)[0].toInt()
            val height = stats.get(labelId, Imgproc.CC_STAT_HEIGHT)[0].toInt()
            val pixelArea = stats.get(labelId, Imgproc.CC_STAT_AREA)[0]

            val cx = centroids.get(labelId, 0)[0]
            val cy = centroids.get(labelId, 1)[0]
            val localScale = homography.localMmPerPixel(Point2D(cx, cy))
            val areaMm2 = pixelArea * localScale * localScale

            if (areaMm2 < config.minSpearAreaMm2 || areaMm2 > config.maxSpearAreaMm2) {
                continue
            }

            // Collect blob pixels within bounding box
            val xs = ArrayList<Double>(pixelArea.toInt())
            val ys = ArrayList<Double>(pixelArea.toInt())
            for (y in top until (top + height)) {
                val rowOffset = y * maskWidth
                for (x in left until (left + width)) {
                    if (labelData[rowOffset + x] == labelId) {
                        xs.add(x.toDouble())
                        ys.add(y.toDouble())
                    }
                }
            }
            if (xs.size < 20) continue

            // Principal axis via 2D covariance
            var sxx = 0.0
            var syy = 0.0
            var sxy = 0.0
            for (i in xs.indices) {
                val dx = xs[i] - cx
                val dy = ys[i] - cy
                sxx += dx * dx
                syy += dy * dy
                sxy += dx * dy
            }
            val angle = 0.5 * kotlin.math.atan2(2.0 * sxy, sxx - syy)
            val ux = cos(angle)
            val uy = sin(angle)
            val vx = -uy
            val vy = ux

            // Project pixels onto principal axis (t) and perpendicular axis (s)
            var tMin = Double.POSITIVE_INFINITY
            var tMax = Double.NEGATIVE_INFINITY
            val tVals = DoubleArray(xs.size)
            val sVals = DoubleArray(xs.size)
            for (i in xs.indices) {
                val dx = xs[i] - cx
                val dy = ys[i] - cy
                val t = dx * ux + dy * uy
                val s = dx * vx + dy * vy
                tVals[i] = t
                sVals[i] = s
                if (t < tMin) tMin = t
                if (t > tMax) tMax = t
            }

            val spanPx = tMax - tMin
            if (spanPx < 12.0) continue

            // Slice along principal axis to build branch-free smooth centerline & width profile
            val numBins = (spanPx / 4.0).roundToInt().coerceIn(12, 120)
            val binStep = spanPx / numBins
            val binSMin = DoubleArray(numBins) { Double.POSITIVE_INFINITY }
            val binSMax = DoubleArray(numBins) { Double.NEGATIVE_INFINITY }
            val binSSum = DoubleArray(numBins)
            val binCount = IntArray(numBins)

            for (i in tVals.indices) {
                val b = ((tVals[i] - tMin) / binStep).toInt().coerceIn(0, numBins - 1)
                val s = sVals[i]
                if (s < binSMin[b]) binSMin[b] = s
                if (s > binSMax[b]) binSMax[b] = s
                binSSum[b] += s
                binCount[b]++
            }

            val rawCenterline = mutableListOf<Point2D>()
            val rawWidthsPx = mutableListOf<Double>()
            for (b in 0 until numBins) {
                if (binCount[b] == 0) continue
                val tCenter = tMin + (b + 0.5) * binStep
                val sMean = binSSum[b] / binCount[b]
                val px = cx + tCenter * ux + sMean * vx
                val py = cy + tCenter * uy + sMean * vy
                rawCenterline.add(Point2D(px, py))
                rawWidthsPx.add((binSMax[b] - binSMin[b]).coerceAtLeast(1.0))
            }
            if (rawCenterline.size < 4) continue

            // Orient centerline from TIP (narrower end) -> CUT BOUNDARY (wider end)
            val endWindow = (rawWidthsPx.size * 0.22).roundToInt().coerceAtLeast(2)
            val startAvgWidth = rawWidthsPx.take(endWindow).average()
            val endAvgWidth = rawWidthsPx.takeLast(endWindow).average()
            val orderedCenterlinePx = if (startAvgWidth <= endAvgWidth) {
                rawCenterline
            } else {
                rawCenterline.asReversed()
            }

            // Smooth centerline with simple 3-point moving average (keep endpoints anchored)
            val smoothCenterlinePx = smoothPolyline(orderedCenterlinePx)

            // Project centerline into metric mm space to compute exact curved effective arc length
            val centerlineMm = smoothCenterlinePx.map { homography.project(it) }
            val effectiveLengthMm = MetricGeometryMath.computePolylineArcLength(centerlineMm)
            if (effectiveLengthMm < config.minSpearLengthMm) continue

            // Locate diameter sampling point along metric centerline
            val targetArcMm = MetricGeometryMath.resolveDiameterTargetArcLengthMm(
                totalLengthMm = effectiveLengthMm,
                mode = config.diameterMode,
                offsetMm = config.diameterOffsetMm,
                ratio = config.diameterRatio
            )
            val sampledMm = MetricGeometryMath.samplePolylineAtArcLength(centerlineMm, targetArcMm)

            // Map sampling point & local pixel tangent to ray-cast perpendicular to centerline
            val invH = homography.inverse()
            val samplePx = invH?.project(sampledMm.point)
                ?: smoothCenterlinePx[sampledMm.index.coerceIn(smoothCenterlinePx.indices)]

            val idx = sampledMm.index.coerceIn(0, smoothCenterlinePx.size - 2)
            val pPrev = smoothCenterlinePx[(idx - 1).coerceAtLeast(0)]
            val pNext = smoothCenterlinePx[(idx + 2).coerceAtMost(smoothCenterlinePx.lastIndex)]
            val tx = pNext.x - pPrev.x
            val ty = pNext.y - pPrev.y
            val tNorm = hypot(tx, ty).coerceAtLeast(1e-6)
            // Unit normal in pixel space
            val nx = -ty / tNorm
            val ny = tx / tNorm

            // Ray-cast along +normal and -normal inside this label's mask to find exact boundary
            val pPos = rayCastMaskBoundary(samplePx, nx, ny, labelData, maskWidth, maskHeight, labelId)
            val pNeg = rayCastMaskBoundary(samplePx, -nx, -ny, labelData, maskWidth, maskHeight, labelId)

            val diameterMm = homography.project(pPos).distanceTo(homography.project(pNeg))

            results.add(
                SpearMeasurement(
                    id = 0, // assigned after left-to-right sorting
                    effectiveLengthMm = effectiveLengthMm,
                    diameterMm = diameterMm,
                    tipPointMm = centerlineMm.first(),
                    cutBoundaryPointMm = centerlineMm.last(),
                    diameterSamplePointMm = sampledMm.point,
                    tipPointPx = smoothCenterlinePx.first(),
                    cutBoundaryPointPx = smoothCenterlinePx.last(),
                    diameterLineStartPx = pNeg,
                    diameterLineEndPx = pPos,
                    centerlinePx = smoothCenterlinePx,
                    areaMm2 = areaMm2
                )
            )
        }

        labels.release()
        stats.release()
        centroids.release()

        // Sort spears left-to-right in metric X (then Y) for deterministic IDs
        return results
            .sortedWith(compareBy<SpearMeasurement> { it.tipPointMm.x }.thenBy { it.tipPointMm.y })
            .mapIndexed { idx, spear -> spear.copy(id = idx + 1) }
    }

    private fun smoothPolyline(pts: List<Point2D>): List<Point2D> {
        if (pts.size <= 2) return pts
        val out = ArrayList<Point2D>(pts.size)
        out.add(pts.first())
        for (i in 1 until pts.size - 1) {
            out.add(
                Point2D(
                    x = (pts[i - 1].x + 2.0 * pts[i].x + pts[i + 1].x) * 0.25,
                    y = (pts[i - 1].y + 2.0 * pts[i].y + pts[i + 1].y) * 0.25
                )
            )
        }
        out.add(pts.last())
        return out
    }

    private fun rayCastMaskBoundary(
        origin: Point2D,
        dx: Double,
        dy: Double,
        labelData: IntArray,
        width: Int,
        height: Int,
        targetLabel: Int
    ): Point2D {
        var lastInside = origin
        val maxSteps = 300
        for (step in 1..maxSteps) {
            val dist = step * 0.5
            val px = origin.x + dx * dist
            val py = origin.y + dy * dist
            val ix = px.roundToInt()
            val iy = py.roundToInt()
            if (ix < 0 || ix >= width || iy < 0 || iy >= height) break
            if (labelData[iy * width + ix] == targetLabel) {
                lastInside = Point2D(px, py)
            } else {
                // Allow 1-step tolerance if origin started slightly off-mask
                if (step > 2) break
            }
        }
        return lastInside
    }
}
