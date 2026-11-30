package com.aspflux.android.data.bluetooth

import com.aspflux.android.domain.model.CalibrationSummary
import com.aspflux.android.domain.model.PipelineResult
import com.aspflux.android.domain.model.Point2D
import com.aspflux.android.domain.model.SpearMeasurement
import com.aspflux.android.domain.model.StageTimingsMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothProtocolTest {

    @Test
    fun `line frame accumulator handles BLE 20-byte fragmentation and coalescing`() {
        val acc = LineFrameAccumulator()
        val fullStream = "{\"cmd\":\"TRIGGER\",\"seq\":7}\n{\"cmd\":\"PING\",\"ts\":12345}\n"

        val emitted = mutableListOf<String>()
        var i = 0
        while (i < fullStream.length) {
            val end = (i + 10).coerceAtMost(fullStream.length)
            emitted.addAll(acc.feed(fullStream.substring(i, end)))
            i = end
        }

        assertEquals(2, emitted.size)
        assertEquals(IncomingBluetoothCommand.Trigger(7), BluetoothProtocol.decodeLine(emitted[0]))
        assertEquals(IncomingBluetoothCommand.Ping(12345L), BluetoothProtocol.decodeLine(emitted[1]))
    }

    @Test
    fun `decode malformed json returns Unknown without throwing`() {
        val cmd = BluetoothProtocol.decodeLine("{not valid json")
        assertTrue(cmd is IncomingBluetoothCommand.Unknown)
    }

    @Test
    fun `encode measurement result outputs valid newline-terminated JSON`() {
        val result = PipelineResult(
            imageWidth = 1920,
            imageHeight = 1080,
            calibration = CalibrationSummary(
                isCalibrated = true,
                detectedTagCount = 4,
                matchedTagIds = listOf(0, 1, 2, 3),
                reprojectionErrorMm = 0.146,
                message = "OK"
            ),
            detectedTags = emptyList(),
            spears = listOf(
                SpearMeasurement(
                    id = 1,
                    effectiveLengthMm = 185.678,
                    diameterMm = 11.432,
                    tipPointMm = Point2D(20.1, 15.2),
                    cutBoundaryPointMm = Point2D(22.4, 200.8),
                    diameterSamplePointMm = Point2D(22.1, 185.0),
                    tipPointPx = Point2D(100.0, 100.0),
                    cutBoundaryPointPx = Point2D(100.0, 500.0),
                    diameterLineStartPx = Point2D(90.0, 460.0),
                    diameterLineEndPx = Point2D(110.0, 460.0),
                    centerlinePx = emptyList(),
                    areaMm2 = 2100.0
                )
            ),
            timings = StageTimingsMs(12, 8, 15, 0)
        )

        val encoded = BluetoothProtocol.encodeMeasurementResult(seq = 42, result = result)
        assertTrue(encoded.endsWith("\n"))
        assertTrue(encoded.contains("\"cmd\":\"RESULT\""))
        assertTrue(encoded.contains("\"seq\":42"))
        assertTrue(encoded.contains("\"effectiveLengthMm\":185.68"))
        assertTrue(encoded.contains("\"diameterMm\":11.43"))
    }
}
