package com.aspflux.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Work
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aspflux.android.data.bluetooth.BluetoothConnectionState
import com.aspflux.android.ui.calibration.CalibrationWizardScreen
import com.aspflux.android.ui.components.BluetoothDialog
import com.aspflux.android.ui.developer.AlgorithmTuningScreen
import com.aspflux.android.ui.developer.ConfigManagementScreen
import com.aspflux.android.ui.developer.ExtrinsicsCalibrationScreen
import com.aspflux.android.ui.developer.RawCaptureScreen
import com.aspflux.android.ui.user.UserModeScreen
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FluxApp(
    viewModel: FluxViewModel,
    hasCameraPermission: Boolean,
    onRequestPermissions: () -> Unit
) {
    val appMode by viewModel.appMode.collectAsState()
    val btState by viewModel.btState.collectAsState()
    val btLogs by viewModel.btLogs.collectAsState()
    val toastMessage by viewModel.toastMessage.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showBtDialog by remember { mutableStateOf(false) }

    LaunchedEffect(toastMessage) {
        val msg = toastMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeToast()
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        // Avoid accidental drawer drags while panning zoomed images in Algorithm Tuning
        gesturesEnabled = appMode != AppMode.ALGORITHM_TUNING || drawerState.isOpen,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.widthIn(max = 300.dp)) {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp)) {
                    Text(
                        text = "Flux 芦笋视觉测径",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "作业与开发调试导航",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                HorizontalDivider()
                Spacer(Modifier.height(8.dp))

                // Primary Mode: User Operation
                DrawerModeItem(
                    mode = AppMode.USER,
                    icon = Icons.Default.Work,
                    selected = appMode == AppMode.USER,
                    onSelect = {
                        viewModel.switchMode(AppMode.USER)
                        scope.launch { drawerState.close() }
                    }
                )

                Spacer(Modifier.height(8.dp))
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

                Text(
                    text = "开发调试",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
                )

                val devItems: List<Pair<AppMode, ImageVector>> = listOf(
                    AppMode.RAW_CAPTURE to Icons.Default.PhotoCamera,
                    AppMode.INTRINSICS_CALIBRATION to Icons.Default.GridOn,
                    AppMode.EXTRINSICS_CALIBRATION to Icons.Default.QrCode2,
                    AppMode.ALGORITHM_TUNING to Icons.Default.Tune,
                    AppMode.CONFIG_MANAGEMENT to Icons.Default.Settings
                )
                devItems.forEach { (mode, icon) ->
                    DrawerModeItem(
                        mode = mode,
                        icon = icon,
                        selected = appMode == mode,
                        onSelect = {
                            viewModel.switchMode(mode)
                            scope.launch { drawerState.close() }
                        }
                    )
                }
            }
        }
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(
                                imageVector = Icons.Default.Menu,
                                contentDescription = "打开主菜单"
                            )
                        }
                    },
                    title = {
                        Text(
                            text = appMode.label,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    },
                    actions = {
                        val connected = btState is BluetoothConnectionState.Connected
                        IconButton(onClick = { showBtDialog = true }) {
                            Icon(
                                imageVector = if (connected) Icons.Default.BluetoothConnected else Icons.Default.Bluetooth,
                                contentDescription = "蓝牙连接",
                                tint = if (connected) Color(0xFF4ADE80) else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (appMode) {
                    AppMode.USER -> UserModeScreen(
                        viewModel = viewModel,
                        hasCameraPermission = hasCameraPermission,
                        onRequestPermissions = onRequestPermissions
                    )
                    AppMode.RAW_CAPTURE -> RawCaptureScreen(
                        viewModel = viewModel,
                        hasCameraPermission = hasCameraPermission,
                        onRequestPermissions = onRequestPermissions
                    )
                    AppMode.INTRINSICS_CALIBRATION -> CalibrationWizardScreen(
                        viewModel = viewModel,
                        hasCameraPermission = hasCameraPermission,
                        onRequestPermissions = onRequestPermissions
                    )
                    AppMode.EXTRINSICS_CALIBRATION -> ExtrinsicsCalibrationScreen(
                        viewModel = viewModel,
                        hasCameraPermission = hasCameraPermission,
                        onRequestPermissions = onRequestPermissions
                    )
                    AppMode.ALGORITHM_TUNING -> AlgorithmTuningScreen(
                        viewModel = viewModel
                    )
                    AppMode.CONFIG_MANAGEMENT -> ConfigManagementScreen(
                        viewModel = viewModel
                    )
                }
            }
        }
    }

    if (showBtDialog) {
        BluetoothDialog(
            state = btState,
            logs = btLogs,
            listPairedDevices = { type -> viewModel.listPairedDevices(type) },
            onConnect = { dev -> viewModel.connectBluetooth(dev) },
            onDisconnect = { viewModel.disconnectBluetooth() },
            onDismiss = { showBtDialog = false }
        )
    }
}

@Composable
private fun DrawerModeItem(
    mode: AppMode,
    icon: ImageVector,
    selected: Boolean,
    onSelect: () -> Unit
) {
    NavigationDrawerItem(
        icon = { Icon(imageVector = icon, contentDescription = null) },
        label = { Text(mode.label) },
        selected = selected,
        onClick = onSelect,
        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
    )
}
