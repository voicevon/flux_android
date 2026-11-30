package com.aspflux.android.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aspflux.android.data.bluetooth.BluetoothConnectionState
import com.aspflux.android.data.bluetooth.BluetoothSessionManager
import com.aspflux.android.data.bluetooth.BluetoothTransportType
import com.aspflux.android.data.bluetooth.DiscoveredBluetoothDevice
import com.aspflux.android.data.config.AlgorithmConfigRepository
import com.aspflux.android.data.sample.SampleCaptureRepository
import com.aspflux.android.domain.calibration.CalibrationGuideGeometry
import com.aspflux.android.domain.calibration.CameraIntrinsicsCalibrator
import com.aspflux.android.domain.model.AlgorithmConfig
import com.aspflux.android.domain.model.AprilTagFamily
import com.aspflux.android.domain.model.CalibrationCaptureSample
import com.aspflux.android.domain.model.CalibrationGuidePose
import com.aspflux.android.domain.model.CalibrationSolveOutcome
import com.aspflux.android.domain.model.ChessboardSpec
import com.aspflux.android.domain.model.DebugStage
import com.aspflux.android.domain.model.DetectedTag
import com.aspflux.android.domain.model.ExtrinsicsPreviewResult
import com.aspflux.android.domain.model.PipelineResult
import com.aspflux.android.domain.model.PoseAlignmentFeedback
import com.aspflux.android.domain.model.QuadDistanceConfig
import com.aspflux.android.domain.vision.AsparagusVisionPipeline
import com.aspflux.android.domain.vision.MetricGeometryMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class TriggerLatchRequest(
    val seq: Int,
    val receivedElapsedMs: Long,
    val freezeUi: Boolean
)

data class ExtrinsicsLockProgress(
    val isCollecting: Boolean = false,
    val collectedFrames: Int = 0,
    val targetFrames: Int = 10
)

data class ConveyorRunStats(
    val lastSeq: Int,
    val captureLatencyMs: Long,
    val computeMs: Long,
    val spearCount: Int,
    val sentOverBt: Boolean,
    val totalTriggers: Int
)

enum class AppMode(val label: String, val isDeveloperTool: Boolean) {
    USER("用户作业", isDeveloperTool = false),
    RAW_CAPTURE("原始拍照", isDeveloperTool = true),
    INTRINSICS_CALIBRATION("相机内参标定", isDeveloperTool = true),
    EXTRINSICS_CALIBRATION("外参标定 (AprilTag)", isDeveloperTool = true),
    ALGORITHM_TUNING("算法调参 & 过程检验", isDeveloperTool = true),
    CONFIG_MANAGEMENT("配置管理", isDeveloperTool = true)
}

class FluxViewModel(application: Application) : AndroidViewModel(application) {

    private val configRepo = AlgorithmConfigRepository(application)
    private val sampleRepo = SampleCaptureRepository(application)
    private val btManager = BluetoothSessionManager(application)
    private val pipeline = AsparagusVisionPipeline()
    private val intrinsicsCalibrator = CameraIntrinsicsCalibrator()

    val config: StateFlow<AlgorithmConfig> = configRepo.config
    val btState: StateFlow<BluetoothConnectionState> = btManager.connectionState
    val btLogs: StateFlow<List<String>> = btManager.logs

    private val _appMode = MutableStateFlow(AppMode.USER)
    val appMode: StateFlow<AppMode> = _appMode.asStateFlow()

    private var previousAppMode: AppMode = AppMode.USER

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    // --- User Mode State ---
    private val _livePreviewResult = MutableStateFlow<PipelineResult?>(null)
    val livePreviewResult: StateFlow<PipelineResult?> = _livePreviewResult.asStateFlow()

    private val _frozenUserBitmap = MutableStateFlow<Bitmap?>(null)
    val frozenUserBitmap: StateFlow<Bitmap?> = _frozenUserBitmap.asStateFlow()

    private val _frozenUserResult = MutableStateFlow<PipelineResult?>(null)
    val frozenUserResult: StateFlow<PipelineResult?> = _frozenUserResult.asStateFlow()

    private val _pendingTriggerSeq = MutableStateFlow<Int?>(null)
    val pendingTriggerSeq: StateFlow<Int?> = _pendingTriggerSeq.asStateFlow()

    /**
     * When true, incoming BLE TRIGGER commands latch the next high-res ImageAnalysis frame
     * directly on the analyzer thread, run measurement asynchronously, send RESULT over BLE,
     * and keep the live stream running without freezing the screen.
     */
    private val _conveyorAutoMode = MutableStateFlow(true)
    val conveyorAutoMode: StateFlow<Boolean> = _conveyorAutoMode.asStateFlow()

    private val _conveyorStats = MutableStateFlow<ConveyorRunStats?>(null)
    val conveyorStats: StateFlow<ConveyorRunStats?> = _conveyorStats.asStateFlow()

    private val pendingTriggerLatch = AtomicReference<TriggerLatchRequest?>(null)
    private val isProcessingPreview = AtomicBoolean(false)
    private val isProcessingTrigger = AtomicBoolean(false)

    // --- Guided Camera Intrinsics Calibration State ---
    private val _calibSpec = MutableStateFlow(ChessboardSpec())
    val calibSpec: StateFlow<ChessboardSpec> = _calibSpec.asStateFlow()

    private val _calibPoses = MutableStateFlow(CalibrationGuideGeometry.defaultGuidePoses())
    val calibPoses: StateFlow<List<CalibrationGuidePose>> = _calibPoses.asStateFlow()

    private val _calibCurrentPoseIndex = MutableStateFlow(0)
    val calibCurrentPoseIndex: StateFlow<Int> = _calibCurrentPoseIndex.asStateFlow()

    private val _calibSamples = MutableStateFlow<List<CalibrationCaptureSample>>(emptyList())
    val calibSamples: StateFlow<List<CalibrationCaptureSample>> = _calibSamples.asStateFlow()

    private val _calibFeedback = MutableStateFlow(
        PoseAlignmentFeedback(
            detected = false,
            aligned = false,
            matchScore = 0f,
            guidanceText = "请将 9×6 棋盘格置于目标轮廓内"
        )
    )
    val calibFeedback: StateFlow<PoseAlignmentFeedback> = _calibFeedback.asStateFlow()

    private val _calibPreviewSize = MutableStateFlow(0 to 0)
    val calibPreviewSize: StateFlow<Pair<Int, Int>> = _calibPreviewSize.asStateFlow()

    private val _calibCapturing = MutableStateFlow(false)
    val calibCapturing: StateFlow<Boolean> = _calibCapturing.asStateFlow()

    private val _calibSolving = MutableStateFlow(false)
    val calibSolving: StateFlow<Boolean> = _calibSolving.asStateFlow()

    private val _calibSolvedOutcome = MutableStateFlow<CalibrationSolveOutcome?>(null)
    val calibSolvedOutcome: StateFlow<CalibrationSolveOutcome?> = _calibSolvedOutcome.asStateFlow()

    private val _calibPhotoSessionDir = MutableStateFlow<File?>(null)
    val calibPhotoSessionDir: StateFlow<File?> = _calibPhotoSessionDir.asStateFlow()

    /** Indices in [_calibSamples] queued for targeted retake (empty during normal sequential capture). */
    private val _calibRetakeQueue = MutableStateFlow<List<Int>>(emptyList())
    val calibRetakeQueue: StateFlow<List<Int>> = _calibRetakeQueue.asStateFlow()

    private val _calibRetakeTotal = MutableStateFlow(0)
    val calibRetakeTotal: StateFlow<Int> = _calibRetakeTotal.asStateFlow()

    private val calibPhotoIoDispatcher = Dispatchers.IO.limitedParallelism(1)

    val fixedIntrinsicsJsonPath: String
        get() = sampleRepo.getFixedIntrinsicsFile().absolutePath

    private val isProcessingCalibPreview = AtomicBoolean(false)
    @Volatile
    private var lastCalibDetectedQuadNorm: List<com.aspflux.android.domain.model.NormPoint> = emptyList()

    // --- Raw Photo Capture State ---
    private val _rawCaptureCount = MutableStateFlow(0)
    val rawCaptureCount: StateFlow<Int> = _rawCaptureCount.asStateFlow()

    private val _rawCaptureSaving = MutableStateFlow(false)
    val rawCaptureSaving: StateFlow<Boolean> = _rawCaptureSaving.asStateFlow()

    // --- Extrinsics (AprilTag) Live Preview State ---
    private val _extrinsicsPreviewResult = MutableStateFlow<ExtrinsicsPreviewResult?>(null)
    val extrinsicsPreviewResult: StateFlow<ExtrinsicsPreviewResult?> = _extrinsicsPreviewResult.asStateFlow()

    private val _extrinsicsLockProgress = MutableStateFlow(ExtrinsicsLockProgress())
    val extrinsicsLockProgress: StateFlow<ExtrinsicsLockProgress> = _extrinsicsLockProgress.asStateFlow()

    private val extrinsicsLockBufferLock = Any()
    private val extrinsicsLockBuffer = mutableListOf<List<DetectedTag>>()
    private var extrinsicsLockImgW = 0
    private var extrinsicsLockImgH = 0

    private val isProcessingExtrinsicsPreview = AtomicBoolean(false)
    @Volatile
    private var lastVisualDistanceTagSizeMm: Double = Double.NaN

    // --- Developer Workbench State ---
    private val _devImageUris = MutableStateFlow<List<Uri>>(emptyList())
    val devImageUris: StateFlow<List<Uri>> = _devImageUris.asStateFlow()

    private val _devCurrentIndex = MutableStateFlow(0)
    val devCurrentIndex: StateFlow<Int> = _devCurrentIndex.asStateFlow()

    private val _devSourceBitmap = MutableStateFlow<Bitmap?>(null)
    val devSourceBitmap: StateFlow<Bitmap?> = _devSourceBitmap.asStateFlow()

    private val _devResult = MutableStateFlow<PipelineResult?>(null)
    val devResult: StateFlow<PipelineResult?> = _devResult.asStateFlow()

    private val _selectedDebugStage = MutableStateFlow(DebugStage.FINAL_OVERLAY)
    val selectedDebugStage: StateFlow<DebugStage> = _selectedDebugStage.asStateFlow()

    private val _devBusy = MutableStateFlow(false)
    val devBusy: StateFlow<Boolean> = _devBusy.asStateFlow()

    private var devRunJob: Job? = null

    init {
        viewModelScope.launch {
            btManager.incomingTriggers.collect { seq ->
                val req = TriggerLatchRequest(
                    seq = seq,
                    receivedElapsedMs = SystemClock.elapsedRealtime(),
                    freezeUi = !_conveyorAutoMode.value
                )
                pendingTriggerLatch.set(req)
                _pendingTriggerSeq.value = seq
            }
        }
        viewModelScope.launch {
            btManager.statusQueries.collect { seq ->
                val calibrated = _livePreviewResult.value?.calibration?.isCalibrated
                    ?: _frozenUserResult.value?.calibration?.isCalibrated
                    ?: false
                btManager.sendStatus(seq = seq, ready = !isProcessingTrigger.get(), calibrated = calibrated)
            }
        }
    }

    fun switchMode(mode: AppMode) {
        val current = _appMode.value
        if (mode != current) {
            previousAppMode = current
            _appMode.value = mode
        }
    }

    fun exitIntrinsicsCalibration() {
        val target = if (previousAppMode == AppMode.INTRINSICS_CALIBRATION) {
            AppMode.USER
        } else {
            previousAppMode
        }
        _appMode.value = target
    }

    fun consumeToast() {
        _toastMessage.value = null
    }

    fun consumePendingTrigger() {
        _pendingTriggerSeq.value = null
    }

    fun setConveyorAutoMode(enabled: Boolean) {
        _conveyorAutoMode.value = enabled
        if (enabled) {
            resumeUserPreview()
        }
    }

    fun cycleTagFamilyAndSave() {
        val next = when (config.value.tagFamily) {
            AprilTagFamily.APRILTAG_16h5 -> AprilTagFamily.APRILTAG_25h9
            AprilTagFamily.APRILTAG_25h9 -> AprilTagFamily.APRILTAG_36h11
            AprilTagFamily.APRILTAG_36h11 -> AprilTagFamily.APRILTAG_16h5
        }
        configRepo.updateLive { it.copy(tagFamily = next) }
        viewModelScope.launch {
            configRepo.saveCurrent()
            _toastMessage.value = "已切换并保存字典: ${next.displayName}"
        }
    }

    fun requestManualStreamLatch(freezeUi: Boolean) {
        pendingTriggerLatch.set(
            TriggerLatchRequest(
                seq = 0,
                receivedElapsedMs = SystemClock.elapsedRealtime(),
                freezeUi = freezeUi
            )
        )
    }

    /**
     * Called directly from the CameraX ImageAnalysis analyzer thread for minimum latency.
     */
    fun pollPendingTriggerLatch(): TriggerLatchRequest? {
        val req = pendingTriggerLatch.getAndSet(null)
        if (req != null) {
            _pendingTriggerSeq.value = null
        }
        return req
    }

    // --- User Mode Operations ---

    fun onPreviewFrame(bitmap: Bitmap) {
        if (_frozenUserBitmap.value != null) return
        if (isProcessingTrigger.get()) return
        if (!isProcessingPreview.compareAndSet(false, true)) return
        val currentConfig = config.value
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val res = pipeline.processBitmap(
                    sourceBitmap = bitmap,
                    config = currentConfig,
                    captureDebugStages = false
                )
                _livePreviewResult.value = res
            } catch (t: Throwable) {
                Log.w("FluxViewModel", "onPreviewFrame failed", t)
            } finally {
                isProcessingPreview.set(false)
            }
        }
    }

    fun onStreamTriggerFrameCaptured(
        bitmap: Bitmap,
        request: TriggerLatchRequest,
        captureLatencyMs: Long
    ) {
        val currentConfig = config.value
        viewModelScope.launch(Dispatchers.Default) {
            isProcessingTrigger.set(true)
            val t0 = SystemClock.elapsedRealtime()
            try {
                val res = pipeline.processBitmap(
                    sourceBitmap = bitmap,
                    config = currentConfig,
                    captureDebugStages = false
                )
                val computeMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L)
                _livePreviewResult.value = res
                if (request.freezeUi) {
                    _frozenUserBitmap.value = bitmap
                    _frozenUserResult.value = res
                }
                val sent = btState.value is BluetoothConnectionState.Connected
                if (sent) {
                    btManager.sendMeasurementResult(request.seq, res)
                }
                val prevCount = _conveyorStats.value?.totalTriggers ?: 0
                _conveyorStats.value = ConveyorRunStats(
                    lastSeq = request.seq,
                    captureLatencyMs = captureLatencyMs,
                    computeMs = computeMs,
                    spearCount = res.spears.size,
                    sentOverBt = sent,
                    totalTriggers = prevCount + 1
                )
                if (request.freezeUi) {
                    _toastMessage.value = if (sent) {
                        "识别完成（${res.spears.size}根，抓帧 ${captureLatencyMs}ms），已发送至下位机"
                    } else {
                        "识别完成（${res.spears.size}根，抓帧 ${captureLatencyMs}ms）"
                    }
                }
            } catch (t: Throwable) {
                Log.w("FluxViewModel", "onStreamTriggerFrameCaptured failed", t)
            } finally {
                isProcessingTrigger.set(false)
            }
        }
    }

    fun onUserHighResCaptured(bitmap: Bitmap, triggerSeq: Int = 0) {
        onStreamTriggerFrameCaptured(
            bitmap = bitmap,
            request = TriggerLatchRequest(
                seq = triggerSeq,
                receivedElapsedMs = SystemClock.elapsedRealtime(),
                freezeUi = true
            ),
            captureLatencyMs = 0L
        )
    }

    fun resumeUserPreview() {
        _frozenUserBitmap.value = null
        _frozenUserResult.value = null
    }

    fun resendFrozenResult() {
        val res = _frozenUserResult.value ?: return
        if (btState.value is BluetoothConnectionState.Connected) {
            btManager.sendMeasurementResult(0, res)
            _toastMessage.value = "已重新发送测量结果"
        } else {
            _toastMessage.value = "蓝牙未连接，无法发送"
        }
    }

    // --- Developer Workbench Operations ---

    fun setDevOfflineUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _devImageUris.value = uris
        _devCurrentIndex.value = 0
        loadDevUriAt(0)
    }

    fun stepDevImage(delta: Int) {
        val list = _devImageUris.value
        if (list.isEmpty()) return
        val next = (_devCurrentIndex.value + delta).coerceIn(0, list.lastIndex)
        if (next != _devCurrentIndex.value) {
            _devCurrentIndex.value = next
            loadDevUriAt(next)
        }
    }

    private fun loadDevUriAt(index: Int) {
        val uri = _devImageUris.value.getOrNull(index) ?: return
        viewModelScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)?.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
            if (bmp != null) {
                _devSourceBitmap.value = bmp
                rerunDevPipeline()
            } else {
                _toastMessage.value = "无法解码所选图片"
            }
        }
    }

    fun loadDevBitmapDirectly(bitmap: Bitmap) {
        _devSourceBitmap.value = bitmap
        rerunDevPipeline()
    }

    fun selectDebugStage(stage: DebugStage) {
        _selectedDebugStage.value = stage
    }

    fun updateConfigLive(transform: (AlgorithmConfig) -> AlgorithmConfig) {
        configRepo.updateLive(transform)
        if (_appMode.value == AppMode.ALGORITHM_TUNING && _devSourceBitmap.value != null) {
            rerunDevPipeline()
        }
    }

    // --- Raw Photo Capture Operations ---

    fun setRawCaptureSaving(saving: Boolean) {
        _rawCaptureSaving.value = saving
    }

    fun onRawPhotoCaptured(bitmap: Bitmap) {
        viewModelScope.launch {
            _rawCaptureSaving.value = true
            try {
                val res = sampleRepo.saveRawPhotoToGallery(bitmap)
                if (res.isSuccess) {
                    val count = _rawCaptureCount.value + 1
                    _rawCaptureCount.value = count
                    _toastMessage.value = "已保存原图 #$count (${res.getOrNull()})"
                } else {
                    _toastMessage.value = "原图保存失败: ${res.exceptionOrNull()?.message}"
                }
            } finally {
                _rawCaptureSaving.value = false
            }
        }
    }

    fun resetRawCaptureCount() {
        _rawCaptureCount.value = 0
    }

    // --- Extrinsics (AprilTag) Preview Operations ---

    fun onExtrinsicsPreviewFrame(bitmap: Bitmap) {
        if (!isProcessingExtrinsicsPreview.compareAndSet(false, true)) return
        val currentConfig = config.value
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val rawRes = pipeline.detectAprilTagsOnly(bitmap, currentConfig)
                val prevVisual = if (lastVisualDistanceTagSizeMm == currentConfig.tagSizeMm) {
                    _extrinsicsPreviewResult.value?.visualDistances
                } else {
                    null
                }
                lastVisualDistanceTagSizeMm = currentConfig.tagSizeMm
                val smoothedVisual = MetricGeometryMath.smoothVisualDistances(
                    previous = prevVisual,
                    current = rawRes.visualDistances
                )
                val res = rawRes.copy(visualDistances = smoothedVisual)
                _extrinsicsPreviewResult.value = res
                handleExtrinsicsLockSample(res, currentConfig)
            } catch (_: Throwable) {
                // Keep live extrinsics preview resilient
            } finally {
                isProcessingExtrinsicsPreview.set(false)
            }
        }
    }

    fun startLockExtrinsics(targetFrames: Int = 10) {
        if (config.value.cameraIntrinsics == null) {
            _toastMessage.value = "请先完成相机内参标定，再锁定外参"
            return
        }
        synchronized(extrinsicsLockBufferLock) {
            extrinsicsLockBuffer.clear()
            extrinsicsLockImgW = 0
            extrinsicsLockImgH = 0
        }
        _extrinsicsLockProgress.value = ExtrinsicsLockProgress(
            isCollecting = true,
            collectedFrames = 0,
            targetFrames = targetFrames
        )
    }

    fun cancelLockExtrinsics() {
        synchronized(extrinsicsLockBufferLock) {
            extrinsicsLockBuffer.clear()
        }
        _extrinsicsLockProgress.value = ExtrinsicsLockProgress(isCollecting = false)
    }

    private suspend fun handleExtrinsicsLockSample(
        res: ExtrinsicsPreviewResult,
        currentConfig: AlgorithmConfig
    ) {
        val progress = _extrinsicsLockProgress.value
        if (!progress.isCollecting || !res.calibration.isCalibrated) return

        val completedSamples: List<List<DetectedTag>>?
        val imgW: Int
        val imgH: Int
        val currentCount: Int

        synchronized(extrinsicsLockBufferLock) {
            if (!_extrinsicsLockProgress.value.isCollecting) return
            if (extrinsicsLockImgW == 0) {
                extrinsicsLockImgW = res.imageWidth
                extrinsicsLockImgH = res.imageHeight
            }
            if (res.imageWidth != extrinsicsLockImgW || res.imageHeight != extrinsicsLockImgH) {
                extrinsicsLockBuffer.clear()
                extrinsicsLockImgW = res.imageWidth
                extrinsicsLockImgH = res.imageHeight
            }
            extrinsicsLockBuffer.add(res.detectedTags)
            currentCount = extrinsicsLockBuffer.size
            if (currentCount >= progress.targetFrames) {
                completedSamples = extrinsicsLockBuffer.toList()
                extrinsicsLockBuffer.clear()
                imgW = extrinsicsLockImgW
                imgH = extrinsicsLockImgH
            } else {
                completedSamples = null
                imgW = extrinsicsLockImgW
                imgH = extrinsicsLockImgH
            }
        }

        if (completedSamples == null) {
            _extrinsicsLockProgress.value = progress.copy(collectedFrames = currentCount)
            return
        }

        _extrinsicsLockProgress.value = ExtrinsicsLockProgress(
            isCollecting = false,
            collectedFrames = completedSamples.size,
            targetFrames = progress.targetFrames
        )

        val isUndistorted = currentConfig.enableUndistortion && currentConfig.cameraIntrinsics != null
        val locked = MetricGeometryMath.buildLockedExtrinsicsFromFrames(
            frameTags = completedSamples,
            referenceTags = currentConfig.referenceTags,
            imageWidth = imgW,
            imageHeight = imgH,
            undistorted = isUndistorted,
            expectedTagSizeMm = currentConfig.tagSizeMm
        )

        if (locked != null) {
            configRepo.updateLive { it.copy(lockedExtrinsics = locked) }
            val saveRes = configRepo.saveCurrent()
            val scaleHint = locked.tagEdgeScaleErrorMm?.let {
                "，Tag边长自检偏差 ±${"%.2f".format(it)} mm"
            } ?: ""
            _toastMessage.value = if (saveRes.isSuccess) {
                "外参已锁定并保存 (${locked.sampleFrames}帧均值$scaleHint)"
            } else {
                "外参已锁定但保存失败: ${saveRes.exceptionOrNull()?.message}"
            }
        } else {
            _toastMessage.value = "外参锁定失败，请保持 4 个目标 Tag 稳定清晰"
        }
    }

    fun bindDetectedTagIdsFromPreview() {
        val detected = _extrinsicsPreviewResult.value?.detectedTags.orEmpty()
            .distinctBy { it.tagId }
        if (detected.size != 4) {
            _toastMessage.value = "画面需恰好检测到 4 个 AprilTag（当前 ${detected.size} 个）"
            return
        }
        val ordered = MetricGeometryMath.orderTagsClockwiseFromTopLeft(detected)
        configRepo.updateLive { c ->
            val updatedRefs = ordered.mapIndexed { idx, tag ->
                val existing = c.referenceTags.getOrNull(idx)
                com.aspflux.android.domain.model.TagWorldConfig(
                    tagId = tag.tagId,
                    centerXMm = existing?.centerXMm ?: 0.0,
                    centerYMm = existing?.centerYMm ?: 0.0
                )
            }
            c.copy(referenceTags = updatedRefs, lockedExtrinsics = null)
        }
        viewModelScope.launch {
            configRepo.saveCurrent()
            val idSeq = ordered.map { it.tagId }.joinToString(" → ")
            _toastMessage.value = "已按顺时针绑定 Tag ID: $idSeq（左上→右上→右下→左下）"
        }
    }

    fun applyQuadDistancesAndSave(distances: QuadDistanceConfig) {
        if (config.value.cameraIntrinsics == null) {
            _toastMessage.value = "请先完成相机内参标定，再保存外参中心距"
            return
        }
        if (_extrinsicsPreviewResult.value?.visualDistances == null) {
            _toastMessage.value = "请将 4 个已绑定的 AprilTag 同时置于画面内以完成视觉校验"
            return
        }
        val solved = MetricGeometryMath.solveQuadFromDistances(distances)
        if (solved == null) {
            _toastMessage.value = "输入的边长与对角线无法构成平面四边形，请检查尺子读数"
            return
        }
        fun r2(v: Double) = kotlin.math.round(v * 100.0) / 100.0
        configRepo.updateLive { c ->
            val updatedRefs = (0 until 4).map { idx ->
                val existingId = c.referenceTags.getOrNull(idx)?.tagId ?: idx
                val pt = solved.pointsMm[idx]
                com.aspflux.android.domain.model.TagWorldConfig(
                    tagId = existingId,
                    centerXMm = r2(pt.x),
                    centerYMm = r2(pt.y)
                )
            }
            c.copy(
                referenceTags = updatedRefs,
                quadDistances = distances,
                lockedExtrinsics = null
            )
        }
        viewModelScope.launch {
            val saveRes = configRepo.saveCurrent()
            val residualText = if (solved.hasRedundantCheck) {
                " (6距自洽残差 ${"%.2f".format(solved.rmsResidualMm)} mm)"
            } else {
                " (5距定解)"
            }
            _toastMessage.value = if (saveRes.isSuccess) {
                "已反算 4 点坐标并保存$residualText"
            } else {
                "坐标已更新但保存失败: ${saveRes.exceptionOrNull()?.message}"
            }
        }
    }

    fun clearLockedExtrinsics() {
        configRepo.updateLive { it.copy(lockedExtrinsics = null) }
        viewModelScope.launch {
            configRepo.saveCurrent()
            _toastMessage.value = "已清除锁定外参"
        }
    }

    fun rerunDevPipeline() {
        val bmp = _devSourceBitmap.value ?: return
        val cfg = config.value
        devRunJob?.cancel()
        devRunJob = viewModelScope.launch(Dispatchers.Default) {
            _devBusy.value = true
            try {
                val res = pipeline.processBitmap(
                    sourceBitmap = bmp,
                    config = cfg,
                    captureDebugStages = true
                )
                _devResult.value = res
            } catch (e: Throwable) {
                _toastMessage.value = "视觉管线异常: ${e.message}"
            } finally {
                _devBusy.value = false
            }
        }
    }

    fun saveCurrentConfig() {
        viewModelScope.launch {
            val r = configRepo.saveCurrent()
            _toastMessage.value = if (r.isSuccess) "参数已保存为默认配置" else "保存失败: ${r.exceptionOrNull()?.message}"
        }
    }

    fun resetConfigDefaults() {
        viewModelScope.launch {
            configRepo.resetToDefaults()
            _toastMessage.value = "已恢复出厂默认参数"
            rerunDevPipeline()
        }
    }

    fun exportConfig(uri: Uri) {
        viewModelScope.launch {
            val r = configRepo.exportToUri(uri)
            _toastMessage.value = if (r.isSuccess) "配置 JSON 导出成功" else "导出失败: ${r.exceptionOrNull()?.message}"
        }
    }

    fun importConfig(uri: Uri) {
        viewModelScope.launch {
            val r = configRepo.importFromUri(uri)
            if (r.isSuccess) {
                _toastMessage.value = "配置 JSON 导入成功"
                rerunDevPipeline()
            } else {
                _toastMessage.value = "导入失败: ${r.exceptionOrNull()?.message}"
            }
        }
    }

    fun captureCurrentDevSample() {
        val bmp = _devSourceBitmap.value
        val res = _devResult.value
        if (bmp == null || res == null) {
            _toastMessage.value = "请先加载图片并完成一次识别"
            return
        }
        viewModelScope.launch {
            val saved = sampleRepo.saveSample(bmp, res, config.value)
            _toastMessage.value = if (saved.isSuccess) {
                "样本已保存至 ${saved.getOrNull()?.name}"
            } else {
                "样本保存失败: ${saved.exceptionOrNull()?.message}"
            }
        }
    }

    // --- Guided Camera Intrinsics Calibration Operations ---

    fun onCalibrationPreviewFrame(bitmap: Bitmap) {
        if (_calibSolving.value || _calibSolvedOutcome.value != null) return
        if (!isProcessingCalibPreview.compareAndSet(false, true)) return
        val spec = _calibSpec.value
        val poses = _calibPoses.value
        val pose = poses.getOrNull(_calibCurrentPoseIndex.value) ?: poses.first()
        val w = bitmap.width
        val h = bitmap.height
        val aspect = if (h > 0) w.toFloat() / h.toFloat() else 0.75f

        viewModelScope.launch(Dispatchers.Default) {
            try {
                _calibPreviewSize.value = w to h
                val det = intrinsicsCalibrator.detectForPreview(bitmap, spec)
                if (!det.detected) {
                    lastCalibDetectedQuadNorm = emptyList()
                    _calibFeedback.value = PoseAlignmentFeedback(
                        detected = false,
                        aligned = false,
                        steady = false,
                        motionNorm = 1f,
                        matchScore = 0f,
                        guidanceText = "未检测到棋盘格，请确保 9×6 格完整且光线均匀"
                    )
                } else {
                    val prevQuad = lastCalibDetectedQuadNorm
                    lastCalibDetectedQuadNorm = det.outerQuadNorm
                    val mesh = CalibrationGuideGeometry.projectGuideMesh(pose, spec, aspect)
                    _calibFeedback.value = CalibrationGuideGeometry.evaluateAlignment(
                        detectedQuadNorm = det.outerQuadNorm,
                        targetQuadNorm = mesh.outerQuad,
                        detectedCornersNorm = det.cornersNorm,
                        previousQuadNorm = prevQuad
                    )
                }
            } catch (_: Throwable) {
                // Keep live calibration preview resilient
            } finally {
                isProcessingCalibPreview.set(false)
            }
        }
    }

    fun setCalibCapturing(capturing: Boolean) {
        _calibCapturing.value = capturing
    }

    fun onCalibrationPhotoCaptured(bitmap: Bitmap) {
        val spec = _calibSpec.value
        val poses = _calibPoses.value
        val poseIdx = _calibCurrentPoseIndex.value
        val pose = poses.getOrNull(poseIdx) ?: poses.first()

        viewModelScope.launch(Dispatchers.Default) {
            try {
                val corners = intrinsicsCalibrator.detectForCapture(bitmap, spec)
                if (corners == null) {
                    _toastMessage.value = "未能完整识别 9×6 棋盘格角点，请保持稳定后重试"
                    return@launch
                }

                val existing = _calibSamples.value
                val retakeQueue = _calibRetakeQueue.value
                val retakeTargetIdx = retakeQueue.firstOrNull()

                if (existing.isNotEmpty() &&
                    (existing.first().imageWidth != bitmap.width || existing.first().imageHeight != bitmap.height)
                ) {
                    _toastMessage.value = "图像分辨率与已有样本不一致，请保持同一相机方向拍摄"
                    return@launch
                }

                // Persist raw calibration chessboard photo asynchronously so UI & next pose aren't blocked
                val sessionDir = _calibPhotoSessionDir.value
                    ?: sampleRepo.createCalibrationPhotoSessionDir().also { _calibPhotoSessionDir.value = it }

                if (retakeTargetIdx != null && retakeTargetIdx in existing.indices) {
                    val oldSample = existing[retakeTargetIdx]
                    val targetPoseIdx = oldSample.poseIndex
                    val targetPose = poses.getOrNull(targetPoseIdx) ?: pose
                    val photoFile = oldSample.photoFilePath?.let { File(it) }
                        ?: sampleRepo.buildCalibrationPhotoFile(
                            sessionDir = sessionDir,
                            sampleNumber = retakeTargetIdx + 1,
                            poseIndex = targetPoseIdx
                        )
                    val replacedSample = CalibrationCaptureSample(
                        poseIndex = targetPoseIdx,
                        poseTitle = targetPose.title,
                        imageWidth = bitmap.width,
                        imageHeight = bitmap.height,
                        cornersPx = corners,
                        reprojectionErrorPx = null,
                        photoFilePath = photoFile.absolutePath
                    )
                    val updated = existing.toMutableList().apply { set(retakeTargetIdx, replacedSample) }
                    _calibSamples.value = updated

                    viewModelScope.launch(calibPhotoIoDispatcher) {
                        sampleRepo.saveCalibrationPhoto(outFile = photoFile, bitmap = bitmap)
                    }

                    val remaining = retakeQueue.drop(1)
                    _calibRetakeQueue.value = remaining
                    val doneCount = (_calibRetakeTotal.value - remaining.size).coerceAtLeast(1)
                    if (remaining.isNotEmpty()) {
                        val nextTarget = updated.getOrNull(remaining.first())
                        if (nextTarget != null) {
                            _calibCurrentPoseIndex.value = nextTarget.poseIndex.coerceIn(0, poses.lastIndex)
                        }
                        _calibFeedback.value = PoseAlignmentFeedback(
                            detected = false,
                            aligned = false,
                            matchScore = 0f,
                            guidanceText = "请移动标定板对准下一个待重拍轮廓"
                        )
                        _toastMessage.value = "已重拍 $doneCount/${_calibRetakeTotal.value}（${targetPose.title}）"
                    } else {
                        _calibRetakeTotal.value = 0
                        _toastMessage.value = "定向重拍完成，正在重新求解内参..."
                        solveCameraCalibration()
                    }
                } else {
                    val sampleNumber = existing.size + 1
                    val photoFile = sampleRepo.buildCalibrationPhotoFile(
                        sessionDir = sessionDir,
                        sampleNumber = sampleNumber,
                        poseIndex = poseIdx
                    )
                    val sample = CalibrationCaptureSample(
                        poseIndex = poseIdx,
                        poseTitle = pose.title,
                        imageWidth = bitmap.width,
                        imageHeight = bitmap.height,
                        cornersPx = corners,
                        reprojectionErrorPx = null,
                        photoFilePath = photoFile.absolutePath
                    )
                    val updated = existing + sample
                    _calibSamples.value = updated

                    viewModelScope.launch(calibPhotoIoDispatcher) {
                        sampleRepo.saveCalibrationPhoto(outFile = photoFile, bitmap = bitmap)
                    }

                    val nextIdx = poseIdx + 1
                    if (nextIdx < poses.size) {
                        _calibCurrentPoseIndex.value = nextIdx
                        _calibFeedback.value = PoseAlignmentFeedback(
                            detected = false,
                            aligned = false,
                            matchScore = 0f,
                            guidanceText = "请移动标定板对准下一个目标轮廓"
                        )
                        _toastMessage.value = "已采集 ${updated.size}/${poses.size}（${pose.title}）"
                    } else {
                        _toastMessage.value = "全部 ${poses.size} 组姿势采集完成，正在求解内参..."
                        solveCameraCalibration()
                    }
                }
            } catch (e: Throwable) {
                _toastMessage.value = "采集失败: ${e.message}"
            } finally {
                _calibCapturing.value = false
            }
        }
    }

    fun startTargetedRetake(sampleIndices: List<Int>) {
        val current = _calibSamples.value
        val validQueue = sampleIndices
            .distinct()
            .filter { it in current.indices }
            .sortedBy { current[it].poseIndex }
        if (validQueue.isEmpty()) {
            _toastMessage.value = "请先选择需要重拍的样本"
            return
        }
        _calibRetakeQueue.value = validQueue
        _calibRetakeTotal.value = validQueue.size
        _calibSolvedOutcome.value = null
        val firstPoseIdx = current[validQueue.first()].poseIndex.coerceIn(0, _calibPoses.value.lastIndex)
        _calibCurrentPoseIndex.value = firstPoseIdx
        _calibFeedback.value = PoseAlignmentFeedback(
            detected = false,
            aligned = false,
            matchScore = 0f,
            guidanceText = "请移动标定板对准待重拍轮廓"
        )
    }

    fun cancelTargetedRetake() {
        _calibRetakeQueue.value = emptyList()
        _calibRetakeTotal.value = 0
        if (_calibSamples.value.size >= 5) {
            solveCameraCalibration()
        }
    }

    fun undoLastCalibrationSample() {
        if (_calibRetakeQueue.value.isNotEmpty()) return
        val current = _calibSamples.value
        if (current.isEmpty()) return
        val removed = current.last()
        _calibSamples.value = current.dropLast(1)
        removed.photoFilePath?.let { path ->
            viewModelScope.launch(calibPhotoIoDispatcher) { runCatching { File(path).delete() } }
        }
        _calibCurrentPoseIndex.value = removed.poseIndex.coerceIn(0, _calibPoses.value.lastIndex)
        _toastMessage.value = "已撤销「${removed.poseTitle}」，请重新拍摄"
    }

    fun skipCurrentCalibrationPose() {
        val retakeQueue = _calibRetakeQueue.value
        if (retakeQueue.isNotEmpty()) {
            val remaining = retakeQueue.drop(1)
            _calibRetakeQueue.value = remaining
            if (remaining.isNotEmpty()) {
                val nextTarget = _calibSamples.value.getOrNull(remaining.first())
                if (nextTarget != null) {
                    _calibCurrentPoseIndex.value = nextTarget.poseIndex.coerceIn(0, _calibPoses.value.lastIndex)
                }
            } else {
                _calibRetakeTotal.value = 0
                solveCameraCalibration()
            }
            return
        }
        val poses = _calibPoses.value
        val next = (_calibCurrentPoseIndex.value + 1) % poses.size
        _calibCurrentPoseIndex.value = next
    }

    fun resetCalibrationSession() {
        _calibSamples.value = emptyList()
        _calibCurrentPoseIndex.value = 0
        _calibSolvedOutcome.value = null
        _calibPhotoSessionDir.value = null
        _calibRetakeQueue.value = emptyList()
        _calibRetakeTotal.value = 0
        _calibCapturing.value = false
        _calibSolving.value = false
        _calibFeedback.value = PoseAlignmentFeedback(
            detected = false,
            aligned = false,
            matchScore = 0f,
            guidanceText = "请将 9×6 棋盘格置于目标轮廓内"
        )
    }

    fun eraseIntrinsicsAndRestartCalibration() {
        resetCalibrationSession()
        configRepo.updateLive { cfg ->
            cfg.copy(
                cameraIntrinsics = null,
                enableUndistortion = false
            )
        }
        viewModelScope.launch {
            val saved = configRepo.saveCurrent()
            val cleared = withContext(calibPhotoIoDispatcher) {
                sampleRepo.clearAllCalibrationArtifacts()
            }
            _toastMessage.value = when {
                saved.isSuccess && cleared.isSuccess ->
                    "已擦除原有内参及标定原图，请重新标定"
                saved.isSuccess ->
                    "配置内参已清空，但清理本地文件失败: ${cleared.exceptionOrNull()?.message}"
                else ->
                    "擦除配置内参失败: ${saved.exceptionOrNull()?.message}"
            }
        }
    }

    fun solveCameraCalibration() {
        val samples = _calibSamples.value
        val spec = _calibSpec.value
        if (samples.size < 5) {
            _toastMessage.value = "至少需要 5 组有效样本才能计算内参"
            return
        }
        viewModelScope.launch(Dispatchers.Default) {
            _calibSolving.value = true
            try {
                val outcome = intrinsicsCalibrator.solveIntrinsics(samples, spec)
                val annotated = samples.mapIndexed { idx, sample ->
                    sample.copy(reprojectionErrorPx = outcome.perSampleErrorsPx.getOrNull(idx))
                }
                _calibSamples.value = annotated
                _calibSolvedOutcome.value = outcome
            } catch (e: Throwable) {
                _toastMessage.value = "内参求解失败: ${e.message}"
            } finally {
                _calibSolving.value = false
            }
        }
    }

    fun applyAndSaveCalibrationResult(enableUndistortion: Boolean = true) {
        val outcome = _calibSolvedOutcome.value ?: return
        configRepo.updateLive { cfg ->
            cfg.copy(
                cameraIntrinsics = outcome.intrinsics,
                enableUndistortion = enableUndistortion
            )
        }
        viewModelScope.launch {
            val saved = configRepo.saveCurrent()
            val exported = sampleRepo.saveIntrinsicsJsonToFixedPath(outcome.intrinsics)
            _toastMessage.value = when {
                saved.isSuccess && exported.isSuccess ->
                    "内参已保存并写入固定路径 camera_intrinsics.json（RMS: ${"%.3f".format(outcome.intrinsics.rmsReprojectionErrorPx)} px）"
                saved.isSuccess ->
                    "内参已应用，但写入固定 JSON 失败: ${exported.exceptionOrNull()?.message}"
                else ->
                    "保存内参失败: ${saved.exceptionOrNull()?.message}"
            }
        }
    }

    fun exportCalibrationResultJsonToFixedPath() {
        val outcome = _calibSolvedOutcome.value ?: return
        viewModelScope.launch {
            val res = sampleRepo.saveIntrinsicsJsonToFixedPath(outcome.intrinsics)
            _toastMessage.value = if (res.isSuccess) {
                "内参 JSON 已保存至固定路径: ${res.getOrNull()?.name}"
            } else {
                "导出失败: ${res.exceptionOrNull()?.message}"
            }
        }
    }

    fun importIntrinsicsFromFixedPath() {
        viewModelScope.launch {
            val res = sampleRepo.loadIntrinsicsJsonFromFixedPath()
            if (res.isSuccess) {
                val intrinsics = res.getOrThrow()
                configRepo.updateLive { cfg ->
                    cfg.copy(
                        cameraIntrinsics = intrinsics,
                        enableUndistortion = true
                    )
                }
                configRepo.saveCurrent()
                _toastMessage.value = "已从固定路径导入相机内参（RMS: ${"%.3f".format(intrinsics.rmsReprojectionErrorPx)} px）"
            } else {
                _toastMessage.value = res.exceptionOrNull()?.message ?: "导入内参失败"
            }
        }
    }

    // --- Bluetooth Controls ---

    fun listPairedDevices(type: BluetoothTransportType): List<DiscoveredBluetoothDevice> =
        btManager.listPairedDevices(type)

    fun connectBluetooth(device: DiscoveredBluetoothDevice) = btManager.connect(device)

    fun disconnectBluetooth() = btManager.disconnect()

    override fun onCleared() {
        super.onCleared()
        btManager.disconnect()
    }
}
