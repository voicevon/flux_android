package com.aspflux.android.domain.calibration

import android.graphics.Bitmap
import com.aspflux.android.domain.model.CalibrationCaptureSample
import com.aspflux.android.domain.model.CalibrationSolveOutcome
import com.aspflux.android.domain.model.CameraIntrinsics
import com.aspflux.android.domain.model.ChessboardSpec
import com.aspflux.android.domain.model.NormPoint
import com.aspflux.android.domain.model.Point2D
import org.opencv.android.Utils
import org.opencv.calib3d.Calib3d
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfPoint2f
import org.opencv.core.MatOfPoint3f
import org.opencv.core.Point
import org.opencv.core.Point3
import org.opencv.core.Size
import org.opencv.core.TermCriteria
import org.opencv.imgproc.Imgproc
import kotlin.math.hypot
import kotlin.math.sqrt

data class PreviewDetectionResult(
    val detected: Boolean,
    /** Outer 4 corners of the inner-corner grid in normalized [0, 1] image coords: [TL, TR, BR, BL]. */
    val outerQuadNorm: List<NormPoint> = emptyList(),
    /** All inner corners in normalized [0, 1] image coords. */
    val cornersNorm: List<NormPoint> = emptyList()
)

class CameraIntrinsicsCalibrator {

    /**
     * Fast chessboard detection for live camera preview guidance.
     * Downscales wide images to ~640px for smooth real-time feedback.
     */
    fun detectForPreview(
        bitmap: Bitmap,
        spec: ChessboardSpec
    ): PreviewDetectionResult {
        val rgba = Mat()
        Utils.bitmapToMat(bitmap, rgba)
        val gray = Mat()
        Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
        rgba.release()

        val maxDim = 640.0
        val scale = if (maxOf(gray.cols(), gray.rows()) > maxDim) {
            maxDim / maxOf(gray.cols(), gray.rows())
        } else {
            1.0
        }

        val workGray = if (scale < 1.0) {
            val resized = Mat()
            Imgproc.resize(gray, resized, Size(gray.cols() * scale, gray.rows() * scale))
            gray.release()
            resized
        } else {
            gray
        }

        val patternSize = Size(spec.innerCols.toDouble(), spec.innerRows.toDouble())
        val corners = MatOfPoint2f()
        val flags = Calib3d.CALIB_CB_ADAPTIVE_THRESH or
            Calib3d.CALIB_CB_NORMALIZE_IMAGE or
            Calib3d.CALIB_CB_FAST_CHECK

        val found = Calib3d.findChessboardCorners(workGray, patternSize, corners, flags)
        val w = workGray.cols().toFloat()
        val h = workGray.rows().toFloat()
        workGray.release()

        if (!found) {
            corners.release()
            return PreviewDetectionResult(detected = false)
        }

        val pts = corners.toArray()
        corners.release()
        if (pts.size != spec.cornerCount) {
            return PreviewDetectionResult(detected = false)
        }

        val normPts = pts.map { p -> NormPoint((p.x / w).toFloat(), (p.y / h).toFloat()) }
        val cols = spec.innerCols
        val rows = spec.innerRows
        // 4 outer corners of the inner-corner grid
        val tl = normPts[0]
        val tr = normPts[cols - 1]
        val br = normPts[rows * cols - 1]
        val bl = normPts[(rows - 1) * cols]

        // Extrapolate outward by ~1 square margin so the detected quad aligns with the outer board edge
        val expandedQuad = expandInnerQuadToOuterBoard(tl, tr, br, bl, spec)

        return PreviewDetectionResult(
            detected = true,
            outerQuadNorm = expandedQuad,
            cornersNorm = normPts
        )
    }

    /**
     * High-accuracy chessboard corner detection with sub-pixel refinement for calibration capture.
     * Detects coarse corners on a downscaled grayscale image (~1000px) for speed, then refines
     * sub-pixel corner locations on the full-resolution grayscale image for full accuracy.
     */
    fun detectForCapture(
        bitmap: Bitmap,
        spec: ChessboardSpec
    ): List<Point2D>? {
        val rgba = Mat()
        Utils.bitmapToMat(bitmap, rgba)
        val gray = Mat()
        Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
        rgba.release()

        val maxDetectDim = 1000.0
        val maxSide = maxOf(gray.cols(), gray.rows()).toDouble()
        val needResize = maxSide > maxDetectDim
        val detectGray = if (needResize) {
            val scale = maxDetectDim / maxSide
            val resized = Mat()
            Imgproc.resize(
                gray,
                resized,
                Size((gray.cols() * scale).coerceAtLeast(1.0), (gray.rows() * scale).coerceAtLeast(1.0))
            )
            resized
        } else {
            gray
        }

        val scaleX = detectGray.cols().toDouble() / gray.cols().coerceAtLeast(1)
        val scaleY = detectGray.rows().toDouble() / gray.rows().coerceAtLeast(1)

        val patternSize = Size(spec.innerCols.toDouble(), spec.innerRows.toDouble())
        val corners = MatOfPoint2f()
        val fastFlags = Calib3d.CALIB_CB_ADAPTIVE_THRESH or
            Calib3d.CALIB_CB_NORMALIZE_IMAGE or
            Calib3d.CALIB_CB_FAST_CHECK
        var found = Calib3d.findChessboardCorners(detectGray, patternSize, corners, fastFlags)
        if (!found) {
            val thoroughFlags = Calib3d.CALIB_CB_ADAPTIVE_THRESH or Calib3d.CALIB_CB_NORMALIZE_IMAGE
            found = Calib3d.findChessboardCorners(detectGray, patternSize, corners, thoroughFlags)
        }
        if (needResize) {
            detectGray.release()
        }

        if (!found) {
            gray.release()
            corners.release()
            return null
        }

        // Map coarse corners back to full-resolution coordinates before sub-pixel refinement
        val invScaleX = 1.0 / scaleX
        val invScaleY = 1.0 / scaleY
        if (needResize) {
            val scaledPts = corners.toArray().map { p -> Point(p.x * invScaleX, p.y * invScaleY) }
            corners.fromList(scaledPts)
        }

        val winRadius = maxOf(11.0, kotlin.math.ceil(maxOf(invScaleX, invScaleY) * 4.0))
        val criteria = TermCriteria(
            TermCriteria.EPS + TermCriteria.MAX_ITER,
            30,
            0.001
        )
        Imgproc.cornerSubPix(gray, corners, Size(winRadius, winRadius), Size(-1.0, -1.0), criteria)
        gray.release()

        val pts = corners.toArray()
        corners.release()
        if (pts.size != spec.cornerCount) return null

        return pts.map { Point2D(it.x, it.y) }
    }

    /**
     * Runs Zhang's camera calibration (OpenCV Calib3d.calibrateCamera) on all captured samples.
     */
    fun solveIntrinsics(
        samples: List<CalibrationCaptureSample>,
        spec: ChessboardSpec
    ): CalibrationSolveOutcome {
        require(samples.size >= 5) { "至少需要 5 组有效标定图才能求解内参（建议 20~30 组）" }
        val imgW = samples.first().imageWidth
        val imgH = samples.first().imageHeight
        require(samples.all { it.imageWidth == imgW && it.imageHeight == imgH }) {
            "所有标定样本必须具有相同的图像分辨率"
        }

        // 3D object points for a planar chessboard (Z = 0)
        val objPtsList = ArrayList<Point3>(spec.cornerCount)
        for (r in 0 until spec.innerRows) {
            for (c in 0 until spec.innerCols) {
                objPtsList.add(Point3(c * spec.squareSizeMm, r * spec.squareSizeMm, 0.0))
            }
        }

        val objectPoints = ArrayList<Mat>(samples.size)
        val imagePoints = ArrayList<Mat>(samples.size)
        for (sample in samples) {
            val objMat = MatOfPoint3f().apply { fromList(objPtsList) }
            val imgMat = MatOfPoint2f().apply {
                fromList(sample.cornersPx.map { Point(it.x, it.y) })
            }
            objectPoints.add(objMat)
            imagePoints.add(imgMat)
        }

        val cameraMatrix = Mat.eye(3, 3, CvType.CV_64F)
        val distCoeffs = Mat.zeros(5, 1, CvType.CV_64F)
        val rvecs = ArrayList<Mat>()
        val tvecs = ArrayList<Mat>()

        val rms = Calib3d.calibrateCamera(
            objectPoints,
            imagePoints,
            Size(imgW.toDouble(), imgH.toDouble()),
            cameraMatrix,
            distCoeffs,
            rvecs,
            tvecs
        )

        // Compute per-view RMS reprojection error
        val distDouble = MatOfDouble(distCoeffs)
        val perSampleErrors = ArrayList<Double>(samples.size)
        for (i in samples.indices) {
            val projected = MatOfPoint2f()
            Calib3d.projectPoints(
                objectPoints[i] as MatOfPoint3f,
                rvecs[i],
                tvecs[i],
                cameraMatrix,
                distDouble,
                projected
            )
            val obs = (imagePoints[i] as MatOfPoint2f).toArray()
            val proj = projected.toArray()
            var sumSq = 0.0
            for (j in obs.indices) {
                val d = hypot(obs[j].x - proj[j].x, obs[j].y - proj[j].y)
                sumSq += d * d
            }
            perSampleErrors.add(sqrt(sumSq / obs.size.coerceAtLeast(1)))
            projected.release()
        }

        val fx = cameraMatrix.get(0, 0)[0]
        val fy = cameraMatrix.get(1, 1)[0]
        val cx = cameraMatrix.get(0, 2)[0]
        val cy = cameraMatrix.get(1, 2)[0]
        val k1 = distCoeffs.get(0, 0)[0]
        val k2 = distCoeffs.get(1, 0)[0]
        val p1 = distCoeffs.get(2, 0)[0]
        val p2 = distCoeffs.get(3, 0)[0]
        val k3 = if (distCoeffs.rows() >= 5) distCoeffs.get(4, 0)[0] else 0.0

        // Clean up OpenCV Mats
        objectPoints.forEach { it.release() }
        imagePoints.forEach { it.release() }
        rvecs.forEach { it.release() }
        tvecs.forEach { it.release() }
        cameraMatrix.release()
        distCoeffs.release()
        distDouble.release()

        val intrinsics = CameraIntrinsics(
            imageWidth = imgW,
            imageHeight = imgH,
            fx = fx,
            fy = fy,
            cx = cx,
            cy = cy,
            k1 = k1,
            k2 = k2,
            p1 = p1,
            p2 = p2,
            k3 = k3,
            rmsReprojectionErrorPx = rms,
            sampleCount = samples.size,
            boardInnerCols = spec.innerCols,
            boardInnerRows = spec.innerRows,
            squareSizeMm = spec.squareSizeMm,
            calibratedAtEpochMs = System.currentTimeMillis()
        )
        return CalibrationSolveOutcome(intrinsics = intrinsics, perSampleErrorsPx = perSampleErrors)
    }

    /**
     * Undistorts a BGR Mat using the stored camera intrinsics.
     * Automatically scales (fx, fy, cx, cy) if the input image resolution differs from calibration.
     */
    fun undistortBgrMat(srcBgr: Mat, intrinsics: CameraIntrinsics): Mat {
        val sx = srcBgr.cols().toDouble() / intrinsics.imageWidth.coerceAtLeast(1)
        val sy = srcBgr.rows().toDouble() / intrinsics.imageHeight.coerceAtLeast(1)

        val cameraMatrix = Mat.eye(3, 3, CvType.CV_64F).apply {
            put(0, 0, intrinsics.fx * sx)
            put(1, 1, intrinsics.fy * sy)
            put(0, 2, intrinsics.cx * sx)
            put(1, 2, intrinsics.cy * sy)
        }
        val distCoeffs = Mat(5, 1, CvType.CV_64F).apply {
            put(0, 0, intrinsics.k1)
            put(1, 0, intrinsics.k2)
            put(2, 0, intrinsics.p1)
            put(3, 0, intrinsics.p2)
            put(4, 0, intrinsics.k3)
        }

        val dst = Mat()
        Calib3d.undistort(srcBgr, dst, cameraMatrix, distCoeffs)
        cameraMatrix.release()
        distCoeffs.release()
        return dst
    }

    private fun expandInnerQuadToOuterBoard(
        tl: NormPoint,
        tr: NormPoint,
        br: NormPoint,
        bl: NormPoint,
        spec: ChessboardSpec
    ): List<NormPoint> {
        // Inner grid spans (innerCols - 1) x (innerRows - 1) squares; outer board adds 1 square on each side
        val exX = 1f / (spec.innerCols - 1).coerceAtLeast(1)
        val exY = 1f / (spec.innerRows - 1).coerceAtLeast(1)

        fun bilinear(u: Float, v: Float): NormPoint {
            val topX = tl.x + (tr.x - tl.x) * u
            val topY = tl.y + (tr.y - tl.y) * u
            val botX = bl.x + (br.x - bl.x) * u
            val botY = bl.y + (br.y - bl.y) * u
            return NormPoint(
                x = topX + (botX - topX) * v,
                y = topY + (botY - topY) * v
            )
        }

        return listOf(
            bilinear(-exX, -exY),
            bilinear(1f + exX, -exY),
            bilinear(1f + exX, 1f + exY),
            bilinear(-exX, 1f + exY)
        )
    }
}
