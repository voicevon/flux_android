package com.aspflux.android.domain.vision

import com.aspflux.android.domain.model.DetectedTag
import com.aspflux.android.domain.model.DiameterMeasureMode
import com.aspflux.android.domain.model.Point2D
import com.aspflux.android.domain.model.Point3D
import com.aspflux.android.domain.model.QuadDistanceConfig
import com.aspflux.android.domain.model.TagWorldConfig
import com.aspflux.android.domain.model.VisualQuadDistanceEstimate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class MetricGeometryMathTest {

    @Test
    fun `homography accurately projects points protruding outside 4-tag quadrilateral`() {
        // Ground-truth perspective transform: world (mm) -> camera pixel
        val worldToPixel = Homography2D(
            doubleArrayOf(
                3.2, 0.15, 220.0,
                -0.12, 3.0, 180.0,
                0.0004, -0.0003, 1.0
            )
        )

        // 4 AprilTags placed in an interior (non-outer-corner) region: [0..160] x [0..120] mm
        val tagWorldPts = listOf(
            Point2D(0.0, 0.0),
            Point2D(160.0, 0.0),
            Point2D(150.0, 120.0), // intentionally non-rectangular
            Point2D(10.0, 115.0)
        )
        val tagPixelPts = tagWorldPts.map { worldToPixel.project(it) }

        val pixelToWorld = Homography2D.solve(tagPixelPts, tagWorldPts)
        assertNotNull(pixelToWorld)

        val reprojErr = MetricGeometryMath.computeReprojectionErrorMm(
            tagPixelPts, tagWorldPts, pixelToWorld!!
        )
        assertTrue("Reprojection error should be near zero, was $reprojErr", reprojErr < 1e-4)

        // Test asparagus spear protruding WELL OUTSIDE the 4-tag quad:
        // Tip at (-60, -40) mm, Cut boundary at (230, 180) mm
        val protrudingTipMm = Point2D(-60.0, -40.0)
        val protrudingCutMm = Point2D(230.0, 180.0)
        val expectedLengthMm = protrudingTipMm.distanceTo(protrudingCutMm)

        val measuredTipMm = pixelToWorld.project(worldToPixel.project(protrudingTipMm))
        val measuredCutMm = pixelToWorld.project(worldToPixel.project(protrudingCutMm))
        val measuredLengthMm = measuredTipMm.distanceTo(measuredCutMm)

        assertEquals(expectedLengthMm, measuredLengthMm, 0.01)

        // Verify inverse round-trip
        val inv = pixelToWorld.inverse()
        assertNotNull(inv)
        val backToPx = inv!!.project(measuredTipMm)
        val origPx = worldToPixel.project(protrudingTipMm)
        assertEquals(origPx.x, backToPx.x, 1e-3)
        assertEquals(origPx.y, backToPx.y, 1e-3)
    }

    @Test
    fun `curved polyline arc length matches quarter circle circumference`() {
        val radius = 100.0
        val steps = 200
        val arcPoints = (0..steps).map { i ->
            val theta = (PI / 2.0) * (i.toDouble() / steps)
            Point2D(radius * cos(theta), radius * sin(theta))
        }
        val arcLength = MetricGeometryMath.computePolylineArcLength(arcPoints)
        val expected = (PI / 2.0) * radius
        assertEquals(expected, arcLength, 0.05)
    }

    @Test
    fun `diameter target arc length resolves correctly for all modes`() {
        val totalLen = 200.0

        val fromTip = MetricGeometryMath.resolveDiameterTargetArcLengthMm(
            totalLen, DiameterMeasureMode.DISTANCE_FROM_TIP_MM, offsetMm = 150.0, ratio = 0.5
        )
        assertEquals(150.0, fromTip, 1e-6)

        val fromCut = MetricGeometryMath.resolveDiameterTargetArcLengthMm(
            totalLen, DiameterMeasureMode.DISTANCE_FROM_CUT_MM, offsetMm = 20.0, ratio = 0.5
        )
        assertEquals(180.0, fromCut, 1e-6)

        val byRatio = MetricGeometryMath.resolveDiameterTargetArcLengthMm(
            totalLen, DiameterMeasureMode.RATIO_ALONG_EFFECTIVE, offsetMm = 15.0, ratio = 0.75
        )
        assertEquals(150.0, byRatio, 1e-6)

        // Sample straight vertical spear of 200mm
        val line = listOf(Point2D(0.0, 0.0), Point2D(0.0, 100.0), Point2D(0.0, 200.0))
        val sampled = MetricGeometryMath.samplePolylineAtArcLength(line, 150.0)
        assertEquals(0.0, sampled.point.x, 1e-6)
        assertEquals(150.0, sampled.point.y, 1e-6)
        assertEquals(0.0, sampled.unitTangent.x, 1e-6)
        assertEquals(1.0, sampled.unitTangent.y, 1e-6)
    }

    @Test
    fun `6-distance trilateration recovers skewed hand-stuck quad and detects ruler errors`() {
        // Ground-truth non-rectangular hand-stuck quad
        val p0 = Point2D(0.0, 0.0)
        val p1 = Point2D(203.0, 0.0)
        val p2 = Point2D(196.0, 154.0)
        val p3 = Point2D(-4.0, 149.0)

        val exactCfg = QuadDistanceConfig(
            side01Mm = p0.distanceTo(p1),
            side12Mm = p1.distanceTo(p2),
            side23Mm = p2.distanceTo(p3),
            side30Mm = p3.distanceTo(p0),
            diag02Mm = p0.distanceTo(p2),
            diag13Mm = p1.distanceTo(p3)
        )

        val solved = MetricGeometryMath.solveQuadFromDistances(exactCfg)
        assertNotNull(solved)
        assertTrue(solved!!.hasRedundantCheck)
        assertTrue("Expected near-zero residual, got ${solved.rmsResidualMm}", solved.rmsResidualMm < 1e-6)
        assertEquals(p0.x, solved.pointsMm[0].x, 1e-4)
        assertEquals(p0.y, solved.pointsMm[0].y, 1e-4)
        assertEquals(p1.x, solved.pointsMm[1].x, 1e-4)
        assertEquals(p1.y, solved.pointsMm[1].y, 1e-4)
        assertEquals(p2.x, solved.pointsMm[2].x, 1e-4)
        assertEquals(p2.y, solved.pointsMm[2].y, 1e-4)
        assertEquals(p3.x, solved.pointsMm[3].x, 1e-4)
        assertEquals(p3.y, solved.pointsMm[3].y, 1e-4)

        // 5-distance exact solve (2nd diagonal omitted)
        val fiveDist = MetricGeometryMath.solveQuadFromDistances(exactCfg.copy(diag13Mm = null))
        assertNotNull(fiveDist)
        assertFalse(fiveDist!!.hasRedundantCheck)
        assertEquals(p3.x, fiveDist.pointsMm[3].x, 1e-4)
        assertEquals(p3.y, fiveDist.pointsMm[3].y, 1e-4)

        // Introduce a 5 mm ruler misread on diag13 -> consistency residual must flag it
        val noisy = MetricGeometryMath.solveQuadFromDistances(
            exactCfg.copy(diag13Mm = exactCfg.diag13Mm!! + 5.0)
        )
        assertNotNull(noisy)
        assertTrue("Expected residual > 0.5 mm for 5mm misread, got ${noisy!!.rmsResidualMm}", noisy.rmsResidualMm > 0.5)

        // Impossible triangle inequality -> null
        val impossible = MetricGeometryMath.solveQuadFromDistances(
            QuadDistanceConfig(100.0, 100.0, 100.0, 100.0, diag02Mm = 300.0, diag13Mm = 141.0)
        )
        assertNull(impossible)
    }

    @Test
    fun `rotation-invariant tag edge scale check validates rotated hand-stuck tags and catches wrong coordinates`() {
        val worldToPixel = Homography2D(
            doubleArrayOf(
                3.2, 0.15, 220.0,
                -0.12, 3.0, 180.0,
                0.0004, -0.0003, 1.0
            )
        )

        val tagSizeMm = 30.0
        val half = tagSizeMm * 0.5
        val centersMm = listOf(
            Point2D(0.0, 0.0),
            Point2D(200.0, 0.0),
            Point2D(195.0, 152.0),
            Point2D(-3.0, 148.0)
        )
        // Arbitrary hand-stuck sticker rotations (degrees)
        val rotationsDeg = listOf(12.0, -23.0, 37.0, 5.0)

        val detectedTags = centersMm.mapIndexed { idx, c ->
            val rad = Math.toRadians(rotationsDeg[idx])
            val cs = cos(rad)
            val sn = sin(rad)
            val localCorners = listOf(
                Point2D(-half, -half),
                Point2D(half, -half),
                Point2D(half, half),
                Point2D(-half, half)
            )
            val cornersPx = localCorners.map { lc ->
                val wx = c.x + lc.x * cs - lc.y * sn
                val wy = c.y + lc.x * sn + lc.y * cs
                worldToPixel.project(Point2D(wx, wy))
            }
            DetectedTag(
                tagId = 10 + idx,
                centerPx = worldToPixel.project(c),
                cornersPx = cornersPx
            )
        }

        val trueH = Homography2D.solve(detectedTags.map { it.centerPx }, centersMm)!!
        val goodCheck = MetricGeometryMath.evaluateTagEdgeScale(detectedTags, trueH, tagSizeMm)
        assertNotNull(goodCheck)
        assertEquals(tagSizeMm, goodCheck!!.meanEdgeMm, 0.05)
        assertTrue("Expected near-zero scale error, got ${goodCheck.rmsErrorMm}", goodCheck.rmsErrorMm < 0.05)

        // Now pretend user typed wrong coordinates (10% larger) -> 4-point reproj error is still 0,
        // but tag edge scale check catches the ~3 mm scale error!
        val wrongCentersMm = centersMm.map { Point2D(it.x * 1.1, it.y * 1.1) }
        val wrongH = Homography2D.solve(detectedTags.map { it.centerPx }, wrongCentersMm)!!
        val badCheck = MetricGeometryMath.evaluateTagEdgeScale(detectedTags, wrongH, tagSizeMm)
        assertNotNull(badCheck)
        assertTrue("Expected scale error > 2.0 mm, got ${badCheck!!.rmsErrorMm}", badCheck.rmsErrorMm > 2.0)

        // Verify clockwise ordering from shuffled tags
        val shuffled = listOf(detectedTags[2], detectedTags[0], detectedTags[3], detectedTags[1])
        val ordered = MetricGeometryMath.orderTagsClockwiseFromTopLeft(shuffled)
        assertEquals(listOf(10, 11, 12, 13), ordered.map { it.tagId })

        // Verify multi-frame locked extrinsics builder
        val refs = centersMm.mapIndexed { idx, c -> TagWorldConfig(10 + idx, c.x, c.y) }
        val locked = MetricGeometryMath.buildLockedExtrinsicsFromFrames(
            frameTags = List(10) { detectedTags },
            referenceTags = refs,
            imageWidth = 1920,
            imageHeight = 1080,
            undistorted = true,
            expectedTagSizeMm = tagSizeMm
        )
        assertNotNull(locked)
        assertEquals(10, locked!!.sampleFrames)
        assertTrue(locked.isCompatibleWith(1920, 1080, true))
        assertFalse(locked.isCompatibleWith(1280, 720, true))
        assertFalse(locked.isCompatibleWith(1920, 1080, false))
    }

    @Test
    fun `planar 3D center distance estimation recovers tilted quad and suppresses ray Z-jitter`() {
        // Construct a 200x150 mm planar quad tilted by 25 deg around X and placed at Z = 600 mm
        val tiltRad = Math.toRadians(25.0)
        val ct = cos(tiltRad)
        val st = sin(tiltRad)
        val localPts = listOf(
            Point2D(-100.0, -75.0),
            Point2D(100.0, -75.0),
            Point2D(100.0, 75.0),
            Point2D(-100.0, 75.0)
        )
        val centers3D = localPts.map { p ->
            Point3D(
                x = p.x,
                y = p.y * ct,
                z = 600.0 + p.y * st
            )
        }
        // Surface normal of the tilted plane (pointing toward camera)
        val planeNormal = Point3D(0.0, st, -ct)
        val normals = List(4) { planeNormal }

        val exact = MetricGeometryMath.computePlanarQuadDistancesFrom3DCenters(centers3D, normals)
        assertNotNull(exact)
        assertEquals(200.0, exact!!.side01Mm, 1e-4)
        assertEquals(150.0, exact.side12Mm, 1e-4)
        assertEquals(200.0, exact.side23Mm, 1e-4)
        assertEquals(150.0, exact.side30Mm, 1e-4)
        assertEquals(250.0, exact.diag02Mm, 1e-4)
        assertEquals(250.0, exact.diag13Mm!!, 1e-4)

        // Inject opposite ray-depth jitter (+1.5%, -1.5%, +1.0%, -1.0%) simulating noisy single-tag PnP
        val scales = listOf(1.015, 0.985, 1.010, 0.990)
        val jitteredCenters = centers3D.mapIndexed { idx, c ->
            val s = scales[idx]
            Point3D(c.x * s, c.y * s, c.z * s)
        }
        val denoised = MetricGeometryMath.computePlanarQuadDistancesFrom3DCenters(jitteredCenters, normals)
        assertNotNull(denoised)
        // Ray-plane projection removes relative depth jitter so all edges remain within < 1 mm
        assertEquals(200.0, denoised!!.side01Mm, 1.0)
        assertEquals(150.0, denoised.side12Mm, 1.0)
        assertEquals(200.0, denoised.side23Mm, 1.0)
        assertEquals(150.0, denoised.side30Mm, 1.0)
        assertEquals(250.0, denoised.diag02Mm, 1.0)
        assertEquals(250.0, denoised.diag13Mm!!, 1.0)
    }

    @Test
    fun `visual distance validation flags edges exceeding 5 percent threshold and smooths estimates`() {
        val visual = VisualQuadDistanceEstimate(
            tagIds = listOf(10, 11, 12, 13),
            distances = QuadDistanceConfig(
                side01Mm = 200.0,
                side12Mm = 150.0,
                side23Mm = 200.0,
                side30Mm = 150.0,
                diag02Mm = 250.0,
                diag13Mm = 250.0
            )
        )

        // All within 2% -> no warning
        val goodInput = QuadDistanceConfig(203.0, 148.0, 198.0, 152.0, 253.0, 247.0)
        val goodRes = MetricGeometryMath.validateQuadDistancesAgainstVisual(goodInput, visual)
        assertFalse(goodRes.hasWarning)
        assertEquals(6, goodRes.items.size)
        assertTrue(goodRes.maxRelativeError < 0.02)

        // side01 off by +8% (216 vs 200) and diag13 off by -6% (235 vs 250) -> flags exactly those 2
        val badInput = QuadDistanceConfig(216.0, 150.0, 200.0, 150.0, 250.0, 235.0)
        val badRes = MetricGeometryMath.validateQuadDistancesAgainstVisual(badInput, visual)
        assertTrue(badRes.hasWarning)
        assertEquals(listOf("side01", "diag13"), badRes.mismatchedItems.map { it.key })
        assertEquals("上边 10↔11", badRes.findByKey("side01")!!.label)
        assertEquals(0.08, badRes.findByKey("side01")!!.relativeError, 1e-6)
        assertEquals(0.06, badRes.findByKey("diag13")!!.relativeError, 1e-6)

        // 5-distance input (diag13 omitted) -> validates 5 items
        val fiveRes = MetricGeometryMath.validateQuadDistancesAgainstVisual(
            badInput.copy(diag13Mm = null),
            visual
        )
        assertEquals(5, fiveRes.items.size)
        assertEquals(listOf("side01"), fiveRes.mismatchedItems.map { it.key })

        // Reference tag pairwise helper
        val refs = listOf(
            TagWorldConfig(10, 0.0, 0.0),
            TagWorldConfig(11, 200.0, 0.0),
            TagWorldConfig(12, 200.0, 150.0),
            TagWorldConfig(13, 0.0, 150.0)
        )
        val fromRefs = MetricGeometryMath.quadDistancesFromReferenceTags(refs)
        assertNotNull(fromRefs)
        assertEquals(200.0, fromRefs!!.side01Mm, 1e-6)
        assertEquals(250.0, fromRefs.diag02Mm, 1e-6)

        // Smoothing blends matching tagIds and resets on tagId change
        val nextVisual = visual.copy(distances = visual.distances.copy(side01Mm = 210.0))
        val blended = MetricGeometryMath.smoothVisualDistances(visual, nextVisual, alpha = 0.5)
        assertEquals(205.0, blended!!.distances.side01Mm, 1e-6)

        val diffIds = nextVisual.copy(tagIds = listOf(1, 2, 3, 4))
        val reset = MetricGeometryMath.smoothVisualDistances(visual, diffIds, alpha = 0.5)
        assertEquals(210.0, reset!!.distances.side01Mm, 1e-6)
    }
}
