package com.aspflux.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import com.aspflux.android.ui.FluxApp
import com.aspflux.android.ui.FluxViewModel
import com.aspflux.android.ui.theme.FluxTheme
import org.opencv.android.OpenCVLoader

class MainActivity : ComponentActivity() {

    private val viewModel: FluxViewModel by viewModels()
    private val hasCameraPermission = mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshPermissions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val cvOk = OpenCVLoader.initLocal()
        Log.i("FluxAndroid", "OpenCV initLocal() = $cvOk")

        refreshPermissions()
        if (!hasCameraPermission.value) {
            requestRuntimePermissions()
        }

        setContent {
            FluxTheme {
                FluxApp(
                    viewModel = viewModel,
                    hasCameraPermission = hasCameraPermission.value,
                    onRequestPermissions = { requestRuntimePermissions() }
                )
            }
        }
    }

    private fun refreshPermissions() {
        hasCameraPermission.value = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestRuntimePermissions() {
        val perms = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            perms.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }
}
