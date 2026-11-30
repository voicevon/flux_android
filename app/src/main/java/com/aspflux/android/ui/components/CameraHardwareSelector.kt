package com.aspflux.android.ui.components

import android.annotation.SuppressLint
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Build
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExtendableBuilder
import androidx.camera.lifecycle.ProcessCameraProvider
import kotlin.math.abs

data class LockedCameraInfo(
    val cameraId: String,
    val focalLengthMm: Float?,
    val isLogicalMultiCamera: Boolean
) {
    fun formatBadge(): String {
        val focalPart = focalLengthMm?.let { "${"%.2f".format(it)}mm" } ?: "--mm"
        val kind = if (isLogicalMultiCamera) "主摄(1x锁)" else "物理主摄"
        return "$kind ID:$cameraId · $focalPart"
    }
}

/**
 * Selects and locks the rear 1x main camera consistently across all camera screens
 * (intrinsics calibration, extrinsics calibration, user measurement, raw capture),
 * preventing automatic macro/ultrawide/telephoto lens switching and dynamic EIS crop.
 */
object CameraHardwareSelector {

    @OptIn(ExperimentalCamera2Interop::class)
    fun selectRearMainCamera(cameraProvider: ProcessCameraProvider): Pair<CameraSelector, LockedCameraInfo?> {
        val rearInfos = cameraProvider.availableCameraInfos.filter { info ->
            runCatching {
                val c2 = Camera2CameraInfo.from(info)
                c2.getCameraCharacteristic(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            }.getOrDefault(false)
        }

        if (rearInfos.isEmpty()) {
            return CameraSelector.DEFAULT_BACK_CAMERA to null
        }

        data class Candidate(
            val cameraInfo: CameraInfo,
            val cameraId: String,
            val focalMm: Float?,
            val isLogical: Boolean
        )

        val candidates = rearInfos.mapNotNull { info ->
            runCatching {
                val c2 = Camera2CameraInfo.from(info)
                val id = c2.cameraId
                val focals = c2.getCameraCharacteristic(
                    CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
                )
                val focalMm = focals?.firstOrNull()
                val caps = c2.getCameraCharacteristic(
                    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES
                ) ?: IntArray(0)
                val isLogical = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)
                } else {
                    false
                }
                Candidate(info, id, focalMm, isLogical)
            }.getOrNull()
        }

        if (candidates.isEmpty()) {
            return CameraSelector.DEFAULT_BACK_CAMERA to null
        }

        // Standard main rear camera typically has focal length around 3.5..6.8 mm (avoid ultrawide < 2.6mm and tele > 8mm).
        // Prefer standalone physical main lens if exposed; otherwise pick the primary 1x rear camera (usually ID "0").
        val physicalStandard = candidates.filter { !it.isLogical && (it.focalMm == null || it.focalMm in 3.0f..7.5f) }
        val chosen = when {
            physicalStandard.isNotEmpty() -> physicalStandard.minByOrNull {
                abs((it.focalMm ?: 4.8f) - 4.8f) + (if (it.cameraId == "0") -0.5f else 0f)
            }!!
            else -> {
                val standardAny = candidates.filter { it.focalMm == null || it.focalMm in 3.0f..7.5f }
                (standardAny.ifEmpty { candidates }).minByOrNull {
                    abs((it.focalMm ?: 4.8f) - 4.8f) + (if (it.cameraId == "0") -0.5f else 0f)
                }!!
            }
        }

        val selector = CameraSelector.Builder()
            .addCameraFilter { infos ->
                val matched = infos.filter { info ->
                    runCatching { Camera2CameraInfo.from(info).cameraId == chosen.cameraId }.getOrDefault(false)
                }
                matched.ifEmpty { listOf(chosen.cameraInfo) }
            }
            .build()

        val lockedInfo = LockedCameraInfo(
            cameraId = chosen.cameraId,
            focalLengthMm = chosen.focalMm,
            isLogicalMultiCamera = chosen.isLogical
        )
        return selector to lockedInfo
    }

    /**
     * Disables video stabilization (EIS dynamic crop) and locks Camera2 zoom ratio to 1.0x
     * so intrinsics stay invariant across frames.
     */
    @SuppressLint("UnsafeOptInUsageError")
    @OptIn(ExperimentalCamera2Interop::class)
    fun <T> applyIntrinsicLockOptions(builder: ExtendableBuilder<T>) {
        val ext = Camera2Interop.Extender(builder)
        ext.setCaptureRequestOption(
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ext.setCaptureRequestOption(CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f)
        }
    }

    /**
     * Locks zoom ratio to 1.0x after binding to prevent logical camera zoom-based lens switches.
     */
    fun lockPostBindControls(camera: Camera) {
        runCatching {
            camera.cameraControl.setZoomRatio(1.0f)
        }
    }
}
