package com.aspflux.android.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ChessboardSpec(
    val innerCols: Int = 9,
    val innerRows: Int = 6,
    val squareSizeMm: Double = 25.0
) {
    val squaresX: Int get() = innerCols + 1
    val squaresY: Int get() = innerRows + 1
    val cornerCount: Int get() = innerCols * innerRows
    val boardAspectRatio: Float get() = squaresX.toFloat() / squaresY.toFloat()
}

@Serializable
data class CameraIntrinsics(
    val imageWidth: Int,
    val imageHeight: Int,
    val fx: Double,
    val fy: Double,
    val cx: Double,
    val cy: Double,
    val k1: Double,
    val k2: Double,
    val p1: Double,
    val p2: Double,
    val k3: Double,
    val rmsReprojectionErrorPx: Double,
    val sampleCount: Int,
    val boardInnerCols: Int = 9,
    val boardInnerRows: Int = 6,
    val squareSizeMm: Double = 25.0,
    val calibratedAtEpochMs: Long = 0L
) {
    fun toJson(): String = jsonFormat.encodeToString(this)

    companion object {
        val jsonFormat: Json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun fromJson(raw: String): CameraIntrinsics = jsonFormat.decodeFromString(raw)
    }
}

/**
 * Defines a single guided capture pose on the camera preview screen.
 * Coordinates are normalized to [0, 1] in preview viewport space.
 *
 * Angles (degrees):
 * - pitchDeg > 0: top edge tilts away from camera (trapezoid narrows at top)
 * - yawDeg > 0: right edge tilts away from camera (trapezoid narrows at right)
 * - rollDeg > 0: clockwise in-plane rotation
 */
data class CalibrationGuidePose(
    val index: Int,
    val title: String,
    val instruction: String,
    val tiltHint: String,
    val centerXNorm: Float,
    val centerYNorm: Float,
    val scale: Float,
    val pitchDeg: Float,
    val yawDeg: Float,
    val rollDeg: Float
)

data class NormPoint(
    val x: Float,
    val y: Float
)

data class ProjectedGuideMesh(
    /** 4 outer corners in normalized viewport coordinates: [TL, TR, BR, BL]. */
    val outerQuad: List<NormPoint>,
    /** Relative camera-space depth of each outer corner (smaller z = closer to camera). */
    val cornerDepths: List<Float>,
    /** Internal grid line segments (start, end) to visually convey 3D perspective tilt. */
    val gridLines: List<Pair<NormPoint, NormPoint>>
)

data class PoseAlignmentFeedback(
    val detected: Boolean,
    val aligned: Boolean,
    val steady: Boolean = false,
    val motionNorm: Float = 1f,
    val matchScore: Float,
    val guidanceText: String,
    val detectedQuadNorm: List<NormPoint> = emptyList(),
    val detectedCornersNorm: List<NormPoint> = emptyList()
)

data class CalibrationCaptureSample(
    val poseIndex: Int,
    val poseTitle: String,
    val imageWidth: Int,
    val imageHeight: Int,
    val cornersPx: List<Point2D>,
    val reprojectionErrorPx: Double? = null,
    val photoFilePath: String? = null
)

data class CalibrationSolveOutcome(
    val intrinsics: CameraIntrinsics,
    val perSampleErrorsPx: List<Double>
)
