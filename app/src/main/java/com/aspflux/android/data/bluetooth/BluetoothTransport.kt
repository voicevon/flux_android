package com.aspflux.android.data.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

enum class BluetoothTransportType(val label: String) {
    BLE_GATT("BLE (低功耗)"),
    CLASSIC_SPP("经典蓝牙 SPP")
}

data class DiscoveredBluetoothDevice(
    val name: String,
    val address: String,
    val type: BluetoothTransportType
)

sealed interface BluetoothTransportEvent {
    data object Connected : BluetoothTransportEvent
    data class Disconnected(val reason: String) : BluetoothTransportEvent
    data class DataReceived(val chunk: String) : BluetoothTransportEvent
}

interface BluetoothTransport {
    val events: SharedFlow<BluetoothTransportEvent>
    suspend fun connect(address: String): Result<Unit>
    suspend fun send(payload: String): Result<Unit>
    fun disconnect()
}

/**
 * Classic Bluetooth RFCOMM / SPP transport (compatible with HC-05, HC-06, ESP32 SPP, PLC adapters).
 */
class ClassicSppTransport(
    private val adapter: BluetoothAdapter?,
    private val scope: CoroutineScope
) : BluetoothTransport {

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private val _events = MutableSharedFlow<BluetoothTransportEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<BluetoothTransportEvent> = _events.asSharedFlow()

    private var socket: BluetoothSocket? = null
    private var readJob: Job? = null

    @SuppressLint("MissingPermission")
    override suspend fun connect(address: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            disconnect()
            val btAdapter = adapter ?: error("设备不支持蓝牙")
            val device: BluetoothDevice = btAdapter.getRemoteDevice(address)
            btAdapter.cancelDiscovery()
            val sock = device.createRfcommSocketToServiceRecord(SPP_UUID)
            sock.connect()
            socket = sock
            _events.tryEmit(BluetoothTransportEvent.Connected)

            readJob = scope.launch(Dispatchers.IO) {
                val buf = ByteArray(1024)
                try {
                    val input = sock.inputStream
                    while (isActive) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        _events.tryEmit(
                            BluetoothTransportEvent.DataReceived(String(buf, 0, read, Charsets.UTF_8))
                        )
                    }
                    _events.tryEmit(BluetoothTransportEvent.Disconnected("远端关闭连接"))
                } catch (e: IOException) {
                    _events.tryEmit(BluetoothTransportEvent.Disconnected(e.message ?: "读取中断"))
                }
            }
        }
    }

    override suspend fun send(payload: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val out = socket?.outputStream ?: error("SPP 未连接")
            out.write(payload.toByteArray(Charsets.UTF_8))
            out.flush()
        }
    }

    override fun disconnect() {
        readJob?.cancel()
        readJob = null
        runCatching { socket?.close() }
        socket = null
    }
}

/**
 * BLE GATT UART transport (defaults to Nordic UART Service UUIDs, widely used by ESP32/STM32 BLE).
 */
class BleGattTransport(
    private val context: Context,
    private val adapter: BluetoothAdapter?,
    private val serviceUuid: UUID = NUS_SERVICE_UUID,
    private val rxWriteUuid: UUID = NUS_RX_CHAR_UUID,
    private val txNotifyUuid: UUID = NUS_TX_CHAR_UUID
) : BluetoothTransport {

    companion object {
        val NUS_SERVICE_UUID: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
        val NUS_RX_CHAR_UUID: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
        val NUS_TX_CHAR_UUID: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")
    }

    private val _events = MutableSharedFlow<BluetoothTransportEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<BluetoothTransportEvent> = _events.asSharedFlow()

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    @Volatile
    private var maxWriteChunkBytes: Int = 20

    @SuppressLint("MissingPermission")
    override suspend fun connect(address: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            disconnect()
            val btAdapter = adapter ?: error("设备不支持蓝牙")
            val device = btAdapter.getRemoteDevice(address)
            maxWriteChunkBytes = 20
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun send(payload: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val currentGatt = gatt ?: error("BLE 未连接")
            val characteristic = writeChar ?: error("未发现 BLE 写特征")
            val bytes = payload.toByteArray(Charsets.UTF_8)
            val chunkSize = maxWriteChunkBytes.coerceIn(20, 244)
            var offset = 0
            while (offset < bytes.size) {
                val end = (offset + chunkSize).coerceAtMost(bytes.size)
                val slice = bytes.copyOfRange(offset, end)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val writeType = if ((characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                        BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    } else {
                        BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    }
                    currentGatt.writeCharacteristic(characteristic, slice, writeType)
                } else {
                    @Suppress("DEPRECATION")
                    characteristic.value = slice
                    @Suppress("DEPRECATION")
                    currentGatt.writeCharacteristic(characteristic)
                }
                offset = end
                if (offset < bytes.size) {
                    delay(8L)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun disconnect() {
        runCatching {
            gatt?.disconnect()
            gatt?.close()
        }
        gatt = null
        writeChar = null
        maxWriteChunkBytes = 20
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                // Request 7.5~15ms low-latency BLE connection interval for conveyor trigger sync
                gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                gatt.requestMtu(247)
                gatt.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                writeChar = null
                maxWriteChunkBytes = 20
                _events.tryEmit(BluetoothTransportEvent.Disconnected("BLE 已断开 (status=$status)"))
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && mtu > 23) {
                maxWriteChunkBytes = (mtu - 3).coerceIn(20, 244)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _events.tryEmit(BluetoothTransportEvent.Disconnected("服务发现失败"))
                return
            }
            // Re-request high priority after service discovery for BLE stacks that ignore early requests
            gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            val service = gatt.getService(serviceUuid)
            if (service == null) {
                _events.tryEmit(BluetoothTransportEvent.Disconnected("未找到 UART 服务 ($serviceUuid)"))
                return
            }
            writeChar = service.getCharacteristic(rxWriteUuid)
            val notifyChar = service.getCharacteristic(txNotifyUuid)
            if (notifyChar != null) {
                gatt.setCharacteristicNotification(notifyChar, true)
                val cccd = notifyChar.getDescriptor(CCCD_UUID)
                if (cccd != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    } else {
                        @Suppress("DEPRECATION")
                        cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        gatt.writeDescriptor(cccd)
                    }
                }
            }
            _events.tryEmit(BluetoothTransportEvent.Connected)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            @Suppress("DEPRECATION")
            val bytes = characteristic.value ?: return
            _events.tryEmit(BluetoothTransportEvent.DataReceived(String(bytes, Charsets.UTF_8)))
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            _events.tryEmit(BluetoothTransportEvent.DataReceived(String(value, Charsets.UTF_8)))
        }
    }
}
