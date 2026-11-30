package com.aspflux.android.ui.calibration

import androidx.activity.compose.BackHandler
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aspflux.android.domain.calibration.CalibrationGuideGeometry
import com.aspflux.android.domain.model.CalibrationCaptureSample
import com.aspflux.android.domain.model.CalibrationSolveOutcome
import com.aspflux.android.domain.model.CameraIntrinsics
import com.aspflux.android.ui.FluxViewModel
import com.aspflux.android.ui.components.CameraHardwareSelector
import com.aspflux.android.ui.components.LockedCameraInfo
import com.aspflux.android.ui.components.imageProxyToRotatedBitmap
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Composable
fun CalibrationWizardScreen(
    viewModel: FluxViewModel,
    hasCameraPermission: Boolean,
    onRequestPermissions: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val config by viewModel.config.collectAsState()
    val spec by viewModel.calibSpec.collectAsState()
    val poses by viewModel.calibPoses.collectAsState()
    val currentPoseIndex by viewModel.calibCurrentPoseIndex.collectAsState()
    val samples by viewModel.calibSamples.collectAsState()
    val feedback by viewModel.calibFeedback.collectAsState()
    val previewSize by viewModel.calibPreviewSize.collectAsState()
    val isCapturing by viewModel.calibCapturing.collectAsState()
    val isSolving by viewModel.calibSolving.collectAsState()
    val solvedOutcome by viewModel.calibSolvedOutcome.collectAsState()
    val photoSessionDir by viewModel.calibPhotoSessionDir.collectAsState()
    val retakeQueue by viewModel.calibRetakeQueue.collectAsState()
    val retakeTotal by viewModel.calibRetakeTotal.collectAsState()

    var autoCaptureEnabled by remember { mutableStateOf(true) }
    var alignedSinceMs by remember { mutableLongStateOf(0L) }
    var holdProgress by remember { mutableFloatStateOf(0f) }

    // If solved in the current session, show the streamlined calibration result dashboard
    val outcome = solvedOutcome
    if (outcome != null) {
        CalibrationResultPanel(
            outcome = outcome,
            samples = samples,
            fixedJsonPath = viewModel.fixedIntrinsicsJsonPath,
            photoDirPath = photoSessionDir?.absolutePath,
            onStartTargetedRetake = { indices -> viewModel.startTargetedRetake(indices) },
            onApplyAndSave = { viewModel.applyAndSaveCalibrationResult(enableUndistortion = true) },
            onExportFixedJson = { viewModel.exportCalibrationResultJsonToFixedPath() },
            onRestart = {
                if (config.cameraIntrinsics != null) {
                    viewModel.eraseIntrinsicsAndRestartCalibration()
                } else {
                    viewModel.resetCalibrationSession()
                }
            }
        )
        return
    }

    // If intrinsics are already saved in config, prompt before opening camera preview
    val existingIntrinsics = config.cameraIntrinsics
    if (existingIntrinsics != null) {
        AlreadyCalibratedPanel(
            intrinsics = existingIntrinsics,
            fixedJsonPath = viewModel.fixedIntrinsicsJsonPath,
            onEraseAndRestart = { viewModel.eraseIntrinsicsAndRestartCalibration() },
            onExit = { viewModel.exitIntrinsicsCalibration() }
        )
        return
    }

    if (!hasCameraPermission) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(24.dp)
            ) {
                Text("需要相机权限以进行引导式内参标定", style = MaterialTheme.typography.bodyLarge)
                Button(onClick = onRequestPermissions) {
                    Text("授予相机权限")
                }
            }
        }
        return
    }

    val activePose = poses.getOrNull(currentPoseIndex) ?: poses.first()
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val captureExecutor = remember { Executors.newSingleThreadExecutor() }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var lockedCameraInfo by remember { mutableStateOf<LockedCameraInfo?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .also { CameraHardwareSelector.applyIntrinsicLockOptions(it) }
            .build()
    }

    DisposableEffect(Unit) {
        onDispose {
            analysisExecutor.shutdown()
            captureExecutor.shutdown()
        }
    }

    fun triggerCalibrationCapture() {
        if (isCapturing || isSolving) return
        viewModel.setCalibCapturing(true)
        val camera = boundCamera
        val pv = previewViewRef
        val detQuad = feedback.detectedQuadNorm
        val focusNorm = if (detQuad.size == 4) {
            CalibrationGuideGeometry.centroid(detQuad)
        } else {
            com.aspflux.android.domain.model.NormPoint(activePose.centerXNorm, activePose.centerYNorm)
        }

        captureExecutor.execute {
            // Force AF convergence on the chessboard center before firing the shutter
            if (camera != null && pv != null && pv.width > 0 && pv.height > 0) {
                runCatching {
                    val meteringPoint = pv.meteringPointFactory.createPoint(
                        focusNorm.x * pv.width,
                        focusNorm.y * pv.height
                    )
                    val action = FocusMeteringAction.Builder(meteringPoint, FocusMeteringAction.FLAG_AF)
                        .setAutoCancelDuration(3, TimeUnit.SECONDS)
                        .build()
                    camera.cameraControl.startFocusAndMetering(action).get(1200L, TimeUnit.MILLISECONDS)
                }
            }
            imageCapture.takePicture(
                captureExecutor,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        val bmp = imageProxyToRotatedBitmap(image)
                        image.close()
                        if (bmp != null) {
                            viewModel.onCalibrationPhotoCaptured(bmp)
                        } else {
                            viewModel.setCalibCapturing(false)
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        viewModel.setCalibCapturing(false)
                    }
                }
            )
        }
    }

    // Auto-capture stability timer: requires BOTH alignment AND physical stillness (<0.3% frame motion) for 800ms
    LaunchedEffect(feedback.aligned, feedback.steady, autoCaptureEnabled, isCapturing, isSolving, currentPoseIndex) {
        if (!autoCaptureEnabled || !feedback.aligned || !feedback.steady || isCapturing || isSolving) {
            alignedSinceMs = 0L
            holdProgress = 0f
            return@LaunchedEffect
        }
        val holdDurationMs = 800L
        if (alignedSinceMs == 0L) {
            alignedSinceMs = System.currentTimeMillis()
        }
        while (autoCaptureEnabled && feedback.aligned && feedback.steady && !isCapturing && !isSolving) {
            val elapsed = System.currentTimeMillis() - alignedSinceMs
            holdProgress = (elapsed.toFloat() / holdDurationMs).coerceIn(0f, 1f)
            if (elapsed >= holdDurationMs) {
                holdProgress = 0f
                alignedSinceMs = 0L
                triggerCalibrationCapture()
                break
            }
            delay(40L)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 1. Live Camera Preview
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val previewView = PreviewView(ctx).apply {
                    scaleType = PreviewView.ScaleType.FIT_CENTER
                }
                previewViewRef = previewView
                val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                cameraProviderFuture.addListener({
                    val cameraProvider = cameraProviderFuture.get()
                    val (mainSelector, info) = CameraHardwareSelector.selectRearMainCamera(cameraProvider)
                    lockedCameraInfo = info
                    val preview = Preview.Builder()
                        .also { CameraHardwareSelector.applyIntrinsicLockOptions(it) }
                        .build()
                        .also { it.surfaceProvider = previewView.surfaceProvider }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .also { CameraHardwareSelector.applyIntrinsicLockOptions(it) }
                        .build()
                        .also { analyzer ->
                            analyzer.setAnalyzer(analysisExecutor) { imageProxy ->
                                val bmp = imageProxyToRotatedBitmap(imageProxy)
                                imageProxy.close()
                                if (bmp != null) {
                                    viewModel.onCalibrationPreviewFrame(bmp)
                                }
                            }
                        }
                    runCatching {
                        cameraProvider.unbindAll()
                        val camera = cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            mainSelector,
                            preview,
                            imageCapture,
                            analysis
                        )
                        CameraHardwareSelector.lockPostBindControls(camera)
                        boundCamera = camera
                    }
                }, ContextCompat.getMainExecutor(ctx))
                previewView
            }
        )

        // 2. 3D Perspective Target Contour & Live Chessboard Detection Overlay
        CalibrationGuideOverlay(
            pose = activePose,
            spec = spec,
            feedback = feedback,
            previewWidth = previewSize.first,
            previewHeight = previewSize.second,
            holdProgress = holdProgress,
            modifier = Modifier.fillMaxSize()
        )

        // 3. Compact Top Instruction Banner
        val isRetakeMode = retakeQueue.isNotEmpty()
        val retakeDone = (retakeTotal - retakeQueue.size).coerceAtLeast(0)
        Surface(
            color = Color(0xBF0F172A),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isRetakeMode) {
                            "定向重拍 ${retakeDone + 1}/${retakeTotal.coerceAtLeast(1)} · ${activePose.title}"
                        } else {
                            "步骤 ${currentPoseIndex + 1}/${poses.size} · ${activePose.title}"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (isRetakeMode) "剩余 ${retakeQueue.size} 张" else "已采 ${samples.size} 张",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isRetakeMode) Color(0xFFFACC15) else MaterialTheme.colorScheme.primary
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${activePose.instruction}（${activePose.tiltHint}）",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFCBD5E1),
                        modifier = Modifier.weight(1f)
                    )
                    lockedCameraInfo?.let { info ->
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = info.formatBadge(),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFF93C5FD)
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = {
                        if (isRetakeMode) {
                            (retakeDone.toFloat() / retakeTotal.coerceAtLeast(1)).coerceIn(0f, 1f)
                        } else {
                            (samples.size.toFloat() / poses.size.coerceAtLeast(1)).coerceIn(0f, 1f)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    color = if (isRetakeMode) Color(0xFFFACC15) else Color(0xFF22C55E),
                    trackColor = Color(0xFF334155)
                )

                val (statusText, statusColor) = when {
                    isSolving -> "正在计算相机内参..." to Color(0xFF38BDF8)
                    isCapturing -> "正在对焦采集并识别角点..." to Color(0xFF38BDF8)
                    feedback.aligned && feedback.steady -> feedback.guidanceText to Color(0xFF4ADE80)
                    feedback.aligned -> feedback.guidanceText to Color(0xFFFACC15)
                    feedback.detected -> feedback.guidanceText to Color(0xFFFACC15)
                    else -> feedback.guidanceText to Color(0xFF94A3B8)
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }

        // 4. Solving Overlay
        if (isSolving) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xAA000000)),
                contentAlignment = Alignment.Center
            ) {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B))) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text("正在计算相机内参矩阵与畸变系数...", color = Color.White)
                    }
                }
            }
        }

        // 5. Compact Bottom Control Dock
        Surface(
            color = Color(0xBF0F172A),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(
                            checked = autoCaptureEnabled,
                            onCheckedChange = { autoCaptureEnabled = it }
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "对准自动拍",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(
                            onClick = { viewModel.undoLastCalibrationSample() },
                            enabled = !isRetakeMode && samples.isNotEmpty() && !isCapturing && !isSolving
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "撤销上一张", tint = Color.White)
                        }
                        IconButton(
                            onClick = { viewModel.skipCurrentCalibrationPose() },
                            enabled = !isCapturing && !isSolving
                        ) {
                            Icon(Icons.Default.SkipNext, contentDescription = "跳过当前姿势", tint = Color.White)
                        }
                        IconButton(
                            onClick = { viewModel.resetCalibrationSession() },
                            enabled = !isCapturing && !isSolving
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "重置标定", tint = Color.White)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { triggerCalibrationCapture() },
                        enabled = !isCapturing && !isSolving,
                        modifier = Modifier.weight(1.3f)
                    ) {
                        Icon(Icons.Default.CameraAlt, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("拍摄当前帧")
                    }

                    if (isRetakeMode) {
                        OutlinedButton(
                            onClick = { viewModel.cancelTargetedRetake() },
                            enabled = !isCapturing && !isSolving,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("返回结果")
                        }
                    } else if (samples.size >= 10) {
                        OutlinedButton(
                            onClick = { viewModel.solveCameraCalibration() },
                            enabled = !isCapturing && !isSolving,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("计算 (${samples.size})")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalibrationResultPanel(
    outcome: CalibrationSolveOutcome,
    samples: List<CalibrationCaptureSample>,
    fixedJsonPath: String,
    photoDirPath: String?,
    onStartTargetedRetake: (List<Int>) -> Unit,
    onApplyAndSave: () -> Unit,
    onExportFixedJson: () -> Unit,
    onRestart: () -> Unit
) {
    val intrinsics: CameraIntrinsics = outcome.intrinsics
    val worstIndices = remember(outcome.perSampleErrorsPx) {
        CalibrationGuideGeometry.selectWorstSampleIndicesForRetake(outcome.perSampleErrorsPx)
    }
    val needsRetake = intrinsics.rmsReprojectionErrorPx >= 1.0

    val qualityLabel = when {
        intrinsics.rmsReprojectionErrorPx < 0.5 -> "优秀 (< 0.5 px)"
        intrinsics.rmsReprojectionErrorPx < 1.0 -> "良好 (0.5 ~ 1.0 px)"
        else -> "误差偏大 (> 1.0 px，建议定向重拍)"
    }
    val qualityColor = when {
        intrinsics.rmsReprojectionErrorPx < 0.5 -> Color(0xFF22C55E)
        intrinsics.rmsReprojectionErrorPx < 1.0 -> Color(0xFFFACC15)
        else -> Color(0xFFEF4444)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("相机内参标定完成", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("重投影误差 (RMS)", style = MaterialTheme.typography.labelMedium)
                Text(
                    text = "${"%.4f".format(intrinsics.rmsReprojectionErrorPx)} px · $qualityLabel",
                    style = MaterialTheme.typography.titleMedium,
                    color = qualityColor,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "有效样本: ${intrinsics.sampleCount} 张 | 分辨率: ${intrinsics.imageWidth} × ${intrinsics.imageHeight}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (worstIndices.isNotEmpty() && samples.size == outcome.perSampleErrorsPx.size) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "偏差偏大样本（建议定向重拍 ${worstIndices.size} 张）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "保留其余 ${samples.size - worstIndices.size} 张，仅按原姿势补拍以下 ${worstIndices.size} 张并自动重算：",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    worstIndices.forEach { sampleIdx ->
                        val sample = samples[sampleIdx]
                        val errPx = outcome.perSampleErrorsPx[sampleIdx]
                        val errColor = when {
                            errPx >= 1.0 -> Color(0xFFEF4444)
                            errPx >= 0.5 -> Color(0xFFFACC15)
                            else -> Color(0xFF22C55E)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "#${sample.poseIndex + 1} · ${sample.poseTitle}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "${"%.3f".format(errPx)} px",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = errColor
                            )
                        }
                    }

                    if (needsRetake) {
                        Button(
                            onClick = { onStartTargetedRetake(worstIndices) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.CameraAlt, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("一键重拍偏差最大的 ${worstIndices.size} 张")
                        }
                    } else {
                        OutlinedButton(
                            onClick = { onStartTargetedRetake(worstIndices) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.CameraAlt, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("定向重拍偏差最大的 ${worstIndices.size} 张（可选优化）")
                        }
                    }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("内参矩阵 K & 畸变 D", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "fx = ${"%.2f".format(intrinsics.fx)}   fy = ${"%.2f".format(intrinsics.fy)}\n" +
                        "cx = ${"%.2f".format(intrinsics.cx)}   cy = ${"%.2f".format(intrinsics.cy)}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                Text(
                    text = "k1=${"%.5f".format(intrinsics.k1)}  k2=${"%.5f".format(intrinsics.k2)}  k3=${"%.5f".format(intrinsics.k3)}\n" +
                        "p1=${"%.5f".format(intrinsics.p1)}  p2=${"%.5f".format(intrinsics.p2)}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("固定存储路径", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "内参 JSON：$fixedJsonPath",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!photoDirPath.isNullOrBlank()) {
                    Text(
                        text = "原始标定图：$photoDirPath",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Button(
            onClick = onApplyAndSave,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.CheckCircle, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("应用并保存内参（写入固定 JSON）")
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(onClick = onExportFixedJson, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.Save, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("仅导出固定 JSON")
            }
            OutlinedButton(onClick = onRestart, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("全部重新标定")
            }
        }
    }
}

@Composable
private fun AlreadyCalibratedPanel(
    intrinsics: CameraIntrinsics,
    fixedJsonPath: String,
    onEraseAndRestart: () -> Unit,
    onExit: () -> Unit
) {
    BackHandler(onBack = onExit)

    val qualityLabel = when {
        intrinsics.rmsReprojectionErrorPx < 0.5 -> "优秀 (< 0.5 px)"
        intrinsics.rmsReprojectionErrorPx < 1.0 -> "良好 (0.5 ~ 1.0 px)"
        else -> "误差偏大 (> 1.0 px)"
    }
    val qualityColor = when {
        intrinsics.rmsReprojectionErrorPx < 0.5 -> Color(0xFF22C55E)
        intrinsics.rmsReprojectionErrorPx < 1.0 -> Color(0xFFFACC15)
        else -> Color(0xFFEF4444)
    }
    val calibratedAtText = remember(intrinsics.calibratedAtEpochMs) {
        if (intrinsics.calibratedAtEpochMs > 0L) {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                .format(Date(intrinsics.calibratedAtEpochMs))
        } else {
            null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "相机内参已完成标定",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "已存在标定结果",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "当前主摄像头已完成内参标定。仅在更换物理相机，或需要擦除此前内参结果时，才需要重新开始标定。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "选择「擦除并重新标定」将立即删除已保存的配置内参、固定路径 JSON 及历史标定原图，并进入预览模式。",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFFACC15)
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("当前已保存内参摘要", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "RMS ${"%.4f".format(intrinsics.rmsReprojectionErrorPx)} px · $qualityLabel",
                    style = MaterialTheme.typography.titleMedium,
                    color = qualityColor,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "有效样本: ${intrinsics.sampleCount} 张 | 分辨率: ${intrinsics.imageWidth} × ${intrinsics.imageHeight}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (calibratedAtText != null) {
                    Text(
                        text = "标定时间: $calibratedAtText",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                Text(
                    text = "fx = ${"%.2f".format(intrinsics.fx)}   fy = ${"%.2f".format(intrinsics.fy)}\n" +
                        "cx = ${"%.2f".format(intrinsics.cx)}   cy = ${"%.2f".format(intrinsics.cy)}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "k1=${"%.5f".format(intrinsics.k1)}  k2=${"%.5f".format(intrinsics.k2)}  k3=${"%.5f".format(intrinsics.k3)}\n" +
                        "p1=${"%.5f".format(intrinsics.p1)}  p2=${"%.5f".format(intrinsics.p2)}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "固定 JSON：$fixedJsonPath",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(Modifier.height(4.dp))

        Button(
            onClick = onEraseAndRestart,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.DeleteForever, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("擦除并重新标定")
        }

        OutlinedButton(
            onClick = onExit,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("退出")
        }
    }
}
