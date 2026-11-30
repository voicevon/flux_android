package com.aspflux.android.domain.vision

import com.aspflux.android.domain.model.AlgorithmConfig
import com.aspflux.android.domain.model.AprilTagFamily
import com.aspflux.android.domain.model.CalibrationSummary
import com.aspflux.android.domain.model.DetectedTag
import com.aspflux.android.domain.model.ExtrinsicsSource
import com.aspflux.android.domain.model.Point2D
import com.aspflux.android.domain.model.Point3D
import com.aspflux.android.domain.model.TagWorldConfig
import com.aspflux.android.domain.model.VisualQuadDistanceEstimate
import org.opencv.calib3d.Calib3d
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfPoint2f
import org.opencv.core.MatOfPoint3f
import org.opencv.core.Point
import org.opencv.core.Point3
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.ArucoDetector
import org.opencv.objdetect.DetectorParameters
import org.opencv.objdetect.Objdetect

data class CalibrationOutput(
    val summary: CalibrationSummary,
    val detectedTags: List<DetectedTag>,
    val homography: Homography2D?
)

/**
 * Detects 4 reference AprilTags and solves a global pixel-to-mm planar homography.
 * Spears protruding outside the 4-tag quadrilateral remain fully measurable because
 * no inner-quad cropping is applied.
 */
class AprilTagCalibrator {

    fun calibrate(
        bgrMat: Mat,
        config: AlgorithmConfig,
        allowLockedFallback: Boolean = false
    ): CalibrationOutput {
        val gray = Mat()
        Imgproc.cvtColor(bgrMat, gray, Imgproc.COLOR_BGR2GRAY)

        val dictionary = Objdetect.getPredefinedDictionary(mapDictionaryId(config.tagFamily))
        val params = DetectorParameters().apply {
            // Tuned for 1080p / 4:3 high-res conveyor frames (handles both large close tags and small distant tags)
            set_adaptiveThreshWinSizeMin(5)
            set_adaptiveThreshWinSizeMax(55)
            set_adaptiveThreshWinSizeStep(10)
            set_minMarkerPerimeterRate(0.02)
            set_cornerRefinementMethod(Objdetect.CORNER_REFINE_SUBPIX)
        }
        val detector = ArucoDetector(dictionary, params)

        val cornersList = ArrayList<Mat>()
        val idsMat = Mat()
        detector.detectMarkers(gray, cornersList, idsMat)
        gray.release()

        val detectedTags = mutableListOf<DetectedTag>()
        if (!idsMat.empty() && idsMat.rows() > 0) {
            for (i in 0 until idsMat.rows()) {
                val id = idsMat.get(i, 0)[0].toInt()
                val cMat = cornersList[i]
                val pts = (0 until 4).map { idx ->
                    val xy = cMat.get(0, idx)
                    Point2D(xy[0], xy[1])
                }
                val cx = pts.map { it.x }.average()
                val cy = pts.map { it.y }.average()
                detectedTags.add(
                    DetectedTag(
                        tagId = id,
                        centerPx = Point2D(cx, cy),
                        cornersPx = pts
                    )
                )
            }
        }
        idsMat.release()
        cornersList.forEach { it.release() }

        val refMap = config.referenceTags.associateBy { it.tagId }
        val matchedPairs = detectedTags.mapNotNull { tag ->
            val world = refMap[tag.tagId] ?: return@mapNotNull null
            tag to Point2D(world.centerXMm, world.centerYMm)
        }

        val isUndistorted = config.enableUndistortion && config.cameraIntrinsics != null

        fun tryLockedFallback(baseFailureMsg: String): CalibrationOutput {
            val locked = config.lockedExtrinsics
            if (allowLockedFallback && locked != null) {
                if (locked.isCompatibleWith(bgrMat.cols(), bgrMat.rows(), isUndistorted)) {
                    val lockedH = Homography2D(locked.homographyMatrix.toDoubleArray())
                    val scaleHint = locked.tagEdgeScaleErrorMm?.let {
                        " · 自检±${"%.2f".format(it)}mm"
                    } ?: ""
                    return CalibrationOutput(
                        summary = CalibrationSummary(
                            isCalibrated = true,
                            detectedTagCount = detectedTags.size,
                            matchedTagIds = matchedPairs.map { it.first.tagId }.sorted(),
                            reprojectionErrorMm = locked.tagEdgeScaleErrorMm ?: 0.0,
                            message = "锁定外参·遮挡兜底 (可见 ${matchedPairs.size}/4 Tag$scaleHint)",
                            source = ExtrinsicsSource.LOCKED_FALLBACK,
                            tagEdgeScaleErrorMm = locked.tagEdgeScaleErrorMm,
                            measuredTagEdgeMeanMm = locked.measuredTagEdgeMeanMm
                        ),
                        detectedTags = detectedTags,
                        homography = lockedH
                    )
                } else {
                    return CalibrationOutput(
                        summary = CalibrationSummary(
                            isCalibrated = false,
                            detectedTagCount = detectedTags.size,
                            matchedTagIds = matchedPairs.map { it.first.tagId }.sorted(),
                            reprojectionErrorMm = Double.NaN,
                            message = "$baseFailureMsg (锁定外参分辨率/去畸变不匹配)",
                            source = ExtrinsicsSource.NONE
                        ),
                        detectedTags = detectedTags,
                        homography = null
                    )
                }
            }
            return CalibrationOutput(
                summary = CalibrationSummary(
                    isCalibrated = false,
                    detectedTagCount = detectedTags.size,
                    matchedTagIds = matchedPairs.map { it.first.tagId }.sorted(),
                    reprojectionErrorMm = Double.NaN,
                    message = baseFailureMsg,
                    source = ExtrinsicsSource.NONE
                ),
                detectedTags = detectedTags,
                homography = null
            )
        }

        if (matchedPairs.size < 4) {
            val matchedIdSet = matchedPairs.map { it.first.tagId }.toSet()
            val unmatchedIds = detectedTags
                .map { it.tagId }
                .filter { it !in matchedIdSet }
                .distinct()
                .sorted()
            val extraHint = if (unmatchedIds.isNotEmpty()) {
                " (检出非目标ID: ${unmatchedIds.joinToString(",")})"
            } else {
                ""
            }
            return tryLockedFallback("仅检测到 ${matchedPairs.size}/4 个目标 AprilTag$extraHint")
        }

        val srcPts = matchedPairs.map { Point(it.first.centerPx.x, it.first.centerPx.y) }
        val dstPts = matchedPairs.map { Point(it.second.x, it.second.y) }
        val srcMat = MatOfPoint2f(*srcPts.toTypedArray())
        val dstMat = MatOfPoint2f(*dstPts.toTypedArray())

        val hMat = Calib3d.findHomography(srcMat, dstMat, 0)
        srcMat.release()
        dstMat.release()

        if (hMat.empty()) {
            hMat.release()
            return tryLockedFallback("单应性矩阵求解失败（Tag可能共线）")
        }

        val hArray = DoubleArray(9)
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                hArray[r * 3 + c] = hMat.get(r, c)[0]
            }
        }
        hMat.release()

        val homography = Homography2D(hArray)
        val reprojErr = MetricGeometryMath.computeReprojectionErrorMm(
            pixelPoints = matchedPairs.map { it.first.centerPx },
            worldPointsMm = matchedPairs.map { it.second },
            homography = homography
        )
        val scaleCheck = MetricGeometryMath.evaluateTagEdgeScale(
            tags = matchedPairs.map { it.first },
            homography = homography,
            expectedTagSizeMm = config.tagSizeMm
        )
        val msg = if (scaleCheck != null) {
            "实时外参 (Tag边长 ${"%.1f".format(scaleCheck.meanEdgeMm)}mm, 偏差 ±${"%.2f".format(scaleCheck.rmsErrorMm)}mm)"
        } else {
            "实时外参 (误差 ${"%.2f".format(reprojErr)} mm)"
        }

        return CalibrationOutput(
            summary = CalibrationSummary(
                isCalibrated = true,
                detectedTagCount = detectedTags.size,
                matchedTagIds = matchedPairs.map { it.first.tagId }.sorted(),
                reprojectionErrorMm = reprojErr,
                message = msg,
                source = ExtrinsicsSource.LIVE_TAGS,
                tagEdgeScaleErrorMm = scaleCheck?.rmsErrorMm,
                measuredTagEdgeMeanMm = scaleCheck?.meanEdgeMm
            ),
            detectedTags = detectedTags,
            homography = homography
        )
    }

    /**
     * Generates a full-frame bird's-eye rectified image covering the entire source image
     * (never cropped to the inner 4-tag quadrilateral) for Developer Mode inspection.
     */
    fun warpFullFrameToMetricPreview(
        bgrMat: Mat,
        homography: Homography2D,
        config: AlgorithmConfig
    ): Mat {
        val w = bgrMat.cols().toDouble()
        val h = bgrMat.rows().toDouble()
        val cornersMm = listOf(
            homography.project(Point2D(0.0, 0.0)),
            homography.project(Point2D(w, 0.0)),
            homography.project(Point2D(w, h)),
            homography.project(Point2D(0.0, h))
        )
        val minX = cornersMm.minOf { it.x }
        val maxX = cornersMm.maxOf { it.x }
        val minY = cornersMm.minOf { it.y }
        val maxY = cornersMm.maxOf { it.y }

        val spanX = (maxX - minX).coerceAtLeast(10.0)
        val spanY = (maxY - minY).coerceAtLeast(10.0)
        // Clamp output preview dimension to max 1280px to avoid OOM on extreme tilt angles
        val maxDim = 1280.0
        val rawScale = config.rectifiedPixelsPerMm.coerceIn(0.5, 8.0)
        val scale = minOf(rawScale, maxDim / maxOf(spanX, spanY))

        val outW = (spanX * scale).toInt().coerceIn(64, 1280)
        val outH = (spanY * scale).toInt().coerceIn(64, 1280)

        // Compose T * H where T maps mm -> preview pixel: x' = (x - minX) * scale
        val hm = homography.m
        val th = Mat(3, 3, CvType.CV_64FC1)
        val t00 = scale; val t02 = -minX * scale
        val t11 = scale; val t12 = -minY * scale

        th.put(
            0, 0,
            t00 * hm[0] + t02 * hm[6], t00 * hm[1] + t02 * hm[7], t00 * hm[2] + t02 * hm[8],
            t11 * hm[3] + t12 * hm[6], t11 * hm[4] + t12 * hm[7], t11 * hm[5] + t12 * hm[8],
            hm[6], hm[7], hm[8]
        )

        val warped = Mat()
        Imgproc.warpPerspective(bgrMat, warped, th, Size(outW.toDouble(), outH.toDouble()))
        th.release()
        return warped
    }

    /**
     * Uses calibrated camera intrinsics and the known physical AprilTag edge length
     * ([AlgorithmConfig.tagSizeMm]) to independently estimate each tag's 3D pose via
     * [Calib3d.SOLVEPNP_IPPE_SQUARE], projects all 4 centers onto their common plane,
     * and returns the 6 pairwise center-to-center distances (mm) in [referenceTags] order.
     */
    fun estimateVisualQuadDistances(
        detectedTags: List<DetectedTag>,
        referenceTags: List<TagWorldConfig>,
        imageWidth: Int,
        imageHeight: Int,
        config: AlgorithmConfig
    ): VisualQuadDistanceEstimate? {
        val intrinsics = config.cameraIntrinsics ?: return null
        val tagSizeMm = config.tagSizeMm
        if (!tagSizeMm.isFinite() || tagSizeMm <= 1e-3) return null
        if (referenceTags.size < 4 || imageWidth <= 0 || imageHeight <= 0) return null

        val detectedById = detectedTags.associateBy { it.tagId }
        val orderedRefs = referenceTags.take(4)
        val orderedDetected = orderedRefs.map { ref ->
            val tag = detectedById[ref.tagId] ?: return null
            if (tag.cornersPx.size != 4) return null
            tag
        }

        val sx = imageWidth.toDouble() / intrinsics.imageWidth.coerceAtLeast(1)
        val sy = imageHeight.toDouble() / intrinsics.imageHeight.coerceAtLeast(1)

        val cameraMatrix = Mat.eye(3, 3, CvType.CV_64F).apply {
            put(0, 0, intrinsics.fx * sx)
            put(1, 1, intrinsics.fy * sy)
            put(0, 2, intrinsics.cx * sx)
            put(1, 2, intrinsics.cy * sy)
        }
        // If undistortion was already applied before tag detection, distortion coefficients are zero
        val distCoeffs = if (config.enableUndistortion) {
            MatOfDouble(0.0, 0.0, 0.0, 0.0, 0.0)
        } else {
            MatOfDouble(intrinsics.k1, intrinsics.k2, intrinsics.p1, intrinsics.p2, intrinsics.k3)
        }

        val half = tagSizeMm * 0.5
        // OpenCV SOLVEPNP_IPPE_SQUARE requires corners ordered: TL, TR, BR, BL in tag frame
        val objPts = MatOfPoint3f(
            Point3(-half, half, 0.0),
            Point3(half, half, 0.0),
            Point3(half, -half, 0.0),
            Point3(-half, -half, 0.0)
        )

        val centers3D = ArrayList<Point3D>(4)
        val normals3D = ArrayList<Point3D>(4)

        try {
            for (tag in orderedDetected) {
                val imgPts = MatOfPoint2f(
                    *tag.cornersPx.map { Point(it.x, it.y) }.toTypedArray()
                )
                val rvec = Mat()
                val tvec = Mat()
                val rMat = Mat()
                try {
                    val ok = Calib3d.solvePnP(
                        objPts,
                        imgPts,
                        cameraMatrix,
                        distCoeffs,
                        rvec,
                        tvec,
                        false,
                        Calib3d.SOLVEPNP_IPPE_SQUARE
                    )
                    if (!ok || tvec.empty() || rvec.empty()) return null
                    val tx = tvec.get(0, 0)[0]
                    val ty = tvec.get(1, 0)[0]
                    val tz = tvec.get(2, 0)[0]
                    centers3D.add(Point3D(tx, ty, tz))

                    Calib3d.Rodrigues(rvec, rMat)
                    val nx = rMat.get(0, 2)[0]
                    val ny = rMat.get(1, 2)[0]
                    val nz = rMat.get(2, 2)[0]
                    normals3D.add(Point3D(nx, ny, nz))
                } finally {
                    imgPts.release()
                    rvec.release()
                    tvec.release()
                    rMat.release()
                }
            }
        } finally {
            cameraMatrix.release()
            distCoeffs.release()
            objPts.release()
        }

        val distances = MetricGeometryMath.computePlanarQuadDistancesFrom3DCenters(
            centers3D = centers3D,
            normals3D = normals3D
        ) ?: return null

        return VisualQuadDistanceEstimate(
            tagIds = orderedRefs.map { it.tagId },
            distances = distances
        )
    }

    private fun mapDictionaryId(family: AprilTagFamily): Int = when (family) {
        AprilTagFamily.APRILTAG_36h11 -> Objdetect.DICT_APRILTAG_36h11
        AprilTagFamily.APRILTAG_25h9 -> Objdetect.DICT_APRILTAG_25h9
        AprilTagFamily.APRILTAG_16h5 -> Objdetect.DICT_APRILTAG_16h5
    }
}
