package com.aspflux.android.domain.model

import kotlinx.serialization.Serializable

/**
 * Pure Kotlin 2D point used across pixel and metric (mm) spaces so geometry math
 * can be unit-tested on the JVM without requiring Android or OpenCV native libraries.
 */
@Serializable
data class Point2D(
    val x: Double,
    val y: Double
) {
    fun distanceTo(other: Point2D): Double =
        kotlin.math.hypot(x - other.x, y - other.y)
}

@Serializable
data class Point3D(
    val x: Double,
    val y: Double,
    val z: Double
) {
    fun distanceTo(other: Point3D): Double {
        val dx = x - other.x
        val dy = y - other.y
        val dz = z - other.z
        return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
    }
}

/**
 * Pairwise center-to-center distances (mm) estimated purely from camera intrinsics,
 * known physical tag edge length (e.g. 40 mm), and solvePnP on the 4 detected tags.
 */
data class VisualQuadDistanceEstimate(
    val tagIds: List<Int>,
    val distances: QuadDistanceConfig
)

/**
 * Single edge/diagonal comparison between user-entered distance and visual PnP estimate.
 */
data class QuadDistanceCheckItem(
    val key: String,
    val label: String,
    val inputMm: Double,
    val visualMm: Double,
    val diffMm: Double,
    val relativeError: Double,
    val exceedsThreshold: Boolean
)

/**
 * Aggregate validation result comparing all 5 or 6 user-entered quad distances against
 * visual PnP estimates.
 */
data class QuadDistanceValidationResult(
    val items: List<QuadDistanceCheckItem>,
    val threshold: Double
) {
    val mismatchedItems: List<QuadDistanceCheckItem>
        get() = items.filter { it.exceedsThreshold }
    val hasWarning: Boolean
        get() = mismatchedItems.isNotEmpty()
    val maxRelativeError: Double
        get() = items.maxOfOrNull { it.relativeError } ?: 0.0

    fun findByKey(key: String): QuadDistanceCheckItem? = items.firstOrNull { it.key == key }
}

@Serializable
data class TagWorldConfig(
    val tagId: Int,
    val centerXMm: Double,
    val centerYMm: Double
)

/**
 * Six ruler-measured center-to-center distances (mm) between 4 clockwise-ordered tags
 * (P0=TL, P1=TR, P2=BR, P3=BL). Measuring both diagonals provides 1 redundant degree
 * of freedom for an immediate geometric consistency check.
 */
@Serializable
data class QuadDistanceConfig(
    val side01Mm: Double = 200.0,
    val side12Mm: Double = 150.0,
    val side23Mm: Double = 200.0,
    val side30Mm: Double = 150.0,
    val diag02Mm: Double = 250.0,
    val diag13Mm: Double? = 250.0
)

/**
 * Persisted 3x3 planar homography captured during extrinsics calibration, used as a
 * seamless fallback whenever any AprilTag is occluded or removed during measurement.
 */
@Serializable
data class LockedExtrinsics(
    val homographyMatrix: List<Double>,
    val imageWidth: Int,
    val imageHeight: Int,
    val undistorted: Boolean,
    val tagEdgeScaleErrorMm: Double? = null,
    val measuredTagEdgeMeanMm: Double? = null,
    val sampleFrames: Int = 1,
    val calibratedAtMs: Long = 0L
) {
    fun isCompatibleWith(width: Int, height: Int, undistortedMode: Boolean): Boolean =
        homographyMatrix.size == 9 &&
            imageWidth == width &&
            imageHeight == height &&
            undistorted == undistortedMode
}

@Serializable
enum class ExtrinsicsSource {
    NONE,
    LIVE_TAGS,
    LOCKED_FALLBACK
}

@Serializable
enum class AprilTagFamily(val displayName: String) {
    APRILTAG_36h11("AprilTag 36h11"),
    APRILTAG_25h9("AprilTag 25h9"),
    APRILTAG_16h5("AprilTag 16h5")
}

@Serializable
enum class DiameterMeasureMode(val displayName: String) {
    DISTANCE_FROM_TIP_MM("距笋尖固定距离 (mm)"),
    DISTANCE_FROM_CUT_MM("距绿白交界向上偏移 (mm)"),
    RATIO_ALONG_EFFECTIVE("有效段比例位置 (0~1)")
}
