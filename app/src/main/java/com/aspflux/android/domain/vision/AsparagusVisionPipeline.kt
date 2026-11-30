package com.aspflux.android.domain.vision

import android.graphics.Bitmap
import com.aspflux.android.domain.calibration.CameraIntrinsicsCalibrator
import com.aspflux.android.domain.model.AlgorithmConfig
import com.aspflux.android.domain.model.DebugStage
import com.aspflux.android.domain.model.DetectedTag
import com.aspflux.android.domain.model.ExtrinsicsPreviewResult
import com.aspflux.android.domain.model.PipelineResult
import com.aspflux.android.domain.model.SpearMeasurement
import com.aspflux.android.domain.model.StageTimingsMs
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc

class AsparagusVisionPipeline(
    private val calibrator: AprilTagCalibrator = AprilTagCalibrator(),
    private val segmenter: AsparagusSegmenter = OpenCvColorSegmenter(),
    private val geometryAnalyzer: SpearGeometryAnalyzer = SpearGeometryAnalyzer(),
    private val intrinsicsCalibrator: CameraIntrinsicsCalibrator = CameraIntrinsicsCalibrator()
) {

    fun detectAprilTagsOnly(
        sourceBitmap: Bitmap,
        config: AlgorithmConfig
    ): ExtrinsicsPreviewResult {
        val rgba = Mat()
        Utils.bitmapToMat(sourceBitmap, rgba)
        val rawBgr = Mat()
        Imgproc.cvtColor(rgba, rawBgr, Imgproc.COLOR_RGBA2BGR)
        rgba.release()

        val intrinsics = config.cameraIntrinsics
        val bgr = if (config.enableUndistortion && intrinsics != null) {
            val undistorted = intrinsicsCalibrator.undistortBgrMat(rawBgr, intrinsics)
            rawBgr.release()
            undistorted
        } else {
            rawBgr
        }

        val calibOut = calibrator.calibrate(bgr, config, allowLockedFallback = false)
        val visualDistances = calibrator.estimateVisualQuadDistances(
            detectedTags = calibOut.detectedTags,
            referenceTags = config.referenceTags,
            imageWidth = bgr.cols(),
            imageHeight = bgr.rows(),
            config = config
        )
        bgr.release()

        return ExtrinsicsPreviewResult(
            imageWidth = sourceBitmap.width,
            imageHeight = sourceBitmap.height,
            calibration = calibOut.summary,
            detectedTags = calibOut.detectedTags,
            visualDistances = visualDistances
        )
    }

    fun processBitmap(
        sourceBitmap: Bitmap,
        config: AlgorithmConfig,
        captureDebugStages: Boolean
    ): PipelineResult {
        val rgba = Mat()
        Utils.bitmapToMat(sourceBitmap, rgba)
        val rawBgr = Mat()
        Imgproc.cvtColor(rgba, rawBgr, Imgproc.COLOR_RGBA2BGR)
        rgba.release()

        val intrinsics = config.cameraIntrinsics
        val bgr = if (config.enableUndistortion && intrinsics != null) {
            val undistorted = intrinsicsCalibrator.undistortBgrMat(rawBgr, intrinsics)
            rawBgr.release()
            undistorted
        } else {
            rawBgr
        }

        val t0 = System.nanoTime()
        val calibOut = calibrator.calibrate(bgr, config, allowLockedFallback = true)
        val t1 = System.nanoTime()

        val greenMask = segmenter.segmentGreenEffectiveMask(
            bgrMat = bgr,
            detectedTags = calibOut.detectedTags,
            homography = calibOut.homography,
            config = config
        )
        val t2 = System.nanoTime()

        val spears = if (calibOut.homography != null) {
            geometryAnalyzer.analyzeSpears(greenMask, calibOut.homography, config)
        } else {
            emptyList()
        }
        val t3 = System.nanoTime()

        val debugBitmaps = if (captureDebugStages) {
            renderDebugStages(
                sourceBitmap = sourceBitmap,
                bgr = bgr,
                greenMask = greenMask,
                calibOut = calibOut,
                spears = spears,
                config = config
            )
        } else {
            emptyMap()
        }
        val t4 = System.nanoTime()

        bgr.release()
        greenMask.release()

        val timings = StageTimingsMs(
            aprilTagMs = (t1 - t0) / 1_000_000,
            segmentationMs = (t2 - t1) / 1_000_000,
            geometryMs = (t3 - t2) / 1_000_000,
            renderDebugMs = (t4 - t3) / 1_000_000
        )

        return PipelineResult(
            imageWidth = sourceBitmap.width,
            imageHeight = sourceBitmap.height,
            calibration = calibOut.summary,
            detectedTags = calibOut.detectedTags,
            spears = spears,
            timings = timings,
            debugBitmaps = debugBitmaps
        )
    }

    private fun renderDebugStages(
        sourceBitmap: Bitmap,
        bgr: Mat,
        greenMask: Mat,
        calibOut: CalibrationOutput,
        spears: List<SpearMeasurement>,
        config: AlgorithmConfig
    ): Map<DebugStage, Bitmap> {
        val out = LinkedHashMap<DebugStage, Bitmap>()
        out[DebugStage.ORIGINAL] = sourceBitmap

        // 1. AprilTag detected overlay
        val tagVis = bgr.clone()
        drawTagsOnMat(tagVis, calibOut.detectedTags, calibOut.summary.matchedTagIds.toSet())
        out[DebugStage.APRILTAG_DETECTED] = bgrMatToBitmap(tagVis)
        tagVis.release()

        // 2. Rectified metric full-frame preview (no inner-quad cropping)
        if (calibOut.homography != null) {
            val warped = calibrator.warpFullFrameToMetricPreview(bgr, calibOut.homography, config)
            out[DebugStage.RECTIFIED_METRIC] = bgrMatToBitmap(warped)
            warped.release()
        }

        // 3. Green effective mask
        val maskBgr = Mat()
        Imgproc.cvtColor(greenMask, maskBgr, Imgproc.COLOR_GRAY2BGR)
        out[DebugStage.GREEN_MASK] = bgrMatToBitmap(maskBgr)
        maskBgr.release()

        // 4. Contour + Skeleton + Measurement lines on darkened background
        val skelVis = Mat()
        bgr.convertTo(skelVis, -1, 0.45, 0.0)
        drawSpearsOnMat(skelVis, spears)
        out[DebugStage.CONTOUR_SKELETON] = bgrMatToBitmap(skelVis)
        skelVis.release()

        // 5. Final Overlay
        val finalVis = bgr.clone()
        drawTagsOnMat(finalVis, calibOut.detectedTags, calibOut.summary.matchedTagIds.toSet())
        drawSpearsOnMat(finalVis, spears)
        out[DebugStage.FINAL_OVERLAY] = bgrMatToBitmap(finalVis)
        finalVis.release()

        return out
    }

    private fun drawTagsOnMat(mat: Mat, tags: List<DetectedTag>, matchedIds: Set<Int>) {
        for (tag in tags) {
            val color = if (tag.tagId in matchedIds) Scalar(0.0, 230.0, 118.0) else Scalar(0.0, 165.0, 255.0)
            for (i in tag.cornersPx.indices) {
                val p1 = tag.cornersPx[i]
                val p2 = tag.cornersPx[(i + 1) % tag.cornersPx.size]
                Imgproc.line(mat, Point(p1.x, p1.y), Point(p2.x, p2.y), color, 3)
            }
            Imgproc.putText(
                mat,
                "ID:${tag.tagId}",
                Point(tag.centerPx.x - 18, tag.centerPx.y),
                Imgproc.FONT_HERSHEY_SIMPLEX,
                0.7,
                color,
                2
            )
        }
    }

    private fun drawSpearsOnMat(mat: Mat, spears: List<SpearMeasurement>) {
        for (spear in spears) {
            // Centerline in cyan/green
            for (i in 1 until spear.centerlinePx.size) {
                val a = spear.centerlinePx[i - 1]
                val b = spear.centerlinePx[i]
                Imgproc.line(mat, Point(a.x, a.y), Point(b.x, b.y), Scalar(0.0, 255.0, 128.0), 3)
            }
            // Tip (yellow circle) & Cut boundary (red circle)
            Imgproc.circle(mat, Point(spear.tipPointPx.x, spear.tipPointPx.y), 7, Scalar(0.0, 255.0, 255.0), -1)
            Imgproc.circle(mat, Point(spear.cutBoundaryPointPx.x, spear.cutBoundaryPointPx.y), 7, Scalar(0.0, 60.0, 255.0), -1)
            // Diameter segment (magenta)
            Imgproc.line(
                mat,
                Point(spear.diameterLineStartPx.x, spear.diameterLineStartPx.y),
                Point(spear.diameterLineEndPx.x, spear.diameterLineEndPx.y),
                Scalar(255.0, 64.0, 255.0),
                4
            )
            // Label
            val label = "#${spear.id} L:${"%.1f".format(spear.effectiveLengthMm)} D:${"%.1f".format(spear.diameterMm)}"
            Imgproc.putText(
                mat,
                label,
                Point(spear.tipPointPx.x + 8, (spear.tipPointPx.y - 8).coerceAtLeast(24.0)),
                Imgproc.FONT_HERSHEY_SIMPLEX,
                0.75,
                Scalar(255.0, 255.0, 255.0),
                2
            )
        }
    }

    private fun bgrMatToBitmap(bgr: Mat): Bitmap {
        val rgba = Mat()
        Imgproc.cvtColor(bgr, rgba, Imgproc.COLOR_BGR2RGBA)
        val bmp = Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(rgba, bmp)
        rgba.release()
        return bmp
    }
}
