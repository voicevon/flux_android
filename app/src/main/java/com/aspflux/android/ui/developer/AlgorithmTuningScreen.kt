package com.aspflux.android.ui.developer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.CenterFocusWeak
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.aspflux.android.domain.model.AlgorithmConfig
import com.aspflux.android.domain.model.DebugStage
import com.aspflux.android.domain.model.DiameterMeasureMode
import com.aspflux.android.ui.FluxViewModel
import kotlin.math.roundToInt

private enum class TuningParam {
    H_MIN,
    H_MAX,
    S_MIN,
    V_MIN,
    LAB_FILTER,
    MORPH_CLOSE,
    MORPH_OPEN,
    DIAMETER
}

@Composable
fun AlgorithmTuningScreen(viewModel: FluxViewModel) {
    val config by viewModel.config.collectAsState()
    val uris by viewModel.devImageUris.collectAsState()
    val currentIndex by viewModel.devCurrentIndex.collectAsState()
    val sourceBitmap by viewModel.devSourceBitmap.collectAsState()
    val devResult by viewModel.devResult.collectAsState()
    val selectedStage by viewModel.selectedDebugStage.collectAsState()
    val isBusy by viewModel.devBusy.collectAsState()

    var showTuningOverlay by remember { mutableStateOf(true) }
    var activeParam by remember { mutableStateOf<TuningParam?>(null) }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }

    val pickImagesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { picked ->
        if (picked.isNotEmpty()) {
            zoomScale = 1f
            panOffset = Offset.Zero
            viewModel.setDevOfflineUris(picked)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // 1. Full-screen Zoomable & Pannable Image Canvas
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        zoomScale = (zoomScale * zoom).coerceIn(1f, 6f)
                        panOffset = if (zoomScale > 1f) panOffset + pan else Offset.Zero
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val displayBitmap = devResult?.debugBitmaps?.get(selectedStage) ?: sourceBitmap
            if (displayBitmap != null) {
                Image(
                    bitmap = displayBitmap.asImageBitmap(),
                    contentDescription = selectedStage.label,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = zoomScale,
                            scaleY = zoomScale,
                            translationX = panOffset.x,
                            translationY = panOffset.y
                        )
                )
            } else {
                Text(
                    text = "点击左上角「导入离线图」选择单张或多张照片开始过程检验与调参",
                    color = Color.LightGray,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(28.dp)
                )
            }
        }

        // 2. Top Semi-transparent Floating Toolbar + Stage Selector
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(Color(0xB80F172A))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Button(
                    onClick = { pickImagesLauncher.launch(arrayOf("image/*")) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("导入离线图", style = MaterialTheme.typography.labelLarge)
                }

                if (uris.size > 1) {
                    IconButton(
                        onClick = { viewModel.stepDevImage(-1) },
                        enabled = currentIndex > 0,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(Icons.Default.ChevronLeft, contentDescription = "上一张", tint = Color.White)
                    }
                    Text(
                        text = "${currentIndex + 1}/${uris.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White
                    )
                    IconButton(
                        onClick = { viewModel.stepDevImage(1) },
                        enabled = currentIndex < uris.lastIndex,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(Icons.Default.ChevronRight, contentDescription = "下一张", tint = Color.White)
                    }
                }

                Spacer(Modifier.weight(1f))

                if (zoomScale > 1.05f) {
                    IconButton(
                        onClick = {
                            zoomScale = 1f
                            panOffset = Offset.Zero
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.Default.CenterFocusWeak,
                            contentDescription = "重置缩放",
                            tint = Color.White
                        )
                    }
                }

                IconButton(
                    onClick = { viewModel.captureCurrentDevSample() },
                    enabled = sourceBitmap != null && devResult != null,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        Icons.Default.BookmarkAdded,
                        contentDescription = "采样本",
                        tint = if (sourceBitmap != null && devResult != null) Color.White else Color(0xFF64748B)
                    )
                }

                IconButton(
                    onClick = { viewModel.saveCurrentConfig() },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        Icons.Default.Save,
                        contentDescription = "保存当前参数为默认",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                IconButton(
                    onClick = {
                        showTuningOverlay = !showTuningOverlay
                        if (!showTuningOverlay) activeParam = null
                    },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        Icons.Default.Tune,
                        contentDescription = "显示/隐藏调参条",
                        tint = if (showTuningOverlay) MaterialTheme.colorScheme.primary else Color.White
                    )
                }
            }

            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(DebugStage.entries) { stage ->
                    FilterChip(
                        selected = selectedStage == stage,
                        onClick = { viewModel.selectDebugStage(stage) },
                        label = { Text(stage.label, style = MaterialTheme.typography.labelMedium) }
                    )
                }
            }

            if (isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }

        // 3. Bottom Lightroom-style Semi-transparent Single-Slider Tuning Bar
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
        ) {
            // Single-parameter floating semi-transparent slider card
            val currentParam = activeParam
            if (showTuningOverlay && currentParam != null) {
                Surface(
                    color = Color(0xCC0F172A),
                    shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                ) {
                    SingleParamControlCard(
                        param = currentParam,
                        config = config,
                        onUpdate = { viewModel.updateConfigLive(it) },
                        onClose = { activeParam = null }
                    )
                }
            }

            // Compact telemetry bar
            val res = devResult
            if (res != null) {
                Surface(
                    color = Color(0xB80F172A),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val t = res.timings
                    Text(
                        text = "${res.calibration.message} | 检出 ${res.spears.size} 根 | " +
                            "总耗时 ${t.totalMs}ms (Tag:${t.aprilTagMs} Seg:${t.segmentationMs} Geo:${t.geometryMs})",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            // Parameter pills strip
            if (showTuningOverlay) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xCC0F172A))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(TuningParam.entries) { param ->
                        val isSelected = activeParam == param
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                activeParam = if (isSelected) null else param
                            },
                            label = {
                                Text(
                                    text = paramPillLabel(param, config),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}

private fun paramPillLabel(param: TuningParam, config: AlgorithmConfig): String = when (param) {
    TuningParam.H_MIN -> "H最小 ${config.greenHMin}"
    TuningParam.H_MAX -> "H最大 ${config.greenHMax}"
    TuningParam.S_MIN -> "S最小 ${config.greenSMin}"
    TuningParam.V_MIN -> "V最小 ${config.greenVMin}"
    TuningParam.LAB_FILTER -> if (config.enableLabGreenFilter) "LAB ${config.greenLabAMax}" else "LAB 关"
    TuningParam.MORPH_CLOSE -> "闭核 ${config.morphCloseKernel}"
    TuningParam.MORPH_OPEN -> "开核 ${config.morphOpenKernel}"
    TuningParam.DIAMETER -> if (config.diameterMode == DiameterMeasureMode.RATIO_ALONG_EFFECTIVE) {
        "直径 ${"%.2f".format(config.diameterRatio)}"
    } else {
        "直径 ${"%.0f".format(config.diameterOffsetMm)}mm"
    }
}

@Composable
private fun SingleParamControlCard(
    param: TuningParam,
    config: AlgorithmConfig,
    onUpdate: ((AlgorithmConfig) -> AlgorithmConfig) -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        when (param) {
            TuningParam.H_MIN -> {
                SingleIntSliderBody(
                    title = "H 最小 (0–179)",
                    value = config.greenHMin,
                    range = 0..179,
                    onValueChange = { v -> onUpdate { it.copy(greenHMin = v.coerceAtMost(it.greenHMax)) } },
                    onClose = onClose
                )
            }
            TuningParam.H_MAX -> {
                SingleIntSliderBody(
                    title = "H 最大 (0–179)",
                    value = config.greenHMax,
                    range = 0..179,
                    onValueChange = { v -> onUpdate { it.copy(greenHMax = v.coerceAtLeast(it.greenHMin)) } },
                    onClose = onClose
                )
            }
            TuningParam.S_MIN -> {
                SingleIntSliderBody(
                    title = "S 最小 (0–255)",
                    value = config.greenSMin,
                    range = 0..255,
                    onValueChange = { v -> onUpdate { it.copy(greenSMin = v) } },
                    onClose = onClose
                )
            }
            TuningParam.V_MIN -> {
                SingleIntSliderBody(
                    title = "V 最小 (0–255)",
                    value = config.greenVMin,
                    range = 0..255,
                    onValueChange = { v -> onUpdate { it.copy(greenVMin = v) } },
                    onClose = onClose
                )
            }
            TuningParam.LAB_FILTER -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(
                            checked = config.enableLabGreenFilter,
                            onCheckedChange = { checked -> onUpdate { it.copy(enableLabGreenFilter = checked) } }
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "LAB a* 绿白分界滤波",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White
                        )
                    }
                    IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "收起", tint = Color(0xFF94A3B8))
                    }
                }
                if (config.enableLabGreenFilter) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("a* 上限 (<128 越绿)", style = MaterialTheme.typography.bodySmall, color = Color(0xFFCBD5E1))
                        Text(config.greenLabAMax.toString(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(
                        value = config.greenLabAMax.toFloat(),
                        onValueChange = { v -> onUpdate { it.copy(greenLabAMax = v.roundToInt()) } },
                        valueRange = 90f..135f
                    )
                }
            }
            TuningParam.MORPH_CLOSE -> {
                SingleIntSliderBody(
                    title = "形态学闭运算核 (1–21)",
                    value = config.morphCloseKernel,
                    range = 1..21,
                    onValueChange = { v -> onUpdate { it.copy(morphCloseKernel = v) } },
                    onClose = onClose
                )
            }
            TuningParam.MORPH_OPEN -> {
                SingleIntSliderBody(
                    title = "形态学开运算核 (1–21)",
                    value = config.morphOpenKernel,
                    range = 1..21,
                    onValueChange = { v -> onUpdate { it.copy(morphOpenKernel = v) } },
                    onClose = onClose
                )
            }
            TuningParam.DIAMETER -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "直径采样位置",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White
                    )
                    IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "收起", tint = Color(0xFF94A3B8))
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(DiameterMeasureMode.entries) { mode ->
                        FilterChip(
                            selected = config.diameterMode == mode,
                            onClick = { onUpdate { it.copy(diameterMode = mode) } },
                            label = { Text(mode.displayName, style = MaterialTheme.typography.labelMedium) }
                        )
                    }
                }
                if (config.diameterMode == DiameterMeasureMode.RATIO_ALONG_EFFECTIVE) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("有效段比例", style = MaterialTheme.typography.bodySmall, color = Color(0xFFCBD5E1))
                        Text("${"%.2f".format(config.diameterRatio)}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(
                        value = config.diameterRatio.toFloat(),
                        onValueChange = { v -> onUpdate { it.copy(diameterRatio = v.toDouble()) } },
                        valueRange = 0.05f..0.95f
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("偏移距离", style = MaterialTheme.typography.bodySmall, color = Color(0xFFCBD5E1))
                        Text("${"%.1f".format(config.diameterOffsetMm)} mm", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(
                        value = config.diameterOffsetMm.toFloat(),
                        onValueChange = { v -> onUpdate { it.copy(diameterOffsetMm = v.toDouble()) } },
                        valueRange = 5f..200f
                    )
                }
            }
        }
    }
}

@Composable
private fun SingleIntSliderBody(
    title: String,
    value: Int,
    range: IntRange,
    onValueChange: (Int) -> Unit,
    onClose: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = Color.White)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = value.toString(),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Default.Close, contentDescription = "收起", tint = Color(0xFF94A3B8))
            }
        }
    }
    Slider(
        value = value.toFloat(),
        onValueChange = { onValueChange(it.roundToInt()) },
        valueRange = range.first.toFloat()..range.last.toFloat()
    )
}
