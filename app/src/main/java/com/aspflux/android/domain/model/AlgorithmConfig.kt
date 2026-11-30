package com.aspflux.android.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * All tunable vision & calibration parameters, persisted as JSON and editable live
 * in Developer Workbench mode.
 */
@Serializable
data class AlgorithmConfig(
    // --- 4-AprilTag Calibration ---
    val tagFamily: AprilTagFamily = AprilTagFamily.APRILTAG_16h5,
    val tagSizeMm: Double = 30.0,
    /**
     * Physical coordinates (mm) of the 4 reference AprilTag centers.
     * They do NOT need to be at the outer corners of the frame; spears may protrude
     * outside the quadrilateral formed by these 4 tags.
     */
    val referenceTags: List<TagWorldConfig> = defaultReferenceTags(),
    /** Optional 4-side + 2-diagonal ruler measurements (mm) used to solve [referenceTags]. */
    val quadDistances: QuadDistanceConfig? = null,
    /** Persisted locked homography used as fallback when tags are occluded during measurement. */
    val lockedExtrinsics: LockedExtrinsics? = null,
    /** Extra radius (mm) masked out around each detected AprilTag to prevent false spear blobs. */
    val tagMaskMarginMm: Double = 6.0,

    // --- HSV + LAB Green Effective Region Segmentation ---
    // OpenCV HSV ranges: H in [0, 179], S in [0, 255], V in [0, 255]
    val greenHMin: Int = 25,
    val greenHMax: Int = 90,
    val greenSMin: Int = 35,
    val greenSMax: Int = 255,
    val greenVMin: Int = 30,
    val greenVMax: Int = 255,
    // OpenCV CIE LAB a* channel: 128 is neutral, < 128 is green, > 128 is magenta/red.
    // Using a* <= greenLabAMax cleanly separates fresh green stem from pale/woody base.
    val enableLabGreenFilter: Boolean = true,
    val greenLabAMax: Int = 122,

    // --- Morphology & Connected Component Filtering ---
    val morphCloseKernel: Int = 7,
    val morphOpenKernel: Int = 5,
    val minSpearAreaMm2: Double = 150.0,
    val maxSpearAreaMm2: Double = 15000.0,
    val minSpearLengthMm: Double = 30.0,

    // --- Diameter Sampling Configuration ---
    val diameterMode: DiameterMeasureMode = DiameterMeasureMode.DISTANCE_FROM_CUT_MM,
    /** Used when diameterMode == DISTANCE_FROM_TIP_MM or DISTANCE_FROM_CUT_MM. */
    val diameterOffsetMm: Double = 15.0,
    /** Used when diameterMode == RATIO_ALONG_EFFECTIVE (0.0 = tip, 1.0 = cut boundary). */
    val diameterRatio: Double = 0.75,

    // --- Rectified Visualization Scale (Developer Debug View) ---
    val rectifiedPixelsPerMm: Double = 3.0,

    // --- Camera Intrinsics & Lens Undistortion ---
    val enableUndistortion: Boolean = false,
    val cameraIntrinsics: CameraIntrinsics? = null
) {
    fun toJson(): String = jsonFormat.encodeToString(this)

    companion object {
        val jsonFormat: Json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun defaultReferenceTags(): List<TagWorldConfig> = listOf(
            TagWorldConfig(tagId = 0, centerXMm = 0.0, centerYMm = 0.0),
            TagWorldConfig(tagId = 1, centerXMm = 200.0, centerYMm = 0.0),
            TagWorldConfig(tagId = 2, centerXMm = 200.0, centerYMm = 150.0),
            TagWorldConfig(tagId = 3, centerXMm = 0.0, centerYMm = 150.0)
        )

        fun fromJson(raw: String): AlgorithmConfig = jsonFormat.decodeFromString(raw)
    }
}
