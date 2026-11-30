package com.aspflux.android.ui.user

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.ShutterSpeed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aspflux.android.ui.FluxViewModel
import com.aspflux.android.ui.components.CameraHardwareSelector
import com.aspflux.android.ui.components.ConveyorCameraController
import com.aspflux.android.ui.components.MeasurementOverlay
import com.aspflux.android.ui.components.ShutterCapOption
import com.aspflux.android.ui.components.imageProxyToRotatedBitmap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

@Composable
fun UserModeScreen(
    viewModel: FluxViewModel,
    hasCameraPermission: Boolean,
    onRequestPermissions: () -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current

    val config by viewModel.config.collectAsState()
    val liveResult by viewModel.livePreviewResult.collectAsState()
    val frozenBitmap by viewModel.frozenUserBitmap.collectAsState()
    val frozenResult by viewModel.frozenUserResult.collectAsState()
    val conveyorAutoMode by viewModel.conveyorAutoMode.collectAsState()
    val conveyorStats by viewModel.conveyorStats.collectAsState()

    val activeResult = frozenResult ?: liveResult
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val conveyorCameraController = remember { ConveyorCameraController() }
    val opticsTelemetry by conveyorCameraController.telemetry.collectAsState()

    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var focusLocked by remember { mutableStateOf(false) }
    var shutterCap by remember { mutableStateOf(ShutterCapOption.AUTO) }
    val lastIdlePreviewMs = remember { AtomicLong(0L) }

    LaunchedEffect(boundCamera, focusLocked, shutterCap) {
        val cam = boundCamera ?: return@LaunchedEffect
        conveyorCameraController.applyControls(
            camera = cam,
            lockFocus = focusLocked,
            shutterCap = shutterCap
        )
    }

    DisposableEffect(Unit) {
        onDispose { analysisExecutor.shutdown() }
    }

    if (!hasCameraPermission) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("需要相机权限以进行实时测量", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.padding(8.dp))
                Button(onClick = onRequestPermissions) {
                    Text("授予相机权限")
                }
            }
        }
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (frozenBitmap != null) {
            Image(
                bitmap = frozenBitmap!!.asImageBitmap(),
                contentDescription = "已定格高清画面",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit
            )
            MeasurementOverlay(
                result = frozenResult,
                modifier = Modifier.fillMaxSize(),
                fitCenter = true
            )
        } else {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FIT_CENTER
                    }
                    val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                    cameraProviderFuture.addListener({
                        val cameraProvider = cameraProviderFuture.get()
                        val (mainSelector, _) = CameraHardwareSelector.selectRearMainCamera(cameraProvider)
                        val shared4x3Selector = ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(
                                ResolutionStrategy(
                                    Size(1440, 1080),
                                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                )
                            )
                            .build()

                        val preview = Preview.Builder()
                            .setResolutionSelector(shared4x3Selector)
                            .also { CameraHardwareSelector.applyIntrinsicLockOptions(it) }
                            .also { conveyorCameraController.attachToBuilder(it) }
                            .build()
                            .also { it.surfaceProvider = previewView.surfaceProvider }

                        val analysis = ImageAnalysis.Builder()
                            .setResolutionSelector(shared4x3Selector)
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .also { CameraHardwareSelector.applyIntrinsicLockOptions(it) }
                            .also { conveyorCameraController.attachToBuilder(it) }
                            .build()
                            .also { analyzer ->
                                analyzer.setAnalyzer(analysisExecutor) { imageProxy ->
                                    val triggerReq = viewModel.pollPendingTriggerLatch()
                                    if (triggerReq != null) {
                                        val nowMs = SystemClock.elapsedRealtime()
                                        val captureLatencyMs = (nowMs - triggerReq.receivedElapsedMs)
                                            .coerceAtLeast(0L)
                                        val bmp = imageProxyToRotatedBitmap(imageProxy)
                                        imageProxy.close()
                                        if (bmp != null) {
                                            viewModel.onStreamTriggerFrameCaptured(
                                                bitmap = bmp,
                                                request = triggerReq,
                                                captureLatencyMs = captureLatencyMs
                                            )
                                        }
                                        return@setAnalyzer
                                    }

                                    // Idle preview throttle: keep 30fps stream hot & low-CPU for instant trigger latch
                                    val nowMs = SystemClock.elapsedRealtime()
                                    val throttleMs = if (viewModel.conveyorAutoMode.value) 1000L else 350L
                                    val prevMs = lastIdlePreviewMs.get()
                                    if (nowMs - prevMs >= throttleMs && lastIdlePreviewMs.compareAndSet(prevMs, nowMs)) {
                                        val bmp = imageProxyToRotatedBitmap(imageProxy)
                                        imageProxy.close()
                                        if (bmp != null) {
                                            viewModel.onPreviewFrame(bmp)
                                        }
                                    } else {
                                        imageProxy.close()
                                    }
                                }
                            }
                        runCatching {
                            cameraProvider.unbindAll()
                            val camera = cameraProvider.bindToLifecycle(
                                lifecycleOwner,
                                mainSelector,
                                preview,
                                analysis
                            )
                            CameraHardwareSelector.lockPostBindControls(camera)
                            boundCamera = camera
                        }
                    }, ContextCompat.getMainExecutor(ctx))
                    previewView
                }
            )
            MeasurementOverlay(
                result = liveResult,
                modifier = Modifier.fillMaxSize(),
                fitCenter = true
            )
        }

        // Top Calibration & Conveyor Telemetry Pills
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp)
        ) {
            val calib = activeResult?.calibration
            val pillColor = if (calib?.isCalibrated == true) {
                Color(0xCC16A34A)
            } else {
                Color(0xCCEA580C)
            }
            Surface(
                color = pillColor,
                shape = RoundedCornerShape(20.dp)
            ) {
                Text(
                    text = "${config.tagFamily.displayName} · ${calib?.message ?: "等待画面中的 4 个 AprilTag..."}",
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            if (conveyorStats != null) {
                Spacer(Modifier.height(6.dp))
                val st = conveyorStats!!
                val btTag = if (st.sentOverBt) "已回传" else "未连蓝牙"
                Surface(
                    color = Color(0xCC0F172A),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text(
                        text = "触发 #${st.lastSeq} (共${st.totalTriggers}次) · 抓帧 ${st.captureLatencyMs}ms · 算法 ${st.computeMs}ms · $btTag",
                        color = Color(0xFF93C5FD),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // Bottom Spear Summary + Optics Controls + Action Bar
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0xCC0F172A))
                .padding(12.dp)
        ) {
            val spears = activeResult?.spears.orEmpty()
            if (spears.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(bottom = 8.dp)
                ) {
                    items(spears) { s ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B))
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Text(
                                    text = "芦笋 #${s.id}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "有效长: ${"%.1f".format(s.effectiveLengthMm)} mm",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "直径: ${"%.1f".format(s.diameterMm)} mm",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }
                }
            }

            // Conveyor Mode & Optics Control Row (Focus Lock + Shutter Cap)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = conveyorAutoMode,
                    onClick = { viewModel.setConveyorAutoMode(!conveyorAutoMode) },
                    label = {
                        Text(
                            if (conveyorAutoMode) "流水线自动" else "手动定格",
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Bolt,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Color(0xFF15803D),
                        selectedLabelColor = Color.White,
                        selectedLeadingIconColor = Color.White
                    )
                )

                FilterChip(
                    selected = focusLocked,
                    onClick = { focusLocked = !focusLocked },
                    label = {
                        Text(
                            if (focusLocked) "焦距已锁" else "锁焦距",
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    leadingIcon = {
                        Icon(
                            if (focusLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Color(0xFF0369A1),
                        selectedLabelColor = Color.White,
                        selectedLeadingIconColor = Color.White
                    )
                )

                FilterChip(
                    selected = shutterCap != ShutterCapOption.AUTO,
                    onClick = { shutterCap = shutterCap.next() },
                    label = {
                        Text(
                            shutterCap.label,
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Default.ShutterSpeed,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Color(0xFFB45309),
                        selectedLabelColor = Color.White,
                        selectedLeadingIconColor = Color.White
                    )
                )
            }

            Text(
                text = "光学状态: ${opticsTelemetry.formatSummary()}",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF94A3B8),
                modifier = Modifier.padding(bottom = 8.dp)
            )

            if (frozenBitmap == null) {
                Button(
                    onClick = { viewModel.requestManualStreamLatch(freezeUi = !conveyorAutoMode) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        if (conveyorAutoMode) Icons.Default.CenterFocusStrong else Icons.Default.CameraAlt,
                        contentDescription = null
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (conveyorAutoMode) "模拟一次触发抓帧并发送" else "抓帧定格并发送测量结果"
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { viewModel.resumeUserPreview() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("继续实时预览")
                    }
                    Button(
                        onClick = { viewModel.resendFrozenResult() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Send, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("重发蓝牙结果")
                    }
                }
            }
        }
    }
}
