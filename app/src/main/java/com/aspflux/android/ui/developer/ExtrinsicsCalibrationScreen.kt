package com.aspflux.android.ui.developer

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aspflux.android.domain.model.AprilTagFamily
import com.aspflux.android.domain.model.ExtrinsicsPreviewResult
import com.aspflux.android.domain.model.Point2D
import com.aspflux.android.domain.model.QuadDistanceCheckItem
import com.aspflux.android.domain.model.QuadDistanceConfig
import com.aspflux.android.domain.model.QuadDistanceValidationResult
import com.aspflux.android.domain.model.TagWorldConfig
import com.aspflux.android.domain.model.VisualQuadDistanceEstimate
import com.aspflux.android.domain.vision.MetricGeometryMath
import com.aspflux.android.ui.AppMode
import com.aspflux.android.ui.FluxViewModel
import com.aspflux.android.ui.components.CameraHardwareSelector
import com.aspflux.android.ui.components.imageProxyToRotatedBitmap
import java.util.concurrent.Executors

private sealed class PendingMismatchConfirm {
    abstract val validation: QuadDistanceValidationResult
    abstract val confirmLabel: String

    data class ApplyQuad(
        val distances: QuadDistanceConfig,
        override val validation: QuadDistanceValidationResult
    ) : PendingMismatchConfirm() {
        override val confirmLabel: String = "确认无误，继续保存"
    }

    data class LockExtrinsics(
        override val validation: QuadDistanceValidationResult
    ) : PendingMismatchConfirm() {
        override val confirmLabel: String = "确认无误，继续锁定"
    }

    data class SaveConfig(
        override val validation: QuadDistanceValidationResult
    ) : PendingMismatchConfirm() {
        override val confirmLabel: String = "确认无误，继续保存"
    }
}

@Composable
fun ExtrinsicsCalibrationScreen(
    viewModel: FluxViewModel,
    hasCameraPermission: Boolean,
    onRequestPermissions: () -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val config by viewModel.config.collectAsState()
    val previewResult by viewModel.extrinsicsPreviewResult.collectAsState()
    val lockProgress by viewModel.extrinsicsLockProgress.collectAsState()

    var showConfigDrawer by remember { mutableStateOf(false) }
    var pendingConfirm by remember { mutableStateOf<PendingMismatchConfirm?>(null) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

    val hasIntrinsics = config.cameraIntrinsics != null
    val visualDistances = previewResult?.visualDistances
    val activeQuadDistances = remember(config.referenceTags) {
        MetricGeometryMath.quadDistancesFromReferenceTags(config.referenceTags)
    }
    val activeConfigValidation = remember(activeQuadDistances, visualDistances) {
        val q = activeQuadDistances
        val v = visualDistances
        if (q != null && v != null) {
            MetricGeometryMath.validateQuadDistancesAgainstVisual(q, v)
        } else {
            null
        }
    }

    LaunchedEffect(config.tagFamily) {
        if (config.tagFamily != AprilTagFamily.APRILTAG_16h5) {
            viewModel.updateConfigLive { it.copy(tagFamily = AprilTagFamily.APRILTAG_16h5) }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.cancelLockExtrinsics()
            analysisExecutor.shutdown()
        }
    }

    if (!hasCameraPermission) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("需要相机权限以实时验证 AprilTag 外参标定", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(12.dp))
                Button(onClick = onRequestPermissions) {
                    Text("授予相机权限")
                }
            }
        }
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 1. Live Camera Preview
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
                                    viewModel.onExtrinsicsPreviewFrame(bmp)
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
                    }
                }, ContextCompat.getMainExecutor(ctx))
                previewView
            }
        )

        // 2. Live AprilTag Detection & Quad Edge Overlay
        ExtrinsicsTagOverlay(
            result = previewResult,
            referenceTags = config.referenceTags,
            modifier = Modifier.fillMaxSize()
        )

        // 3. Top Status Pills
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp, start = 16.dp, end = 16.dp)
        ) {
            val calib = previewResult?.calibration
            val hasMismatchWarning = activeConfigValidation?.hasWarning == true
            val pillColor = when {
                !hasIntrinsics -> Color(0xDDDC2626)
                hasMismatchWarning -> Color(0xDDDC2626)
                calib?.isCalibrated == true -> Color(0xCC16A34A)
                else -> Color(0xCCEA580C)
            }
            val pillText = when {
                !hasIntrinsics -> "未标定相机内参 · 请先完成内参标定"
                hasMismatchWarning -> {
                    val v = activeConfigValidation!!
                    "中心距与视觉推算偏差 >5% (${v.mismatchedItems.size}条边超差，最大 ${"%.1f".format(v.maxRelativeError * 100.0)}%)"
                }
                else -> "${config.tagFamily.displayName} · ${calib?.message ?: "等待画面中的 4 个 AprilTag..."}"
            }
            Surface(
                color = pillColor,
                shape = RoundedCornerShape(20.dp)
            ) {
                Text(
                    text = pillText,
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            if (!hasIntrinsics) {
                Button(
                    onClick = { viewModel.switchMode(AppMode.INTRINSICS_CALIBRATION) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEA580C))
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("前往相机内参标定")
                }
            } else if (lockProgress.isCollecting) {
                Surface(
                    color = Color(0xDD0284C7),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text(
                        text = "正在多帧采集锁定外参: ${lockProgress.collectedFrames}/${lockProgress.targetFrames} 帧，请保持画面稳定...",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp)
                    )
                }
            } else {
                val locked = config.lockedExtrinsics
                if (locked != null) {
                    val scaleNote = locked.tagEdgeScaleErrorMm?.let {
                        " · 自检 ±${"%.2f".format(it)}mm"
                    } ?: ""
                    Surface(
                        color = Color(0xCC0F766E),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Text(
                            text = "已锁定兜底外参 (${locked.imageWidth}×${locked.imageHeight} · ${locked.sampleFrames}帧均值$scaleNote)",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }

        // 4. Bottom Semi-transparent Config Drawer & Action Bar
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0xE00F172A))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (showConfigDrawer) {
                ExtrinsicsConfigDrawerContent(
                    viewModel = viewModel,
                    tagSizeMm = config.tagSizeMm,
                    referenceTags = config.referenceTags,
                    quadDistances = config.quadDistances,
                    hasIntrinsics = hasIntrinsics,
                    visualDistances = visualDistances,
                    hasLockedExtrinsics = config.lockedExtrinsics != null,
                    detectedTagCount = previewResult?.detectedTags?.distinctBy { it.tagId }?.size ?: 0,
                    onNavigateToIntrinsics = { viewModel.switchMode(AppMode.INTRINSICS_CALIBRATION) },
                    onRequestApplyQuad = { quad, validation ->
                        if (validation.hasWarning) {
                            pendingConfirm = PendingMismatchConfirm.ApplyQuad(quad, validation)
                        } else {
                            viewModel.applyQuadDistancesAndSave(quad)
                        }
                    }
                )
                HorizontalDivider(color = Color(0xFF334155))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { showConfigDrawer = !showConfigDrawer },
                    modifier = Modifier.weight(1.1f)
                ) {
                    Icon(
                        imageVector = if (showConfigDrawer) Icons.Default.ExpandMore else Icons.Default.Tune,
                        contentDescription = null
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (showConfigDrawer) "收起" else "配置")
                    if (!showConfigDrawer) {
                        Spacer(Modifier.width(2.dp))
                        Icon(Icons.Default.ExpandLess, contentDescription = null)
                    }
                }

                val isCalibReady = previewResult?.calibration?.isCalibrated == true && visualDistances != null
                Button(
                    onClick = {
                        if (lockProgress.isCollecting) {
                            viewModel.cancelLockExtrinsics()
                        } else if (activeConfigValidation?.hasWarning == true) {
                            pendingConfirm = PendingMismatchConfirm.LockExtrinsics(activeConfigValidation)
                        } else {
                            viewModel.startLockExtrinsics(targetFrames = 10)
                        }
                    },
                    enabled = lockProgress.isCollecting || (hasIntrinsics && isCalibReady),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (lockProgress.isCollecting) Color(0xFFDC2626) else Color(0xFF0D9488)
                    ),
                    modifier = Modifier.weight(1.3f)
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        when {
                            lockProgress.isCollecting -> "取消 (${lockProgress.collectedFrames}/${lockProgress.targetFrames})"
                            config.lockedExtrinsics != null -> "重新锁定"
                            else -> "锁定外参"
                        }
                    )
                }

                Button(
                    onClick = {
                        if (activeConfigValidation?.hasWarning == true) {
                            pendingConfirm = PendingMismatchConfirm.SaveConfig(activeConfigValidation)
                        } else {
                            viewModel.saveCurrentConfig()
                        }
                    },
                    enabled = hasIntrinsics,
                    modifier = Modifier.weight(0.95f)
                ) {
                    Icon(Icons.Default.Save, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("保存")
                }
            }
        }
    }

    val confirm = pendingConfirm
    if (confirm != null) {
        DistanceMismatchConfirmDialog(
            validation = confirm.validation,
            tagSizeMm = config.tagSizeMm,
            confirmLabel = confirm.confirmLabel,
            onDismiss = { pendingConfirm = null },
            onConfirm = {
                pendingConfirm = null
                when (confirm) {
                    is PendingMismatchConfirm.ApplyQuad -> viewModel.applyQuadDistancesAndSave(confirm.distances)
                    is PendingMismatchConfirm.LockExtrinsics -> viewModel.startLockExtrinsics(targetFrames = 10)
                    is PendingMismatchConfirm.SaveConfig -> viewModel.saveCurrentConfig()
                }
            }
        )
    }
}

@Composable
private fun ExtrinsicsConfigDrawerContent(
    viewModel: FluxViewModel,
    tagSizeMm: Double,
    referenceTags: List<TagWorldConfig>,
    quadDistances: QuadDistanceConfig?,
    hasIntrinsics: Boolean,
    visualDistances: VisualQuadDistanceEstimate?,
    hasLockedExtrinsics: Boolean,
    detectedTagCount: Int,
    onNavigateToIntrinsics: () -> Unit,
    onRequestApplyQuad: (QuadDistanceConfig, QuadDistanceValidationResult) -> Unit
) {
    val initialQuad = quadDistances ?: QuadDistanceConfig()
    var s01Text by remember(quadDistances) { mutableStateOf(formatNum(initialQuad.side01Mm)) }
    var s12Text by remember(quadDistances) { mutableStateOf(formatNum(initialQuad.side12Mm)) }
    var s23Text by remember(quadDistances) { mutableStateOf(formatNum(initialQuad.side23Mm)) }
    var s30Text by remember(quadDistances) { mutableStateOf(formatNum(initialQuad.side30Mm)) }
    var d02Text by remember(quadDistances) { mutableStateOf(formatNum(initialQuad.diag02Mm)) }
    var d13Text by remember(quadDistances) { mutableStateOf(initialQuad.diag13Mm?.let { formatNum(it) } ?: "") }
    var tagSizeText by remember(tagSizeMm) { mutableStateOf(formatNum(tagSizeMm)) }

    val id0 = referenceTags.getOrNull(0)?.tagId ?: 0
    val id1 = referenceTags.getOrNull(1)?.tagId ?: 1
    val id2 = referenceTags.getOrNull(2)?.tagId ?: 2
    val id3 = referenceTags.getOrNull(3)?.tagId ?: 3

    val parsedQuad = remember(s01Text, s12Text, s23Text, s30Text, d02Text, d13Text) {
        val v01 = s01Text.toDoubleOrNull()
        val v12 = s12Text.toDoubleOrNull()
        val v23 = s23Text.toDoubleOrNull()
        val v30 = s30Text.toDoubleOrNull()
        val v02 = d02Text.toDoubleOrNull()
        val v13 = if (d13Text.isBlank()) null else d13Text.toDoubleOrNull()
        if (v01 != null && v12 != null && v23 != null && v30 != null && v02 != null &&
            (d13Text.isBlank() || v13 != null)
        ) {
            QuadDistanceConfig(v01, v12, v23, v30, v02, v13)
        } else {
            null
        }
    }
    val liveTrilateration = remember(parsedQuad) {
        parsedQuad?.let { MetricGeometryMath.solveQuadFromDistances(it) }
    }
    val liveValidation = remember(parsedQuad, visualDistances) {
        if (parsedQuad != null && visualDistances != null) {
            MetricGeometryMath.validateQuadDistancesAgainstVisual(parsedQuad, visualDistances)
        } else {
            null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 440.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!hasIntrinsics) {
            Surface(
                color = Color(0x55DC2626),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "未标定相机内参，无法通过 Tag 边长反算中心距校验。请先完成相机内参标定后再保存或锁定外参。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFCA5A5)
                    )
                    Button(
                        onClick = onNavigateToIntrinsics,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEA580C)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("前往相机内参标定")
                    }
                }
            }
        }

        // 1. Tag physical size (fixed AprilTag 16h5)
        Text(
            text = "1. AprilTag 打印边长（固定字典 16h5，用于视觉反算中心距校验）",
            style = MaterialTheme.typography.titleSmall,
            color = Color.White
        )
        OutlinedTextField(
            value = tagSizeText,
            onValueChange = { txt ->
                tagSizeText = txt
                txt.toDoubleOrNull()?.takeIf { it > 0.0 }?.let { sz ->
                    viewModel.updateConfigLive { it.copy(tagSizeMm = sz) }
                }
            },
            label = { Text("单个 Tag 黑色外框边长 (mm)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        HorizontalDivider(color = Color(0xFF334155))

        // 2. Bind 4 Tag IDs from live camera
        Text(
            text = "2. 绑定画面中的 4 个 Tag ID（顺时针：左上→右上→右下→左下）",
            style = MaterialTheme.typography.titleSmall,
            color = Color.White
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "当前顺序: ID $id0 → ID $id1 → ID $id2 → ID $id3",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF94A3B8)
            )
        }
        OutlinedButton(
            onClick = { viewModel.bindDetectedTagIdsFromPreview() },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.CenterFocusStrong, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text("一键识别并绑定画面中的 4 个 Tag (当前检出 $detectedTagCount 个)")
        }

        HorizontalDivider(color = Color(0xFF334155))

        // 3. 6-distance ruler trilateration + visual PnP cross-check
        Text(
            text = "3. 尺子量中心距反算坐标（4 条边 + 2 条对角线，单位 mm）",
            style = MaterialTheme.typography.titleSmall,
            color = Color.White
        )
        OutlinedButton(
            onClick = {
                val vd = visualDistances?.distances ?: return@OutlinedButton
                s01Text = "%.1f".format(vd.side01Mm)
                s12Text = "%.1f".format(vd.side12Mm)
                s23Text = "%.1f".format(vd.side23Mm)
                s30Text = "%.1f".format(vd.side30Mm)
                d02Text = "%.1f".format(vd.diag02Mm)
                d13Text = vd.diag13Mm?.let { "%.1f".format(it) } ?: ""
            },
            enabled = hasIntrinsics && visualDistances != null,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.AutoFixHigh, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(
                if (visualDistances != null) {
                    "填入视觉估算值（基于 ${formatNum(tagSizeMm)}mm Tag）"
                } else if (!hasIntrinsics) {
                    "填入视觉估算值（需先标定相机内参）"
                } else {
                    "填入视觉估算值（请先将 4 个已绑定 Tag 置于画面内）"
                }
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            DistanceInputField(
                value = s01Text,
                onValueChange = { s01Text = it },
                label = "上边 $id0↔$id1",
                checkItem = liveValidation?.findByKey("side01"),
                visualMmFallback = visualDistances?.distances?.side01Mm,
                hasIntrinsics = hasIntrinsics,
                modifier = Modifier.weight(1f)
            )
            DistanceInputField(
                value = s12Text,
                onValueChange = { s12Text = it },
                label = "右边 $id1↔$id2",
                checkItem = liveValidation?.findByKey("side12"),
                visualMmFallback = visualDistances?.distances?.side12Mm,
                hasIntrinsics = hasIntrinsics,
                modifier = Modifier.weight(1f)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            DistanceInputField(
                value = s23Text,
                onValueChange = { s23Text = it },
                label = "下边 $id2↔$id3",
                checkItem = liveValidation?.findByKey("side23"),
                visualMmFallback = visualDistances?.distances?.side23Mm,
                hasIntrinsics = hasIntrinsics,
                modifier = Modifier.weight(1f)
            )
            DistanceInputField(
                value = s30Text,
                onValueChange = { s30Text = it },
                label = "左边 $id3↔$id0",
                checkItem = liveValidation?.findByKey("side30"),
                visualMmFallback = visualDistances?.distances?.side30Mm,
                hasIntrinsics = hasIntrinsics,
                modifier = Modifier.weight(1f)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            DistanceInputField(
                value = d02Text,
                onValueChange = { d02Text = it },
                label = "对角 $id0↔$id2",
                checkItem = liveValidation?.findByKey("diag02"),
                visualMmFallback = visualDistances?.distances?.diag02Mm,
                hasIntrinsics = hasIntrinsics,
                modifier = Modifier.weight(1f)
            )
            DistanceInputField(
                value = d13Text,
                onValueChange = { d13Text = it },
                label = "对角 $id1↔$id3 (校验)",
                checkItem = liveValidation?.findByKey("diag13"),
                visualMmFallback = visualDistances?.distances?.diag13Mm,
                hasIntrinsics = hasIntrinsics,
                modifier = Modifier.weight(1f)
            )
        }

        val statusText: String
        val statusColor: Color
        if (liveTrilateration != null) {
            if (liveTrilateration.hasRedundantCheck) {
                val rms = liveTrilateration.rmsResidualMm
                statusText = "6距几何自洽残差: ${"%.2f".format(rms)} mm (最大 ${"%.2f".format(liveTrilateration.maxResidualMm)} mm)"
                statusColor = if (rms <= 1.5) Color(0xFF4ADE80) else Color(0xFFFB923C)
            } else {
                statusText = "5距定解有效（建议补充第 2 条对角线进行几何校验）"
                statusColor = Color(0xFF38BDF8)
            }
        } else {
            statusText = "当前距离无法构成平面四边形，请检查尺子读数"
            statusColor = Color(0xFFF87171)
        }
        Text(
            text = statusText,
            style = MaterialTheme.typography.bodySmall,
            color = statusColor
        )

        val visualStatusText: String
        val visualStatusColor: Color
        when {
            !hasIntrinsics -> {
                visualStatusText = "需先完成相机内参标定后才能进行视觉中心距校验"
                visualStatusColor = Color(0xFFF87171)
            }
            visualDistances == null -> {
                visualStatusText = "请将 4 个已绑定 Tag 同时置于画面内以完成视觉中心距校验"
                visualStatusColor = Color(0xFFFB923C)
            }
            liveValidation == null -> {
                visualStatusText = "请输入完整的 5 或 6 条中心距数值"
                visualStatusColor = Color(0xFF94A3B8)
            }
            liveValidation.hasWarning -> {
                val maxPct = liveValidation.maxRelativeError * 100.0
                visualStatusText = "警告：${liveValidation.mismatchedItems.size} 条中心距与视觉推算偏差超过 5%（最大 ${"%.1f".format(maxPct)}%），请核对输入"
                visualStatusColor = Color(0xFFF87171)
            }
            else -> {
                val maxPct = liveValidation.maxRelativeError * 100.0
                visualStatusText = "视觉中心距校验通过（最大偏差 ${"%.1f".format(maxPct)}% ≤ 5%）"
                visualStatusColor = Color(0xFF4ADE80)
            }
        }
        Text(
            text = visualStatusText,
            style = MaterialTheme.typography.bodySmall,
            color = visualStatusColor
        )

        Button(
            onClick = {
                val quad = parsedQuad
                val validation = liveValidation
                if (quad != null && validation != null) {
                    onRequestApplyQuad(quad, validation)
                }
            },
            enabled = hasIntrinsics && liveTrilateration != null && parsedQuad != null && liveValidation != null,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Straighten, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text("反算 4 点坐标并保存")
        }

        HorizontalDivider(color = Color(0xFF334155))

        // 4. Direct reference tag ID & coordinate fine-tuning
        Text(
            text = "4. 当前 4 个参考 Tag 坐标 (mm)（可手动微调 ID / X / Y）",
            style = MaterialTheme.typography.titleSmall,
            color = Color.White
        )
        val cornerLabels = listOf("左上", "右上", "右下", "左下")
        referenceTags.forEachIndexed { idx, tagCfg ->
            ExtrinsicsTagCoordinateRow(
                cornerLabel = cornerLabels.getOrElse(idx) { "#$idx" },
                tag = tagCfg,
                onChanged = { updated ->
                    viewModel.updateConfigLive { c ->
                        val mutable = c.referenceTags.toMutableList()
                        mutable[idx] = updated
                        c.copy(referenceTags = mutable)
                    }
                }
            )
        }

        if (hasLockedExtrinsics) {
            HorizontalDivider(color = Color(0xFF334155))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = { viewModel.clearLockedExtrinsics() },
                    colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFF87171))
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("清除已锁定的兜底外参")
                }
            }
        }
    }
}

@Composable
private fun ExtrinsicsTagOverlay(
    result: ExtrinsicsPreviewResult?,
    referenceTags: List<TagWorldConfig>,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        if (result == null || result.imageWidth <= 0 || result.imageHeight <= 0) return@Canvas

        val imgW = result.imageWidth.toFloat()
        val imgH = result.imageHeight.toFloat()
        val scale = minOf(size.width / imgW, size.height / imgH)
        val offsetX = (size.width - imgW * scale) * 0.5f
        val offsetY = (size.height - imgH * scale) * 0.5f

        fun mapPt(pt: Point2D): Offset = Offset(
            x = offsetX + pt.x.toFloat() * scale,
            y = offsetY + pt.y.toFloat() * scale
        )

        val matchedIds = result.calibration.matchedTagIds.toSet()
        val textPaint = android.graphics.Paint().apply {
            color = android.graphics.Color.WHITE
            textSize = 36f
            isAntiAlias = true
            isFakeBoldText = true
            setShadowLayer(4f, 1f, 1f, android.graphics.Color.BLACK)
        }
        val edgePaint = android.graphics.Paint().apply {
            color = android.graphics.Color.rgb(125, 211, 252)
            textSize = 28f
            isAntiAlias = true
            isFakeBoldText = true
            setShadowLayer(4f, 1f, 1f, android.graphics.Color.BLACK)
        }

        // Draw connecting quad edges & diagonals for the 4 configured reference tags
        val detectedById = result.detectedTags.associateBy { it.tagId }
        val orderedCenters = referenceTags.take(4).mapNotNull { ref ->
            detectedById[ref.tagId]?.let { ref.tagId to mapPt(it.centerPx) }
        }
        if (orderedCenters.size == 4) {
            val edgePairs = listOf(
                0 to 1, 1 to 2, 2 to 3, 3 to 0
            )
            for ((i, j) in edgePairs) {
                val (idA, ptA) = orderedCenters[i]
                val (idB, ptB) = orderedCenters[j]
                drawLine(
                    color = Color(0xAA38BDF8),
                    start = ptA,
                    end = ptB,
                    strokeWidth = 3.5f
                )
                val midX = (ptA.x + ptB.x) * 0.5f
                val midY = (ptA.y + ptB.y) * 0.5f
                drawContext.canvas.nativeCanvas.drawText("$idA↔$idB", midX - 24f, midY - 8f, edgePaint)
            }
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f)
            val diagPairs = listOf(0 to 2, 1 to 3)
            for ((i, j) in diagPairs) {
                val (_, ptA) = orderedCenters[i]
                val (_, ptB) = orderedCenters[j]
                drawLine(
                    color = Color(0x88FACC15),
                    start = ptA,
                    end = ptB,
                    strokeWidth = 2.5f,
                    pathEffect = dashEffect
                )
            }
        }

        for (tag in result.detectedTags) {
            val matched = tag.tagId in matchedIds
            val tagColor = if (matched) Color(0xFF4ADE80) else Color(0xFFFB923C)
            if (tag.cornersPx.size == 4) {
                val path = Path().apply {
                    val p0 = mapPt(tag.cornersPx[0])
                    moveTo(p0.x, p0.y)
                    for (i in 1 until 4) {
                        val p = mapPt(tag.cornersPx[i])
                        lineTo(p.x, p.y)
                    }
                    close()
                }
                drawPath(path, color = tagColor, style = Stroke(width = 4.5f))
            }
            val center = mapPt(tag.centerPx)
            drawCircle(color = tagColor, radius = 7f, center = center)
            drawContext.canvas.nativeCanvas.drawText(
                "ID ${tag.tagId}",
                center.x + 12f,
                (center.y - 10f).coerceAtLeast(40f),
                textPaint
            )
        }
    }
}

@Composable
private fun ExtrinsicsTagCoordinateRow(
    cornerLabel: String,
    tag: TagWorldConfig,
    onChanged: (TagWorldConfig) -> Unit
) {
    var idText by remember(tag.tagId) { mutableStateOf(tag.tagId.toString()) }
    var xText by remember(tag.tagId, tag.centerXMm) { mutableStateOf(formatNum(tag.centerXMm)) }
    var yText by remember(tag.tagId, tag.centerYMm) { mutableStateOf(formatNum(tag.centerYMm)) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = cornerLabel,
            style = MaterialTheme.typography.labelMedium,
            color = Color(0xFF94A3B8),
            modifier = Modifier.width(30.dp)
        )
        OutlinedTextField(
            value = idText,
            onValueChange = { txt ->
                idText = txt
                txt.toIntOrNull()?.takeIf { it >= 0 }?.let { onChanged(tag.copy(tagId = it)) }
            },
            label = { Text("ID") },
            singleLine = true,
            modifier = Modifier.weight(0.65f)
        )
        OutlinedTextField(
            value = xText,
            onValueChange = { txt ->
                xText = txt
                txt.toDoubleOrNull()?.let { onChanged(tag.copy(centerXMm = it)) }
            },
            label = { Text("X (mm)") },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
        OutlinedTextField(
            value = yText,
            onValueChange = { txt ->
                yText = txt
                txt.toDoubleOrNull()?.let { onChanged(tag.copy(centerYMm = it)) }
            },
            label = { Text("Y (mm)") },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun DistanceInputField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    checkItem: QuadDistanceCheckItem?,
    visualMmFallback: Double?,
    hasIntrinsics: Boolean,
    modifier: Modifier = Modifier
) {
    val isError = checkItem?.exceedsThreshold == true
    val hintText = when {
        checkItem != null -> {
            val signedPct = (checkItem.diffMm / checkItem.visualMm.coerceAtLeast(1e-6)) * 100.0
            val sign = if (signedPct >= 0.0) "+" else ""
            "视觉≈${"%.1f".format(checkItem.visualMm)} (${sign}${"%.1f".format(signedPct)}%)"
        }
        visualMmFallback != null -> "视觉≈${"%.1f".format(visualMmFallback)} mm"
        !hasIntrinsics -> "需先标定内参"
        else -> "等待4Tag同框"
    }
    val hintColor = when {
        isError -> Color(0xFFF87171)
        checkItem != null -> Color(0xFF94A3B8)
        else -> Color(0xFF64748B)
    }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        isError = isError,
        supportingText = {
            Text(
                text = hintText,
                color = hintColor,
                style = MaterialTheme.typography.labelSmall
            )
        },
        singleLine = true,
        modifier = modifier
    )
}

@Composable
private fun DistanceMismatchConfirmDialog(
    validation: QuadDistanceValidationResult,
    tagSizeMm: Double,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = Color(0xFFEA580C)
            )
        },
        title = { Text("中心距与视觉推算偏差超过 5%") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "以下中心距与基于 ${formatNum(tagSizeMm)} mm Tag 的视觉推算结果存在较大差异：",
                    style = MaterialTheme.typography.bodySmall
                )
                for (item in validation.mismatchedItems) {
                    val signedPct = (item.diffMm / item.visualMm.coerceAtLeast(1e-6)) * 100.0
                    val sign = if (signedPct >= 0.0) "+" else ""
                    Text(
                        text = "• ${item.label}：输入 ${"%.1f".format(item.inputMm)} mm / 视觉 ${"%.1f".format(item.visualMm)} mm（${sign}${"%.1f".format(signedPct)}%）",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFDC2626)
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "请核对：① 尺子测量的中心距读数；② 单个 Tag 黑色外框边长（当前 ${formatNum(tagSizeMm)} mm）；③ 4 个 Tag ID 的顺时针绑定顺序。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFDC2626))
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            Button(onClick = onDismiss) {
                Text("返回修改")
            }
        }
    )
}

private fun formatNum(value: Double): String {
    val rounded = kotlin.math.round(value * 100.0) / 100.0
    return if (rounded == rounded.toLong().toDouble()) {
        rounded.toLong().toString()
    } else {
        "%.2f".format(rounded)
    }
}
