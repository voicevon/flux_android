package com.aspflux.android.data.bluetooth

import com.aspflux.android.domain.model.PipelineResult
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.math.roundToInt

sealed interface IncomingBluetoothCommand {
    data class Trigger(val seq: Int) : IncomingBluetoothCommand
    data class StatusQuery(val seq: Int) : IncomingBluetoothCommand
    data class Ping(val ts: Long) : IncomingBluetoothCommand
    data class Pong(val ts: Long) : IncomingBluetoothCommand
    data class Unknown(val raw: String) : IncomingBluetoothCommand
}

@Serializable
data class SpearWireDto(
    val id: Int,
    val effectiveLengthMm: Double,
    val diameterMm: Double,
    val tipMm: List<Double>,
    val cutMm: List<Double>
)

@Serializable
data class ResultWireFrame(
    val cmd: String = "RESULT",
    val seq: Int,
    val ok: Boolean,
    val count: Int,
    val reprojErrMm: Double? = null,
    val message: String? = null,
    val spears: List<SpearWireDto>
)

@Serializable
data class HeartbeatWireFrame(
    val cmd: String,
    val ts: Long
)

@Serializable
data class StatusWireFrame(
    val cmd: String = "STATUS",
    val seq: Int,
    val ready: Boolean,
    val calibrated: Boolean
)

object BluetoothProtocol {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encodeMeasurementResult(seq: Int, result: PipelineResult): String {
        val frame = ResultWireFrame(
            seq = seq,
            ok = result.calibration.isCalibrated,
            count = result.spears.size,
            reprojErrMm = if (result.calibration.reprojectionErrorMm.isFinite()) {
                round2(result.calibration.reprojectionErrorMm)
            } else null,
            message = if (!result.calibration.isCalibrated) result.calibration.message else null,
            spears = result.spears.map { s ->
                SpearWireDto(
                    id = s.id,
                    effectiveLengthMm = round2(s.effectiveLengthMm),
                    diameterMm = round2(s.diameterMm),
                    tipMm = listOf(round2(s.tipPointMm.x), round2(s.tipPointMm.y)),
                    cutMm = listOf(round2(s.cutBoundaryPointMm.x), round2(s.cutBoundaryPointMm.y))
                )
            }
        )
        return json.encodeToString(frame) + "\n"
    }

    fun encodePing(ts: Long = System.currentTimeMillis()): String =
        json.encodeToString(HeartbeatWireFrame(cmd = "PING", ts = ts)) + "\n"

    fun encodePong(ts: Long = System.currentTimeMillis()): String =
        json.encodeToString(HeartbeatWireFrame(cmd = "PONG", ts = ts)) + "\n"

    fun encodeStatus(seq: Int, ready: Boolean, calibrated: Boolean): String =
        json.encodeToString(StatusWireFrame(seq = seq, ready = ready, calibrated = calibrated)) + "\n"

    fun decodeLine(rawLine: String): IncomingBluetoothCommand {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) return IncomingBluetoothCommand.Unknown(rawLine)
        return runCatching {
            val obj = json.decodeFromString<JsonObject>(trimmed)
            val cmd = obj["cmd"]?.jsonPrimitive?.content?.uppercase() ?: ""
            when (cmd) {
                "TRIGGER" -> IncomingBluetoothCommand.Trigger(
                    seq = obj["seq"]?.jsonPrimitive?.intOrNull ?: 0
                )
                "STATUS" -> IncomingBluetoothCommand.StatusQuery(
                    seq = obj["seq"]?.jsonPrimitive?.intOrNull ?: 0
                )
                "PING" -> IncomingBluetoothCommand.Ping(
                    ts = obj["ts"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis()
                )
                "PONG" -> IncomingBluetoothCommand.Pong(
                    ts = obj["ts"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis()
                )
                else -> IncomingBluetoothCommand.Unknown(trimmed)
            }
        }.getOrElse { IncomingBluetoothCommand.Unknown(trimmed) }
    }

    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0
}

/**
 * Accumulates arbitrary byte chunks from BLE notifications or SPP InputStreams and emits
 * complete newline-delimited frames.
 */
class LineFrameAccumulator {
    private val buffer = StringBuilder()

    fun feed(chunk: String): List<String> {
        buffer.append(chunk)
        val lines = mutableListOf<String>()
        while (true) {
            val nlIdx = buffer.indexOf('\n')
            if (nlIdx < 0) break
            val line = buffer.substring(0, nlIdx).trimEnd('\r')
            buffer.delete(0, nlIdx + 1)
            if (line.isNotBlank()) {
                lines.add(line)
            }
        }
        // Guard against unbounded growth if peer sends garbage without newlines
        if (buffer.length > 16384) {
            buffer.clear()
        }
        return lines
    }

    fun reset() {
        buffer.clear()
    }
}
