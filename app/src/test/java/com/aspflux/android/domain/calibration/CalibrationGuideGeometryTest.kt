package com.aspflux.android.domain.calibration

import com.aspflux.android.domain.model.AlgorithmConfig
import com.aspflux.android.domain.model.CameraIntrinsics
import com.aspflux.android.domain.model.ChessboardSpec
import com.aspflux.android.domain.model.NormPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class CalibrationGuideGeometryTest {

    @Test
    fun defaultGuidePoses_has24DiversePosesWithinViewport() {
        val poses = CalibrationGuideGeometry.defaultGuidePoses()
        assertEquals(24, poses.size)

        val spec = ChessboardSpec()
        var tiltedCount = 0
        for (pose in poses) {
            if (pose.pitchDeg != 0f || pose.yawDeg != 0f || pose.rollDeg != 0f) {
                tiltedCount++
            }
            val mesh = CalibrationGuideGeometry.projectGuideMesh(pose, spec, viewportAspect = 0.75f)
            assertEquals(4, mesh.outerQuad.size)
            assertEquals(4, mesh.cornerDepths.size)
            assertTrue("All projected corners should stay inside safe viewport for ${pose.title}",
                mesh.outerQuad.all { it.x in -0.05f..1.05f && it.y in -0.05f..1.05f })
        }
        assertTrue("Majority of poses should have 3D tilt for accurate calibration", tiltedCount >= 14)
    }

    @Test
    fun positivePitch_foreshortensTopEdgeRelativeToBottomEdge() {
        val spec = ChessboardSpec()
        val pitchPose = CalibrationGuideGeometry.defaultGuidePoses().first { it.pitchDeg > 20f && it.yawDeg == 0f }
        val mesh = CalibrationGuideGeometry.projectGuideMesh(pitchPose, spec, viewportAspect = 0.75f)

        val (tl, tr, br, bl) = mesh.outerQuad
        val topLen = hypot(tr.x - tl.x, tr.y - tl.y)
        val botLen = hypot(br.x - bl.x, br.y - bl.y)

        assertTrue("Top edge ($topLen) should be shorter than bottom edge ($botLen) under positive pitch", topLen < botLen)
        // Top corners should have larger depth (farther from camera) than bottom corners
        assertTrue(mesh.cornerDepths[0] > mesh.cornerDepths[3])
        assertTrue(mesh.cornerDepths[1] > mesh.cornerDepths[2])
    }

    @Test
    fun positiveYaw_foreshortensRightEdgeRelativeToLeftEdge() {
        val spec = ChessboardSpec()
        val yawPose = CalibrationGuideGeometry.defaultGuidePoses().first { it.yawDeg > 20f && it.pitchDeg == 0f }
        val mesh = CalibrationGuideGeometry.projectGuideMesh(yawPose, spec, viewportAspect = 0.75f)

        val (tl, tr, br, bl) = mesh.outerQuad
        val leftLen = hypot(bl.x - tl.x, bl.y - tl.y)
        val rightLen = hypot(br.x - tr.x, br.y - tr.y)

        assertTrue("Right edge ($rightLen) should be shorter than left edge ($leftLen) under positive yaw", rightLen < leftLen)
    }

    @Test
    fun evaluateAlignment_recognizesExactAnd180ReversedQuad() {
        val spec = ChessboardSpec()
        val pose = CalibrationGuideGeometry.defaultGuidePoses().first()
        val target = CalibrationGuideGeometry.projectGuideMesh(pose, spec, 0.75f).outerQuad

        // Exact match
        val exact = CalibrationGuideGeometry.evaluateAlignment(target, target)
        assertTrue(exact.detected)
        assertTrue(exact.aligned)
        assertTrue(exact.matchScore > 0.99f)

        // 180-degree rotated corner order (common when chessboard is held upside down)
        val rotated180 = listOf(target[2], target[3], target[0], target[1])
        val revMatch = CalibrationGuideGeometry.evaluateAlignment(rotated180, target)
        assertTrue(revMatch.aligned)
        assertTrue(revMatch.matchScore > 0.99f)

        // Shifted off-center should fail alignment and instruct direction
        val shiftedLeft = target.map { NormPoint(it.x - 0.25f, it.y) }
        val misaligned = CalibrationGuideGeometry.evaluateAlignment(shiftedLeft, target)
        assertTrue(misaligned.detected)
        assertFalse(misaligned.aligned)
        assertTrue(misaligned.guidanceText.contains("向右"))
    }

    @Test
    fun algorithmConfig_roundTripsCameraIntrinsicsJson() {
        val intrinsics = CameraIntrinsics(
            imageWidth = 1920,
            imageHeight = 1080,
            fx = 1450.25,
            fy = 1448.90,
            cx = 960.5,
            cy = 540.2,
            k1 = -0.082,
            k2 = 0.015,
            p1 = 0.0004,
            p2 = -0.0002,
            k3 = -0.003,
            rmsReprojectionErrorPx = 0.312,
            sampleCount = 24
        )
        val cfg = AlgorithmConfig(enableUndistortion = true, cameraIntrinsics = intrinsics)
        val decoded = AlgorithmConfig.fromJson(cfg.toJson())
        assertTrue(decoded.enableUndistortion)
        assertEquals(intrinsics, decoded.cameraIntrinsics)
    }

    @Test
    fun selectWorstSampleIndicesForRetake_respectsThresholdAndClampsBetween3And6() {
        // Case 1: Only 1 sample >= 1.0 px -> clamped up to min 3 worst samples
        val fewBad = listOf(0.2, 0.8, 0.3, 1.4, 0.9, 0.4)
        assertEquals(listOf(3, 4, 1), CalibrationGuideGeometry.selectWorstSampleIndicesForRetake(fewBad))

        // Case 2: Exactly 4 samples >= 1.0 px -> returns those 4 in descending error order
        val fourBad = listOf(0.3, 1.2, 0.4, 2.1, 1.5, 0.2, 1.05)
        assertEquals(listOf(3, 4, 1, 6), CalibrationGuideGeometry.selectWorstSampleIndicesForRetake(fourBad))

        // Case 3: 8 samples >= 1.0 px -> clamped down to max 6 worst samples
        val manyBad = listOf(1.1, 1.9, 1.2, 2.5, 1.8, 1.3, 2.2, 1.7, 0.4)
        assertEquals(listOf(3, 6, 1, 4, 7, 5), CalibrationGuideGeometry.selectWorstSampleIndicesForRetake(manyBad))

        // Case 4: Fewer than minCount total samples -> returns all without out-of-bounds
        val tiny = listOf(0.5, 1.3)
        assertEquals(listOf(1, 0), CalibrationGuideGeometry.selectWorstSampleIndicesForRetake(tiny))
    }

    @Test
    fun evaluateAlignment_detectsStationaryVsMovingBoard() {
        val spec = ChessboardSpec()
        val pose = CalibrationGuideGeometry.defaultGuidePoses().first()
        val target = CalibrationGuideGeometry.projectGuideMesh(pose, spec, 0.75f).outerQuad

        // Stationary (displacement 0.001 < 0.003)
        val tinyShift = target.map { NormPoint(it.x + 0.001f, it.y) }
        val steadyFb = CalibrationGuideGeometry.evaluateAlignment(
            detectedQuadNorm = tinyShift,
            targetQuadNorm = target,
            previousQuadNorm = target
        )
        assertTrue(steadyFb.aligned)
        assertTrue(steadyFb.steady)
        assertTrue(steadyFb.guidanceText.contains("静止"))

        // Moving inside alignment box (displacement 0.015 >= 0.003)
        val movingShift = target.map { NormPoint(it.x + 0.015f, it.y) }
        val movingFb = CalibrationGuideGeometry.evaluateAlignment(
            detectedQuadNorm = movingShift,
            targetQuadNorm = target,
            previousQuadNorm = target
        )
        assertTrue(movingFb.aligned)
        assertFalse(movingFb.steady)
        assertTrue(movingFb.guidanceText.contains("绝对静止"))
    }
}
