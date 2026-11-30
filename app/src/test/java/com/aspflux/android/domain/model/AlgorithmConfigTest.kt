package com.aspflux.android.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class AlgorithmConfigTest {

    @Test
    fun `algorithm config json round trip preserves all fields`() {
        val original = AlgorithmConfig(
            tagFamily = AprilTagFamily.APRILTAG_25h9,
            tagSizeMm = 28.5,
            referenceTags = listOf(
                TagWorldConfig(10, 0.0, 0.0),
                TagWorldConfig(11, 180.0, 5.0),
                TagWorldConfig(12, 175.0, 140.0),
                TagWorldConfig(13, -5.0, 135.0)
            ),
            quadDistances = QuadDistanceConfig(
                side01Mm = 180.1,
                side12Mm = 135.2,
                side23Mm = 180.1,
                side30Mm = 135.1,
                diag02Mm = 224.1,
                diag13Mm = 226.4
            ),
            lockedExtrinsics = LockedExtrinsics(
                homographyMatrix = listOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0),
                imageWidth = 1920,
                imageHeight = 1080,
                undistorted = true,
                tagEdgeScaleErrorMm = 0.24,
                measuredTagEdgeMeanMm = 28.55,
                sampleFrames = 10,
                calibratedAtMs = 1700000000000L
            ),
            greenHMin = 30,
            greenHMax = 85,
            greenLabAMax = 118,
            diameterMode = DiameterMeasureMode.DISTANCE_FROM_TIP_MM,
            diameterOffsetMm = 140.0
        )

        val json = original.toJson()
        val restored = AlgorithmConfig.fromJson(json)
        assertEquals(original, restored)
    }
}
