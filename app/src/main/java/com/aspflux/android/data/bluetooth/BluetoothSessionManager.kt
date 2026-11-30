package com.aspflux.android.data.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import com.aspflux.android.domain.model.PipelineResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface BluetoothConnectionState {
    data object Disconnected : BluetoothConnectionState
    data class Connecting(val device: DiscoveredBluetoothDevice) : BluetoothConnectionState
    data class Connected(val device: DiscoveredBluetoothDevice) : BluetoothConnectionState
    data class Reconnecting(val device: DiscoveredBluetoothDevice, val attempt: Int) : BluetoothConnectionState
}

/**
 * High-level session manager handling BLE/SPP transport switching, heartbeat keep-alive,
 * exponential-backoff auto-reconnect, and bidirectional command routing.
 */
class BluetoothSessionManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val btAdapter = btManager?.adapter

    private val _connectionState = MutableStateFlow<BluetoothConnectionState>(BluetoothConnectionState.Disconnected)
    val connectionState: StateFlow<BluetoothConnectionState> = _connectionState.asStateFlow()

    private val _incomingTriggers = MutableSharedFlow<Int>(extraBufferCapacity = 16)
    val incomingTriggers: SharedFlow<Int> = _incomingTriggers.asSharedFlow()

    private val _statusQueries = MutableSharedFlow<Int>(extraBufferCapacity = 16)
    val statusQueries: SharedFlow<Int> = _statusQueries.asSharedFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private var activeTransport: BluetoothTransport? = null
    private var transportEventJob: Job? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var targetDevice: DiscoveredBluetoothDevice? = null
    private var userRequestedDisconnect = false
    private val frameAccumulator = LineFrameAccumulator()

    @SuppressLint("MissingPermission")
    fun listPairedDevices(transportType: BluetoothTransportType): List<DiscoveredBluetoothDevice> {
        val adapter = btAdapter ?: return emptyList()
        return runCatching {
            adapter.bondedDevices.orEmpty().map { dev ->
                DiscoveredBluetoothDevice(
                    name = dev.name ?: "未命名设备",
                    address = dev.address,
                    type = transportType
                )
            }.sortedBy { it.name }
        }.getOrElse { emptyList() }
    }

    fun connect(device: DiscoveredBluetoothDevice) {
        userRequestedDisconnect = false
        targetDevice = device
        reconnectJob?.cancel()
        scope.launch {
            performConnect(device, attempt = 0)
        }
    }

    fun disconnect() {
        userRequestedDisconnect = true
        targetDevice = null
        reconnectJob?.cancel()
        heartbeatJob?.cancel()
        transportEventJob?.cancel()
        activeTransport?.disconnect()
        activeTransport = null
        frameAccumulator.reset()
        _connectionState.value = BluetoothConnectionState.Disconnected
        appendLog("SYS: 已手动断开蓝牙")
    }

    fun sendMeasurementResult(seq: Int, result: PipelineResult) {
        val payload = BluetoothProtocol.encodeMeasurementResult(seq, result)
        sendRaw(payload)
    }

    fun sendStatus(seq: Int, ready: Boolean, calibrated: Boolean) {
        sendRaw(BluetoothProtocol.encodeStatus(seq, ready, calibrated))
    }

    private fun sendRaw(payload: String) {
        scope.launch {
            val transport = activeTransport ?: return@launch
            val res = transport.send(payload)
            if (res.isSuccess) {
                appendLog("TX: ${payload.trim()}")
            } else {
                appendLog("ERR TX: ${res.exceptionOrNull()?.message}")
            }
        }
    }

    private suspend fun performConnect(device: DiscoveredBluetoothDevice, attempt: Int) {
        _connectionState.value = if (attempt == 0) {
            BluetoothConnectionState.Connecting(device)
        } else {
            BluetoothConnectionState.Reconnecting(device, attempt)
        }
        appendLog("SYS: 正在连接 ${device.name} (${device.type.label})...")

        transportEventJob?.cancel()
        activeTransport?.disconnect()
        frameAccumulator.reset()

        val transport: BluetoothTransport = when (device.type) {
            BluetoothTransportType.BLE_GATT -> BleGattTransport(context, btAdapter)
            BluetoothTransportType.CLASSIC_SPP -> ClassicSppTransport(btAdapter, scope)
        }
        activeTransport = transport

        transportEventJob = scope.launch {
            transport.events.collect { event ->
                when (event) {
                    is BluetoothTransportEvent.Connected -> {
                        _connectionState.value = BluetoothConnectionState.Connected(device)
                        appendLog("SYS: 蓝牙已连接 ${device.name}")
                        startHeartbeat()
                    }
                    is BluetoothTransportEvent.Disconnected -> {
                        heartbeatJob?.cancel()
                        appendLog("SYS: 连接断开 (${event.reason})")
                        if (!userRequestedDisconnect && targetDevice != null) {
                            scheduleReconnect(device, attempt + 1)
                        } else {
                            _connectionState.value = BluetoothConnectionState.Disconnected
                        }
                    }
                    is BluetoothTransportEvent.DataReceived -> {
                        val lines = frameAccumulator.feed(event.chunk)
                        for (line in lines) {
                            appendLog("RX: $line")
                            handleIncomingLine(line)
                        }
                    }
                }
            }
        }

        val result = transport.connect(device.address)
        if (result.isFailure) {
            appendLog("ERR: 连接失败 - ${result.exceptionOrNull()?.message}")
            if (!userRequestedDisconnect && targetDevice != null) {
                scheduleReconnect(device, attempt + 1)
            } else {
                _connectionState.value = BluetoothConnectionState.Disconnected
            }
        }
    }

    private fun handleIncomingLine(line: String) {
        when (val cmd = BluetoothProtocol.decodeLine(line)) {
            is IncomingBluetoothCommand.Trigger -> _incomingTriggers.tryEmit(cmd.seq)
            is IncomingBluetoothCommand.StatusQuery -> _statusQueries.tryEmit(cmd.seq)
            is IncomingBluetoothCommand.Ping -> sendRaw(BluetoothProtocol.encodePong(cmd.ts))
            is IncomingBluetoothCommand.Pong -> Unit
            is IncomingBluetoothCommand.Unknown -> appendLog("WARN: 未知指令 ${cmd.raw}")
        }
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && _connectionState.value is BluetoothConnectionState.Connected) {
                delay(3000L)
                activeTransport?.send(BluetoothProtocol.encodePing())
            }
        }
    }

    private fun scheduleReconnect(device: DiscoveredBluetoothDevice, nextAttempt: Int) {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            val backoffMs = (1500L * nextAttempt.coerceAtMost(6))
            _connectionState.value = BluetoothConnectionState.Reconnecting(device, nextAttempt)
            delay(backoffMs)
            if (!userRequestedDisconnect && targetDevice?.address == device.address) {
                performConnect(device, nextAttempt)
            }
        }
    }

    private fun appendLog(entry: String) {
        val current = _logs.value
        val updated = (current + entry).takeLast(50)
        _logs.value = updated
    }
}
