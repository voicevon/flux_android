package com.aspflux.android.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aspflux.android.data.bluetooth.BluetoothConnectionState
import com.aspflux.android.data.bluetooth.BluetoothTransportType
import com.aspflux.android.data.bluetooth.DiscoveredBluetoothDevice

@Composable
fun BluetoothDialog(
    state: BluetoothConnectionState,
    logs: List<String>,
    listPairedDevices: (BluetoothTransportType) -> List<DiscoveredBluetoothDevice>,
    onConnect: (DiscoveredBluetoothDevice) -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit
) {
    var selectedType by remember { mutableStateOf(BluetoothTransportType.BLE_GATT) }
    val devices = remember(selectedType) { listPairedDevices(selectedType) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("下位机蓝牙通讯") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                val statusText = when (state) {
                    is BluetoothConnectionState.Disconnected -> "状态：未连接"
                    is BluetoothConnectionState.Connecting -> "状态：正在连接 ${state.device.name}..."
                    is BluetoothConnectionState.Connected -> "状态：已连接 ${state.device.name}"
                    is BluetoothConnectionState.Reconnecting -> "状态：断线重连中（第 ${state.attempt} 次）..."
                }
                Text(statusText, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BluetoothTransportType.entries.forEach { type ->
                        FilterChip(
                            selected = selectedType == type,
                            onClick = { selectedType = type },
                            label = { Text(type.label) }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))

                if (state !is BluetoothConnectionState.Disconnected) {
                    OutlinedButton(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) {
                        Text("断开当前连接")
                    }
                    Spacer(Modifier.height(8.dp))
                }

                Text("已配对设备（点击连接）", style = MaterialTheme.typography.labelMedium)
                if (devices.isEmpty()) {
                    Text(
                        "未找到已配对蓝牙设备，请先在系统蓝牙设置中配对下位机。",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 150.dp)) {
                        items(devices) { dev ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onConnect(dev) }
                                    .padding(vertical = 6.dp)
                            ) {
                                Text(dev.name, style = MaterialTheme.typography.bodyMedium)
                                Text(dev.address, style = MaterialTheme.typography.bodySmall)
                            }
                            HorizontalDivider()
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text("近期收发日志", style = MaterialTheme.typography.labelMedium)
                LazyColumn(modifier = Modifier.heightIn(max = 110.dp)) {
                    items(logs.takeLast(12).reversed()) { log ->
                        Text(
                            text = log,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 14.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("完成") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}
