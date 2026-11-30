package com.aspflux.android.domain.model

import android.graphics.Bitmap
import kotlinx.serialization.Serializable

@Serializable
data class DetectedTag(
    val tagId: Int,
    val centerPx: Point2D,
    val cornersPx: List<Point2D>
)

@Serializable
data class CalibrationSummary(
    val isCalibrated: Boolean,
    val detectedTagCount: Int,
    val matchedTagIds: List<Int>,
    val reprojectionErrorMm: Double,
    val message: String,
    val source: ExtrinsicsSource = ExtrinsicsSource.NONE,
    val tagEdgeScaleErrorMm: Double? = null,
    val measuredTagEdgeMeanMm: Double? = null
)

@Serializable
data class SpearMeasurement(
    val id: Int,
    val effectiveLengthMm: Double,
    val diameterMm: Double,
    val tipPointMm: Point2D,
    val cutBoundaryPointMm: Point2D,
    val diameterSamplePointMm: Point2D,
    val tipPointPx: Point2D,
    val cutBoundaryPointPx: Point2D,
    val diameterLineStartPx: Point2D,
    val diameterLineEndPx: Point2D,
    val centerlinePx: List<Point2D>,
    val areaMm2: Double
)

enum class DebugStage(val label: String) {
    ORIGINAL("原图"),
    APRILTAG_DETECTED("AprilTag检测"),
    RECTIFIED_METRIC("透视俯视图"),
    GREEN_MASK("绿色有效掩码"),
    CONTOUR_SKELETON("骨架与测量"),
    FINAL_OVERLAY("最终叠加")
}

data class ExtrinsicsPreviewResult(
    val imageWidth: Int,
    val imageHeight: Int,
    val calibration: CalibrationSummary,
    val detectedTags: List<DetectedTag>,
    val visualDistances: VisualQuadDistanceEstimate? = null
)

@Serializable
data class StageTimingsMs(
    val aprilTagMs: Long = 0,
    val segmentationMs: Long = 0,
    val geometryMs: Long = 0,
    val renderDebugMs: Long = 0
) {
    val totalMs: Long get() = aprilTagMs + segmentationMs + geometryMs + renderDebugMs
}

data class PipelineResult(
    val imageWidth: Int,
    val imageHeight: Int,
    val calibration: CalibrationSummary,
    val detectedTags: List<DetectedTag>,
    val spears: List<SpearMeasurement>,
    val timings: StageTimingsMs,
    val debugBitmaps: Map<DebugStage, Bitmap> = emptyMap(),
    val timestampMs: Long = System.currentTimeMillis()
)

@Serializable
data class SampleExportMetadata(
    val timestampMs: Long,
    val imageFileName: String,
    val calibration: CalibrationSummary,
    val spears: List<SpearMeasurement>,
    val timings: StageTimingsMs,
    val config: AlgorithmConfig
)
