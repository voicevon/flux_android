package com.aspflux.android.ui.components

import android.annotation.SuppressLint
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.util.Range
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.ExtendableBuilder
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

enum class ShutterCapOption(val label: String, val maxExposureNs: Long?) {
    AUTO("自动快门", null),
    SHUTTER_1_250("1/250s", 4_000_000L),
    SHUTTER_1_500("1/500s", 2_000_000L),
    SHUTTER_1_1000("1/1000s", 1_000_000L);

    fun next(): ShutterCapOption {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }
}

data class CameraOpticsTelemetry(
    val focusLocked: Boolean = false,
    val lockedFocusDiopters: Float? = null,
    val shutterCap: ShutterCapOption = ShutterCapOption.AUTO,
    val appliedShutterNs: Long? = null,
    val appliedIso: Int? = null,
    val manualSensorSupported: Boolean = true,
    val currentExposureNs: Long? = null,
    val currentIso: Int? = null
) {
    fun formatSummary(): String {
        val afPart = if (focusLocked) {
            val d = lockedFocusDiopters?.let { "${"%.2f".format(it)}D" } ?: "已锁"
            "AF锁($d)"
        } else {
            "AF自动"
        }
        val expNs = appliedShutterNs ?: currentExposureNs
        val shutterPart = if (expNs != null && expNs > 0L) {
            val denom = (1_000_000_000.0 / expNs).roundToInt().coerceAtLeast(1)
            "1/${denom}s"
        } else {
            shutterCap.label
        }
        val isoVal = appliedIso ?: currentIso
        val isoPart = isoVal?.let { "ISO $it" } ?: ""
        return listOf(afPart, shutterPart, isoPart).filter { it.isNotBlank() }.joinToString(" · ")
    }
}

/**
 * Manages Camera2 focus-distance lock, short-shutter anti-blur cap, and steady 30fps framing
 * for conveyor-belt continuous-stream capture.
 */
class ConveyorCameraController {

    @Volatile
    private var lastFocusDistance: Float? = null

    @Volatile
    private var lastExposureTimeNs: Long? = null

    @Volatile
    private var lastIso: Int? = null

    private var lockedFocusDistance: Float? = null

    private val _telemetry = MutableStateFlow(CameraOpticsTelemetry())
    val telemetry: StateFlow<CameraOpticsTelemetry> = _telemetry.asStateFlow()

    private val sessionCaptureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            val focusDist = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
            val expNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
            if (focusDist != null && focusDist.isFinite()) {
                lastFocusDistance = focusDist
            }
            if (expNs != null && expNs > 0L) {
                lastExposureTimeNs = expNs
            }
            if (iso != null && iso > 0) {
                lastIso = iso
            }
            val prev = _telemetry.value
            if (prev.currentExposureNs != lastExposureTimeNs || prev.currentIso != lastIso) {
                _telemetry.value = prev.copy(
                    currentExposureNs = lastExposureTimeNs,
                    currentIso = lastIso
                )
            }
        }
    }

    /**
     * Attaches the capture-result observer and requests a steady 30fps target range on the builder.
     */
    @SuppressLint("UnsafeOptInUsageError")
    @OptIn(ExperimentalCamera2Interop::class)
    fun <T> attachToBuilder(builder: ExtendableBuilder<T>) {
        val ext = Camera2Interop.Extender(builder)
        ext.setSessionCaptureCallback(sessionCaptureCallback)
        ext.setCaptureRequestOption(
            CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
            Range(30, 30)
        )
    }

    /**
     * Applies or releases focus lock and short-shutter cap on the bound CameraX [Camera].
     */
    @SuppressLint("UnsafeOptInUsageError")
    @OptIn(ExperimentalCamera2Interop::class)
    fun applyControls(
        camera: Camera,
        lockFocus: Boolean,
        shutterCap: ShutterCapOption
    ) {
        val c2Info = runCatching { Camera2CameraInfo.from(camera.cameraInfo) }.getOrNull()
        val c2Control = runCatching { Camera2CameraControl.from(camera.cameraControl) }.getOrNull()
            ?: return

        val caps = c2Info?.getCameraCharacteristic(
            CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES
        ) ?: IntArray(0)
        val manualSensorSupported = caps.contains(
            CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR
        )
        val minFocusDist = c2Info?.getCameraCharacteristic(
            CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE
        ) ?: 0f
        val manualFocusSupported = minFocusDist > 0f

        val optionsBuilder = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            )
            .setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                Range(30, 30)
            )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            optionsBuilder.setCaptureRequestOption(CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f)
        }

        // --- Focus Lock ---
        var appliedFocusDist: Float? = null
        if (lockFocus) {
            val targetDist = lockedFocusDistance ?: lastFocusDistance
            if (manualFocusSupported && targetDist != null) {
                lockedFocusDistance = targetDist
                appliedFocusDist = targetDist
                optionsBuilder
                    .setCaptureRequestOption(
                        CaptureRequest.CONTROL_AF_MODE,
                        CaptureRequest.CONTROL_AF_MODE_OFF
                    )
                    .setCaptureRequestOption(
                        CaptureRequest.LENS_FOCUS_DISTANCE,
                        targetDist.coerceIn(0f, minFocusDist)
                    )
            } else {
                // Fallback for devices without manual focus distance: lock center AF without auto-cancel
                val point = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f)
                val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF)
                    .disableAutoCancel()
                    .build()
                runCatching { camera.cameraControl.startFocusAndMetering(action) }
            }
        } else {
            lockedFocusDistance = null
            runCatching { camera.cameraControl.cancelFocusAndMetering() }
            optionsBuilder.setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
        }

        // --- Shutter Speed Cap (Anti-Motion-Blur) ---
        var appliedExpNs: Long? = null
        var appliedIso: Int? = null
        val requestedMaxNs = shutterCap.maxExposureNs
        if (requestedMaxNs != null && manualSensorSupported) {
            val expRange = c2Info?.getCameraCharacteristic(
                CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE
            )
            val isoRange = c2Info?.getCameraCharacteristic(
                CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE
            )
            val clampedExpNs = if (expRange != null) {
                requestedMaxNs.coerceIn(expRange.lower, expRange.upper)
            } else {
                requestedMaxNs
            }
            val refExpNs = lastExposureTimeNs ?: 16_666_666L
            val refIso = lastIso ?: 200
            val rawIso = ((refIso.toDouble() * refExpNs.toDouble()) / clampedExpNs.toDouble())
                .roundToInt()
                .coerceAtLeast(100)
            val clampedIso = if (isoRange != null) {
                rawIso.coerceIn(isoRange.lower, isoRange.upper)
            } else {
                rawIso.coerceIn(100, 3200)
            }
            appliedExpNs = clampedExpNs
            appliedIso = clampedIso
            optionsBuilder
                .setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_MODE,
                    CaptureRequest.CONTROL_AE_MODE_OFF
                )
                .setCaptureRequestOption(
                    CaptureRequest.SENSOR_EXPOSURE_TIME,
                    clampedExpNs
                )
                .setCaptureRequestOption(
                    CaptureRequest.SENSOR_SENSITIVITY,
                    clampedIso
                )
        } else {
            optionsBuilder.setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_MODE,
                CaptureRequest.CONTROL_AE_MODE_ON
            )
        }

        runCatching {
            c2Control.setCaptureRequestOptions(optionsBuilder.build())
        }

        _telemetry.value = _telemetry.value.copy(
            focusLocked = lockFocus,
            lockedFocusDiopters = appliedFocusDist,
            shutterCap = shutterCap,
            appliedShutterNs = appliedExpNs,
            appliedIso = appliedIso,
            manualSensorSupported = manualSensorSupported
        )
    }
}
