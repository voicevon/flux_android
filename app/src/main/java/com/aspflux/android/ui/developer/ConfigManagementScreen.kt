package com.aspflux.android.ui.developer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aspflux.android.domain.model.DiameterMeasureMode
import com.aspflux.android.ui.AppMode
import com.aspflux.android.ui.FluxViewModel

@Composable
fun ConfigManagementScreen(viewModel: FluxViewModel) {
    val config by viewModel.config.collectAsState()
    var showResetConfirm by remember { mutableStateOf(false) }

    val exportConfigLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) viewModel.exportConfig(uri)
    }

    val importConfigLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importConfig(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Camera Intrinsics Status & Undistortion Toggle
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "相机内参与镜头畸变校正",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )

                val intrinsics = config.cameraIntrinsics
                if (intrinsics != null) {
                    val rmsColor = when {
                        intrinsics.rmsReprojectionErrorPx < 0.5 -> Color(0xFF4ADE80)
                        intrinsics.rmsReprojectionErrorPx < 1.0 -> Color(0xFFFACC15)
                        else -> Color(0xFFF87171)
                    }
                    Text(
                        text = "已标定 · RMS ${"%.3f".format(intrinsics.rmsReprojectionErrorPx)} px " +
                            "(${intrinsics.imageWidth}×${intrinsics.imageHeight}, ${intrinsics.sampleCount} 样本)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = rmsColor,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "fx=${"%.1f".format(intrinsics.fx)}  fy=${"%.1f".format(intrinsics.fy)}  " +
                            "cx=${"%.1f".format(intrinsics.cx)}  cy=${"%.1f".format(intrinsics.cy)}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "启用镜头去畸变预处理",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "对预览、测量与外参检测图像应用 Calib3d.undistort",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = config.enableUndistortion,
                            onCheckedChange = { checked ->
                                viewModel.updateConfigLive { it.copy(enableUndistortion = checked) }
                            }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.importIntrinsicsFromFixedPath() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.FileUpload, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("导入固定内参")
                        }
                        OutlinedButton(
                            onClick = { viewModel.switchMode(AppMode.INTRINSICS_CALIBRATION) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.GridOn, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("重新标定")
                        }
                    }
                } else {
                    Text(
                        text = "尚未标定相机内参。标定后可显著降低广角镜头边缘畸变带来的测距误差。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { viewModel.switchMode(AppMode.INTRINSICS_CALIBRATION) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.GridOn, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("开始内参标定")
                        }
                        OutlinedButton(
                            onClick = { viewModel.importIntrinsicsFromFixedPath() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.FileUpload, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("导入固定内参")
                        }
                    }
                }

                Text(
                    text = "固定内参文件：${viewModel.fixedIntrinsicsJsonPath}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 2. Config Persistence & Import/Export
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "配置保存与导入 / 导出",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )

                Button(
                    onClick = { viewModel.saveCurrentConfig() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Save, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("保存当前参数为默认配置")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { importConfigLauncher.launch(arrayOf("application/json", "*/*")) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.FileUpload, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("导入 JSON")
                    }
                    OutlinedButton(
                        onClick = { exportConfigLauncher.launch("flux_algorithm_config.json") },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.FileDownload, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("导出 JSON")
                    }
                }

                OutlinedButton(
                    onClick = { showResetConfirm = true },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.RestartAlt, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("恢复出厂默认配置")
                }
            }
        }

        // 3. Current Core Parameter Summary
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "当前参数概览",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )

                SummaryRow("HSV 绿色阈值", "H[${config.greenHMin}..${config.greenHMax}] S≥${config.greenSMin} V≥${config.greenVMin}")
                SummaryRow(
                    "LAB a* 滤波",
                    if (config.enableLabGreenFilter) "启用 (a* ≤ ${config.greenLabAMax})" else "关闭"
                )
                SummaryRow("形态学核", "闭运算 ${config.morphCloseKernel} / 开运算 ${config.morphOpenKernel}")
                SummaryRow(
                    "直径采样",
                    if (config.diameterMode == DiameterMeasureMode.RATIO_ALONG_EFFECTIVE) {
                        "${config.diameterMode.displayName} (${"%.2f".format(config.diameterRatio)})"
                    } else {
                        "${config.diameterMode.displayName} (${"%.1f".format(config.diameterOffsetMm)} mm)"
                    }
                )
                SummaryRow("AprilTag 字典", config.tagFamily.displayName)
                val tagCoordsSummary = config.referenceTags.joinToString("\n") { t ->
                    "ID ${t.tagId}: (${t.centerXMm}, ${t.centerYMm}) mm"
                }
                Text(
                    text = tagCoordsSummary,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(Modifier.height(12.dp))
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("确认恢复出厂默认？") },
            text = { Text("此操作会重置所有分割参数、AprilTag 外参坐标以及已保存的相机内参。建议先导出 JSON 备份。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showResetConfirm = false
                        viewModel.resetConfigDefaults()
                    }
                ) {
                    Text("确认重置", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium
        )
    }
}
