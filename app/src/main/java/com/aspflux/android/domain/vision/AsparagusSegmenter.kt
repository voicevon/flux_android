package com.aspflux.android.domain.vision

import com.aspflux.android.domain.model.AlgorithmConfig
import com.aspflux.android.domain.model.DetectedTag
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * Pluggable segmentation abstraction.
 * V1 ships with [OpenCvColorSegmenter] (HSV + CIE LAB). Future ONNX / TFLite
 * deep-learning segmenters can implement this interface directly without touching
 * calibration or geometry measurement.
 */
interface AsparagusSegmenter {
    fun segmentGreenEffectiveMask(
        bgrMat: Mat,
        detectedTags: List<DetectedTag>,
        homography: Homography2D?,
        config: AlgorithmConfig
    ): Mat
}

class OpenCvColorSegmenter : AsparagusSegmenter {

    override fun segmentGreenEffectiveMask(
        bgrMat: Mat,
        detectedTags: List<DetectedTag>,
        homography: Homography2D?,
        config: AlgorithmConfig
    ): Mat {
        val hsv = Mat()
        Imgproc.cvtColor(bgrMat, hsv, Imgproc.COLOR_BGR2HSV)

        val hsvMask = Mat()
        Core.inRange(
            hsv,
            Scalar(
                config.greenHMin.toDouble(),
                config.greenSMin.toDouble(),
                config.greenVMin.toDouble()
            ),
            Scalar(
                config.greenHMax.toDouble(),
                config.greenSMax.toDouble(),
                config.greenVMax.toDouble()
            ),
            hsvMask
        )
        hsv.release()

        val combinedMask = if (config.enableLabGreenFilter) {
            val lab = Mat()
            Imgproc.cvtColor(bgrMat, lab, Imgproc.COLOR_BGR2Lab)
            val labMask = Mat()
            // OpenCV Lab: L in [0,255], a* in [0,255] (<128 is green), b* in [0,255]
            Core.inRange(
                lab,
                Scalar(0.0, 0.0, 0.0),
                Scalar(255.0, config.greenLabAMax.toDouble(), 255.0),
                labMask
            )
            val merged = Mat()
            Core.bitwise_and(hsvMask, labMask, merged)
            lab.release()
            labMask.release()
            hsvMask.release()
            merged
        } else {
            hsvMask
        }

        // Mask out detected AprilTag areas (expanded slightly) so tags never pollute foreground blobs
        for (tag in detectedTags) {
            if (tag.cornersPx.size == 4) {
                val cx = tag.centerPx.x
                val cy = tag.centerPx.y
                val expandRatio = 1.25
                val expandedPts = tag.cornersPx.map { c ->
                    Point(cx + (c.x - cx) * expandRatio, cy + (c.y - cy) * expandRatio)
                }
                val poly = MatOfPoint(*expandedPts.toTypedArray())
                Imgproc.fillConvexPoly(combinedMask, poly, Scalar(0.0))
                poly.release()
            }
        }

        // Morphological closing (fill specular highlights) + opening (remove speckles)
        val closeSize = (config.morphCloseKernel.coerceAtLeast(1) or 1).toDouble()
        val openSize = (config.morphOpenKernel.coerceAtLeast(1) or 1).toDouble()

        val closeKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(closeSize, closeSize))
        val openKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(openSize, openSize))

        val cleaned = Mat()
        Imgproc.morphologyEx(combinedMask, cleaned, Imgproc.MORPH_CLOSE, closeKernel)
        Imgproc.morphologyEx(cleaned, cleaned, Imgproc.MORPH_OPEN, openKernel)

        combinedMask.release()
        closeKernel.release()
        openKernel.release()

        return cleaned
    }
}
