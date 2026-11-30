package com.aspflux.android.domain.vision

import com.aspflux.android.domain.model.DetectedTag
import com.aspflux.android.domain.model.DiameterMeasureMode
import com.aspflux.android.domain.model.LockedExtrinsics
import com.aspflux.android.domain.model.Point2D
import com.aspflux.android.domain.model.Point3D
import com.aspflux.android.domain.model.QuadDistanceCheckItem
import com.aspflux.android.domain.model.QuadDistanceConfig
import com.aspflux.android.domain.model.QuadDistanceValidationResult
import com.aspflux.android.domain.model.TagWorldConfig
import com.aspflux.android.domain.model.VisualQuadDistanceEstimate
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * 3x3 planar homography mapping pixel coordinates <-> metric (mm) coordinates.
 * Kept pure-Kotlin so projection math and out-of-quad accuracy can be verified
 * directly in JVM unit tests.
 */
class Homography2D(val m: DoubleArray) {
    init {
        require(m.size == 9) { "Homography matrix must have 9 elements" }
    }

    fun project(pt: Point2D): Point2D {
        val w = m[6] * pt.x + m[7] * pt.y + m[8]
        if (abs(w) < 1e-12) return Point2D(0.0, 0.0)
        val x = (m[0] * pt.x + m[1] * pt.y + m[2]) / w
        val y = (m[3] * pt.x + m[4] * pt.y + m[5]) / w
        return Point2D(x, y)
    }

    fun inverse(): Homography2D? {
        val a = m[0]; val b = m[1]; val c = m[2]
        val d = m[3]; val e = m[4]; val f = m[5]
        val g = m[6]; val h = m[7]; val i = m[8]

        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        if (abs(det) < 1e-12) return null
        val invDet = 1.0 / det
        return Homography2D(
            doubleArrayOf(
                (e * i - f * h) * invDet,
                (c * h - b * i) * invDet,
                (b * f - c * e) * invDet,
                (f * g - d * i) * invDet,
                (a * i - c * g) * invDet,
                (c * d - a * f) * invDet,
                (d * h - e * g) * invDet,
                (b * g - a * h) * invDet,
                (a * e - b * d) * invDet
            )
        )
    }

    /**
     * Approximate local metric scale (mm per pixel) around [pixelPt] using finite differences.
     */
    fun localMmPerPixel(pixelPt: Point2D): Double {
        val p0 = project(pixelPt)
        val px = project(Point2D(pixelPt.x + 1.0, pixelPt.y))
        val py = project(Point2D(pixelPt.x, pixelPt.y + 1.0))
        return 0.5 * (p0.distanceTo(px) + p0.distanceTo(py))
    }

    companion object {
        /**
         * Solves a 2D homography from >= 4 corresponding point pairs via normalized DLT
         * (Gaussian elimination with partial pivoting on the 8x8 linear system for exact 4-point
         * or least-squares normal equations A^T A x = A^T b).
         */
        fun solve(src: List<Point2D>, dst: List<Point2D>): Homography2D? {
            if (src.size < 4 || src.size != dst.size) return null
            val n = src.size
            // Build normal equations (A^T A) h = A^T b with h8 = 1
            val ata = Array(8) { DoubleArray(8) }
            val atb = DoubleArray(8)

            fun accumulateRow(row: DoubleArray, rhs: Double) {
                for (r in 0 until 8) {
                    atb[r] += row[r] * rhs
                    for (c in 0 until 8) {
                        ata[r][c] += row[r] * row[c]
                    }
                }
            }

            for (k in 0 until n) {
                val x = src[k].x
                val y = src[k].y
                val u = dst[k].x
                val v = dst[k].y
                accumulateRow(doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y), u)
                accumulateRow(doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y), v)
            }

            val sol = solveLinearSystem(ata, atb) ?: return null
            return Homography2D(
                doubleArrayOf(
                    sol[0], sol[1], sol[2],
                    sol[3], sol[4], sol[5],
                    sol[6], sol[7], 1.0
                )
            )
        }

        internal fun solveLinearSystem(aIn: Array<DoubleArray>, bIn: DoubleArray): DoubleArray? {
            val n = bIn.size
            val a = Array(n) { r -> aIn[r].copyOf() }
            val b = bIn.copyOf()

            for (col in 0 until n) {
                var pivot = col
                var maxVal = abs(a[col][col])
                for (r in col + 1 until n) {
                    val v = abs(a[r][col])
                    if (v > maxVal) {
                        maxVal = v
                        pivot = r
                    }
                }
                if (maxVal < 1e-12) return null
                if (pivot != col) {
                    val tmpRow = a[col]; a[col] = a[pivot]; a[pivot] = tmpRow
                    val tmpB = b[col]; b[col] = b[pivot]; b[pivot] = tmpB
                }
                val diag = a[col][col]
                for (r in col + 1 until n) {
                    val factor = a[r][col] / diag
                    for (c in col until n) {
                        a[r][c] -= factor * a[col][c]
                    }
                    b[r] -= factor * b[col]
                }
            }

            val x = DoubleArray(n)
            for (r in n - 1 downTo 0) {
                var sum = b[r]
                for (c in r + 1 until n) {
                    sum -= a[r][c] * x[c]
                }
                x[r] = sum / a[r][r]
            }
            return x
        }
    }
}

object MetricGeometryMath {

    /** Default relative error threshold (5%) for flagging input vs. visual PnP distance mismatch. */
    const val DEFAULT_DISTANCE_MISMATCH_THRESHOLD = 0.05

    /**
     * Given 4 tag 3D centers (in camera coordinates, mm) ordered clockwise [P0, P1, P2, P3]
     * and optional per-tag unit surface normals from solvePnP, projects the 4 camera rays onto
     * a common best-fit plane to suppress individual-tag Z-depth jitter and returns the 6
     * pairwise center-to-center distances (mm).
     */
    fun computePlanarQuadDistancesFrom3DCenters(
        centers3D: List<Point3D>,
        normals3D: List<Point3D> = emptyList()
    ): QuadDistanceConfig? {
        if (centers3D.size != 4) return null
        if (centers3D.any { !it.x.isFinite() || !it.y.isFinite() || !it.z.isFinite() || it.z <= 1e-3 }) {
            return null
        }

        val cx = centers3D.map { it.x }.average()
        val cy = centers3D.map { it.y }.average()
        val cz = centers3D.map { it.z }.average()
        val centroid = Point3D(cx, cy, cz)

        // Determine a consistent unit plane normal facing toward the camera (dot(n, centroid) < 0)
        var nx = 0.0
        var ny = 0.0
        var nz = 0.0
        if (normals3D.size == 4) {
            for (i in 0 until 4) {
                val n = normals3D[i]
                val len = sqrt(n.x * n.x + n.y * n.y + n.z * n.z)
                if (!len.isFinite() || len < 1e-6) continue
                var ux = n.x / len
                var uy = n.y / len
                var uz = n.z / len
                // Flip normal so it points toward camera origin (dot(n, center) < 0)
                val dotWithCenter = ux * centers3D[i].x + uy * centers3D[i].y + uz * centers3D[i].z
                if (dotWithCenter > 0.0) {
                    ux = -ux; uy = -uy; uz = -uz
                }
                nx += ux; ny += uy; nz += uz
            }
        }

        var nLen = sqrt(nx * nx + ny * ny + nz * nz)
        if (nLen < 1e-6) {
            // Fallback: cross product of the two diagonals (P2 - P0) x (P3 - P1)
            val v1x = centers3D[2].x - centers3D[0].x
            val v1y = centers3D[2].y - centers3D[0].y
            val v1z = centers3D[2].z - centers3D[0].z
            val v2x = centers3D[3].x - centers3D[1].x
            val v2y = centers3D[3].y - centers3D[1].y
            val v2z = centers3D[3].z - centers3D[1].z
            nx = v1y * v2z - v1z * v2y
            ny = v1z * v2x - v1x * v2z
            nz = v1x * v2y - v1y * v2x
            nLen = sqrt(nx * nx + ny * ny + nz * nz)
        }

        val planarPts = if (nLen >= 1e-6) {
            nx /= nLen; ny /= nLen; nz /= nLen
            val planeD = nx * centroid.x + ny * centroid.y + nz * centroid.z
            centers3D.map { pt ->
                val denom = nx * pt.x + ny * pt.y + nz * pt.z
                if (abs(denom) > 1e-6) {
                    val lambda = planeD / denom
                    if (lambda.isFinite() && lambda in 0.5..2.0) {
                        Point3D(pt.x * lambda, pt.y * lambda, pt.z * lambda)
                    } else {
                        pt
                    }
                } else {
                    pt
                }
            }
        } else {
            centers3D
        }

        val s01 = planarPts[0].distanceTo(planarPts[1])
        val s12 = planarPts[1].distanceTo(planarPts[2])
        val s23 = planarPts[2].distanceTo(planarPts[3])
        val s30 = planarPts[3].distanceTo(planarPts[0])
        val d02 = planarPts[0].distanceTo(planarPts[2])
        val d13 = planarPts[1].distanceTo(planarPts[3])

        val all = doubleArrayOf(s01, s12, s23, s30, d02, d13)
        if (all.any { !it.isFinite() || it <= 1e-3 }) return null

        return QuadDistanceConfig(
            side01Mm = s01,
            side12Mm = s12,
            side23Mm = s23,
            side30Mm = s30,
            diag02Mm = d02,
            diag13Mm = d13
        )
    }

    /**
     * Computes the 6 pairwise center-to-center distances (mm) from 4 ordered [TagWorldConfig]s.
     */
    fun quadDistancesFromReferenceTags(referenceTags: List<TagWorldConfig>): QuadDistanceConfig? {
        if (referenceTags.size < 4) return null
        val pts = referenceTags.take(4).map { Point2D(it.centerXMm, it.centerYMm) }
        val s01 = pts[0].distanceTo(pts[1])
        val s12 = pts[1].distanceTo(pts[2])
        val s23 = pts[2].distanceTo(pts[3])
        val s30 = pts[3].distanceTo(pts[0])
        val d02 = pts[0].distanceTo(pts[2])
        val d13 = pts[1].distanceTo(pts[3])
        val all = doubleArrayOf(s01, s12, s23, s30, d02, d13)
        if (all.any { !it.isFinite() || it <= 1e-3 }) return null
        return QuadDistanceConfig(
            side01Mm = s01,
            side12Mm = s12,
            side23Mm = s23,
            side30Mm = s30,
            diag02Mm = d02,
            diag13Mm = d13
        )
    }

    /**
     * Compares user-entered 5 or 6 center-to-center distances against visual PnP estimates.
     * Any edge/diagonal whose relative error |input - visual| / visual exceeds [threshold]
     * (default 5%) is flagged.
     */
    fun validateQuadDistancesAgainstVisual(
        input: QuadDistanceConfig,
        visual: VisualQuadDistanceEstimate,
        threshold: Double = DEFAULT_DISTANCE_MISMATCH_THRESHOLD
    ): QuadDistanceValidationResult {
        val id0 = visual.tagIds.getOrNull(0) ?: 0
        val id1 = visual.tagIds.getOrNull(1) ?: 1
        val id2 = visual.tagIds.getOrNull(2) ?: 2
        val id3 = visual.tagIds.getOrNull(3) ?: 3
        val vd = visual.distances

        fun makeItem(key: String, label: String, inputVal: Double, visualVal: Double): QuadDistanceCheckItem {
            val diff = inputVal - visualVal
            val rel = abs(diff) / visualVal.coerceAtLeast(1e-6)
            return QuadDistanceCheckItem(
                key = key,
                label = label,
                inputMm = inputVal,
                visualMm = visualVal,
                diffMm = diff,
                relativeError = rel,
                exceedsThreshold = rel > threshold
            )
        }

        val items = mutableListOf(
            makeItem("side01", "上边 $id0↔$id1", input.side01Mm, vd.side01Mm),
            makeItem("side12", "右边 $id1↔$id2", input.side12Mm, vd.side12Mm),
            makeItem("side23", "下边 $id2↔$id3", input.side23Mm, vd.side23Mm),
            makeItem("side30", "左边 $id3↔$id0", input.side30Mm, vd.side30Mm),
            makeItem("diag02", "对角 $id0↔$id2", input.diag02Mm, vd.diag02Mm)
        )
        val inputDiag13 = input.diag13Mm
        val visualDiag13 = vd.diag13Mm
        if (inputDiag13 != null && visualDiag13 != null) {
            items.add(makeItem("diag13", "对角 $id1↔$id3", inputDiag13, visualDiag13))
        }
        return QuadDistanceValidationResult(items = items, threshold = threshold)
    }

    /**
     * Exponentially smooths two [VisualQuadDistanceEstimate]s when tag IDs match,
     * reducing frame-to-frame PnP jitter in the live preview UI.
     */
    fun smoothVisualDistances(
        previous: VisualQuadDistanceEstimate?,
        current: VisualQuadDistanceEstimate?,
        alpha: Double = 0.35
    ): VisualQuadDistanceEstimate? {
        if (current == null) return null
        if (previous == null || previous.tagIds != current.tagIds) return current
        val a = alpha.coerceIn(0.05, 1.0)
        fun blend(prev: Double, curr: Double) = prev * (1.0 - a) + curr * a
        val p = previous.distances
        val c = current.distances
        val d13 = if (p.diag13Mm != null && c.diag13Mm != null) {
            blend(p.diag13Mm, c.diag13Mm)
        } else {
            c.diag13Mm
        }
        return VisualQuadDistanceEstimate(
            tagIds = current.tagIds,
            distances = QuadDistanceConfig(
                side01Mm = blend(p.side01Mm, c.side01Mm),
                side12Mm = blend(p.side12Mm, c.side12Mm),
                side23Mm = blend(p.side23Mm, c.side23Mm),
                side30Mm = blend(p.side30Mm, c.side30Mm),
                diag02Mm = blend(p.diag02Mm, c.diag02Mm),
                diag13Mm = d13
            )
        )
    }

    fun computeReprojectionErrorMm(
        pixelPoints: List<Point2D>,
        worldPointsMm: List<Point2D>,
        homography: Homography2D
    ): Double {
        if (pixelPoints.isEmpty() || pixelPoints.size != worldPointsMm.size) return Double.NaN
        var sumSq = 0.0
        for (i in pixelPoints.indices) {
            val projected = homography.project(pixelPoints[i])
            val d = projected.distanceTo(worldPointsMm[i])
            sumSq += d * d
        }
        return kotlin.math.sqrt(sumSq / pixelPoints.size)
    }

    fun computePolylineArcLength(points: List<Point2D>): Double {
        if (points.size < 2) return 0.0
        var total = 0.0
        for (i in 1 until points.size) {
            total += points[i - 1].distanceTo(points[i])
        }
        return total
    }

    fun resolveDiameterTargetArcLengthMm(
        totalLengthMm: Double,
        mode: DiameterMeasureMode,
        offsetMm: Double,
        ratio: Double
    ): Double {
        if (totalLengthMm <= 0.0) return 0.0
        val raw = when (mode) {
            DiameterMeasureMode.DISTANCE_FROM_TIP_MM -> offsetMm
            DiameterMeasureMode.DISTANCE_FROM_CUT_MM -> totalLengthMm - offsetMm
            DiameterMeasureMode.RATIO_ALONG_EFFECTIVE -> totalLengthMm * ratio
        }
        // Clamp strictly inside the spear so boundary ray-casting stays well-defined
        val margin = (totalLengthMm * 0.05).coerceAtMost(5.0)
        return raw.coerceIn(margin, (totalLengthMm - margin).coerceAtLeast(margin))
    }

    data class SampledPolylinePoint(
        val index: Int,
        val point: Point2D,
        val unitTangent: Point2D
    )

    /**
     * Finds the interpolated point and unit tangent along [points] at [targetArcLength]
     * measured from points.first() (tip) towards points.last() (cut boundary).
     */
    fun samplePolylineAtArcLength(
        points: List<Point2D>,
        targetArcLength: Double
    ): SampledPolylinePoint {
        require(points.size >= 2) { "Polyline requires at least 2 points" }
        var accumulated = 0.0
        for (i in 1 until points.size) {
            val p0 = points[i - 1]
            val p1 = points[i]
            val segLen = p0.distanceTo(p1)
            if (accumulated + segLen >= targetArcLength || i == points.lastIndex) {
                val t = if (segLen > 1e-9) {
                    ((targetArcLength - accumulated) / segLen).coerceIn(0.0, 1.0)
                } else 0.0
                val pt = Point2D(p0.x + (p1.x - p0.x) * t, p0.y + (p1.y - p0.y) * t)
                val dx = p1.x - p0.x
                val dy = p1.y - p0.y
                val norm = hypot(dx, dy).coerceAtLeast(1e-9)
                return SampledPolylinePoint(
                    index = i - 1,
                    point = pt,
                    unitTangent = Point2D(dx / norm, dy / norm)
                )
            }
            accumulated += segLen
        }
        val last = points.last()
        val prev = points[points.size - 2]
        val norm = hypot(last.x - prev.x, last.y - prev.y).coerceAtLeast(1e-9)
        return SampledPolylinePoint(
            index = points.size - 2,
            point = last,
            unitTangent = Point2D((last.x - prev.x) / norm, (last.y - prev.y) / norm)
        )
    }

    data class QuadTrilaterationResult(
        val pointsMm: List<Point2D>,
        val rmsResidualMm: Double,
        val maxResidualMm: Double,
        val hasRedundantCheck: Boolean
    )

    /**
     * Solves 2D planar coordinates (mm) for 4 clockwise-ordered points (P0=TL, P1=TR, P2=BR, P3=BL)
     * from 4 side lengths and 1 or 2 diagonals measured with a ruler.
     *
     * Coordinate frame: P0 = (0, 0), P1 = (x1, 0) with x1 > 0, and P2/P3 in the y > 0 half-plane.
     * When both diagonals are provided (6 distances for 5 internal DOF), Levenberg-Marquardt
     * least-squares refines all 4 points and reports the geometric consistency residual (mm).
     */
    fun solveQuadFromDistances(config: QuadDistanceConfig): QuadTrilaterationResult? {
        val d01 = config.side01Mm
        val d12 = config.side12Mm
        val d23 = config.side23Mm
        val d30 = config.side30Mm
        val d02 = config.diag02Mm
        val d13 = config.diag13Mm

        val required = doubleArrayOf(d01, d12, d23, d30, d02)
        if (required.any { !it.isFinite() || it <= 1e-3 }) return null
        if (d13 != null && (!d13.isFinite() || d13 <= 1e-3)) return null

        // Initial closed-form solution from the 5 distances (P0-P1-P2 and P0-P2-P3)
        var x1 = d01
        var x2 = (d01 * d01 + d02 * d02 - d12 * d12) / (2.0 * d01)
        val y2Sq = d02 * d02 - x2 * x2
        if (y2Sq <= 1e-4) return null
        var y2 = sqrt(y2Sq)

        // Unit vector along P0->P2 and perpendicular vector toward BL side
        val ux = x2 / d02
        val uy = y2 / d02
        val a = (d02 * d02 + d30 * d30 - d23 * d23) / (2.0 * d02)
        val hSq = d30 * d30 - a * a
        if (hSq <= 1e-4) return null
        val h = sqrt(hSq)
        var x3 = a * ux - h * uy
        var y3 = a * uy + h * ux

        if (d13 == null) {
            return QuadTrilaterationResult(
                pointsMm = listOf(
                    Point2D(0.0, 0.0),
                    Point2D(x1, 0.0),
                    Point2D(x2, y2),
                    Point2D(x3, y3)
                ),
                rmsResidualMm = 0.0,
                maxResidualMm = 0.0,
                hasRedundantCheck = false
            )
        }

        // Refine 5 unknowns [x1, x2, y2, x3, y3] against all 6 measured distances via damped Gauss-Newton
        val params = doubleArrayOf(x1, x2, y2, x3, y3)
        val targets = doubleArrayOf(d01, d12, d23, d30, d02, d13)

        fun evalResiduals(p: DoubleArray): DoubleArray {
            val px1 = p[0]; val px2 = p[1]; val py2 = p[2]; val px3 = p[3]; val py3 = p[4]
            return doubleArrayOf(
                abs(px1) - targets[0],
                hypot(px2 - px1, py2) - targets[1],
                hypot(px3 - px2, py3 - py2) - targets[2],
                hypot(px3, py3) - targets[3],
                hypot(px2, py2) - targets[4],
                hypot(px3 - px1, py3) - targets[5]
            )
        }

        var lambda = 1e-4
        for (iter in 0 until 25) {
            val r = evalResiduals(params)
            val cost = r.sumOf { it * it }
            if (cost < 1e-18) break

            val px1 = params[0]; val px2 = params[1]; val py2 = params[2]; val px3 = params[3]; val py3 = params[4]
            val l12 = hypot(px2 - px1, py2).coerceAtLeast(1e-9)
            val l23 = hypot(px3 - px2, py3 - py2).coerceAtLeast(1e-9)
            val l30 = hypot(px3, py3).coerceAtLeast(1e-9)
            val l02 = hypot(px2, py2).coerceAtLeast(1e-9)
            val l13 = hypot(px3 - px1, py3).coerceAtLeast(1e-9)

            // 6x5 Jacobian of residuals w.r.t. [x1, x2, y2, x3, y3]
            val jac = arrayOf(
                doubleArrayOf(if (px1 >= 0.0) 1.0 else -1.0, 0.0, 0.0, 0.0, 0.0),
                doubleArrayOf((px1 - px2) / l12, (px2 - px1) / l12, py2 / l12, 0.0, 0.0),
                doubleArrayOf(0.0, (px2 - px3) / l23, (py2 - py3) / l23, (px3 - px2) / l23, (py3 - py2) / l23),
                doubleArrayOf(0.0, 0.0, 0.0, px3 / l30, py3 / l30),
                doubleArrayOf(0.0, px2 / l02, py2 / l02, 0.0, 0.0),
                doubleArrayOf((px1 - px3) / l13, 0.0, 0.0, (px3 - px1) / l13, py3 / l13)
            )

            val jtj = Array(5) { DoubleArray(5) }
            val jtr = DoubleArray(5)
            for (k in 0 until 6) {
                for (i in 0 until 5) {
                    jtr[i] -= jac[k][i] * r[k]
                    for (j in 0 until 5) {
                        jtj[i][j] += jac[k][i] * jac[k][j]
                    }
                }
            }
            for (i in 0 until 5) {
                jtj[i][i] += lambda
            }

            val delta = Homography2D.solveLinearSystem(jtj, jtr) ?: break
            val candidate = DoubleArray(5) { params[it] + delta[it] }
            val candCost = evalResiduals(candidate).sumOf { it * it }
            if (candCost < cost) {
                for (i in 0 until 5) params[i] = candidate[i]
                lambda = (lambda * 0.3).coerceAtLeast(1e-9)
                if (delta.maxOf { abs(it) } < 1e-9) break
            } else {
                lambda = (lambda * 5.0).coerceAtMost(1e6)
            }
        }

        val finalRes = evalResiduals(params)
        val rms = sqrt(finalRes.sumOf { it * it } / 6.0)
        val maxAbs = finalRes.maxOf { abs(it) }

        return QuadTrilaterationResult(
            pointsMm = listOf(
                Point2D(0.0, 0.0),
                Point2D(params[0], 0.0),
                Point2D(params[1], params[2]),
                Point2D(params[3], params[4])
            ),
            rmsResidualMm = rms,
            maxResidualMm = maxAbs,
            hasRedundantCheck = true
        )
    }

    data class TagEdgeScaleCheck(
        val meanEdgeMm: Double,
        val rmsErrorMm: Double,
        val maxAbsErrorMm: Double,
        val edgeCount: Int
    )

    /**
     * Rotation-invariant scale sanity check: projects each detected tag's 4 corners through
     * [homography] and compares the resulting physical edge lengths against [expectedTagSizeMm].
     * Catches wrong reference coordinates or severe tilt distortion even with 4-point homography.
     */
    fun evaluateTagEdgeScale(
        tags: List<DetectedTag>,
        homography: Homography2D,
        expectedTagSizeMm: Double
    ): TagEdgeScaleCheck? {
        if (!expectedTagSizeMm.isFinite() || expectedTagSizeMm <= 0.0 || tags.isEmpty()) return null
        val edges = ArrayList<Double>(tags.size * 4)
        for (tag in tags) {
            if (tag.cornersPx.size != 4) continue
            val projected = tag.cornersPx.map { homography.project(it) }
            for (i in 0 until 4) {
                edges.add(projected[i].distanceTo(projected[(i + 1) % 4]))
            }
        }
        if (edges.isEmpty()) return null
        val mean = edges.average()
        val rms = sqrt(edges.sumOf { (it - expectedTagSizeMm) * (it - expectedTagSizeMm) } / edges.size)
        val maxAbs = edges.maxOf { abs(it - expectedTagSizeMm) }
        return TagEdgeScaleCheck(
            meanEdgeMm = mean,
            rmsErrorMm = rms,
            maxAbsErrorMm = maxAbs,
            edgeCount = edges.size
        )
    }

    /**
     * Orders 4 detected tags clockwise starting from top-left (TL -> TR -> BR -> BL)
     * in image pixel space (x right, y down).
     */
    fun orderTagsClockwiseFromTopLeft(tags: List<DetectedTag>): List<DetectedTag> {
        if (tags.size != 4) return tags
        val cx = tags.map { it.centerPx.x }.average()
        val cy = tags.map { it.centerPx.y }.average()
        val cw = tags.sortedBy { atan2(it.centerPx.y - cy, it.centerPx.x - cx) }
        val tlIndex = cw.indices.minByOrNull { cw[it].centerPx.x + cw[it].centerPx.y } ?: 0
        return List(4) { i -> cw[(tlIndex + i) % 4] }
    }

    /**
     * Averages detected tag centers and corners across multiple stable frames and solves
     * a persisted [LockedExtrinsics] homography with rotation-invariant tag-edge scale check.
     */
    fun buildLockedExtrinsicsFromFrames(
        frameTags: List<List<DetectedTag>>,
        referenceTags: List<TagWorldConfig>,
        imageWidth: Int,
        imageHeight: Int,
        undistorted: Boolean,
        expectedTagSizeMm: Double,
        timestampMs: Long = System.currentTimeMillis()
    ): LockedExtrinsics? {
        if (frameTags.isEmpty() || referenceTags.size < 4) return null
        val refMap = referenceTags.associateBy { it.tagId }

        val centerAccum = LinkedHashMap<Int, MutableList<Point2D>>()
        val cornerAccum = LinkedHashMap<Int, MutableList<List<Point2D>>>()
        var validFrames = 0

        for (tags in frameTags) {
            val matched = tags.filter { it.tagId in refMap }
            if (matched.size < 4) continue
            validFrames++
            for (tag in matched) {
                centerAccum.getOrPut(tag.tagId) { mutableListOf() }.add(tag.centerPx)
                if (tag.cornersPx.size == 4) {
                    cornerAccum.getOrPut(tag.tagId) { mutableListOf() }.add(tag.cornersPx)
                }
            }
        }
        if (validFrames == 0) return null

        val avgTags = mutableListOf<DetectedTag>()
        val srcPx = mutableListOf<Point2D>()
        val dstMm = mutableListOf<Point2D>()

        for (ref in referenceTags) {
            val centers = centerAccum[ref.tagId] ?: continue
            if (centers.isEmpty()) continue
            val avgCenter = Point2D(
                x = centers.map { it.x }.average(),
                y = centers.map { it.y }.average()
            )
            val cornerSamples = cornerAccum[ref.tagId].orEmpty()
            val avgCorners = if (cornerSamples.isNotEmpty()) {
                (0 until 4).map { idx ->
                    Point2D(
                        x = cornerSamples.map { it[idx].x }.average(),
                        y = cornerSamples.map { it[idx].y }.average()
                    )
                }
            } else {
                emptyList()
            }
            avgTags.add(DetectedTag(ref.tagId, avgCenter, avgCorners))
            srcPx.add(avgCenter)
            dstMm.add(Point2D(ref.centerXMm, ref.centerYMm))
        }
        if (srcPx.size < 4) return null

        val homography = Homography2D.solve(srcPx, dstMm) ?: return null
        val scaleCheck = evaluateTagEdgeScale(avgTags, homography, expectedTagSizeMm)

        return LockedExtrinsics(
            homographyMatrix = homography.m.toList(),
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            undistorted = undistorted,
            tagEdgeScaleErrorMm = scaleCheck?.rmsErrorMm,
            measuredTagEdgeMeanMm = scaleCheck?.meanEdgeMm,
            sampleFrames = validFrames,
            calibratedAtMs = timestampMs
        )
    }
}
