package com.aspflux.android.domain.calibration

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import com.aspflux.android.domain.model.ChessboardSpec
import java.io.OutputStream
import kotlin.math.roundToInt

/**
 * Generates an exact-scale A4 Landscape (297 x 210 mm) vector PDF chessboard
 * using Android's built-in PdfDocument API (1 inch = 72 pt, 1 mm = 72 / 25.4 pt).
 */
object ChessboardPdfExporter {

    private const val PT_PER_MM = 72.0 / 25.4
    private const val A4_LANDSCAPE_W_MM = 297.0
    private const val A4_LANDSCAPE_H_MM = 210.0

    fun writeA4ChessboardPdf(
        spec: ChessboardSpec,
        outputStream: OutputStream
    ) {
        val pageW = (A4_LANDSCAPE_W_MM * PT_PER_MM).roundToInt() // 842 pt
        val pageH = (A4_LANDSCAPE_H_MM * PT_PER_MM).roundToInt() // 595 pt

        val boardWMm = spec.squaresX * spec.squareSizeMm
        val boardHMm = spec.squaresY * spec.squareSizeMm
        require(boardWMm <= A4_LANDSCAPE_W_MM - 16.0 && boardHMm <= A4_LANDSCAPE_H_MM - 20.0) {
            "棋盘格物理尺寸 (${boardWMm}x${boardHMm}mm) 超出 A4 安全打印范围"
        }

        val originXMm = (A4_LANDSCAPE_W_MM - boardWMm) / 2.0
        val originYMm = (A4_LANDSCAPE_H_MM - boardHMm) / 2.0 - 1.5

        val document = PdfDocument()
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, 1).create()
            val page = document.startPage(pageInfo)
            val canvas = page.canvas

            // Pure white background
            canvas.drawColor(Color.WHITE)

            // Black squares
            val blackPaint = Paint().apply {
                color = Color.BLACK
                style = Paint.Style.FILL
                isAntiAlias = false
            }
            for (r in 0 until spec.squaresY) {
                for (c in 0 until spec.squaresX) {
                    if ((r + c) % 2 == 0) {
                        val left = ((originXMm + c * spec.squareSizeMm) * PT_PER_MM).toFloat()
                        val top = ((originYMm + r * spec.squareSizeMm) * PT_PER_MM).toFloat()
                        val right = ((originXMm + (c + 1) * spec.squareSizeMm) * PT_PER_MM).toFloat()
                        val bottom = ((originYMm + (r + 1) * spec.squareSizeMm) * PT_PER_MM).toFloat()
                        canvas.drawRect(left, top, right, bottom, blackPaint)
                    }
                }
            }

            // Header specification text (above white quiet zone)
            val textPaint = Paint().apply {
                color = Color.DKGRAY
                textSize = 9f
                isAntiAlias = true
            }
            val header = "AspFlux 相机标定棋盘格 | 内角点: ${spec.innerCols}x${spec.innerRows} " +
                "(${spec.squaresX}x${spec.squaresY}格) | 单格尺寸: ${"%.1f".format(spec.squareSizeMm)} mm | A4 横向"
            canvas.drawText(header, (12.0 * PT_PER_MM).toFloat(), (8.5 * PT_PER_MM).toFloat(), textPaint)

            // Bottom 100.0 mm verification scale bar
            val rulerPaint = Paint().apply {
                color = Color.BLACK
                strokeWidth = 0.8f
                style = Paint.Style.STROKE
                isAntiAlias = true
            }
            val barX0 = (12.0 * PT_PER_MM).toFloat()
            val barX1 = (112.0 * PT_PER_MM).toFloat()
            val barMid = (62.0 * PT_PER_MM).toFloat()
            val barY = ((A4_LANDSCAPE_H_MM - 6.5) * PT_PER_MM).toFloat()
            val tickLong = (2.5 * PT_PER_MM).toFloat()
            val tickShort = (1.5 * PT_PER_MM).toFloat()

            canvas.drawLine(barX0, barY, barX1, barY, rulerPaint)
            canvas.drawLine(barX0, barY - tickLong, barX0, barY + tickLong, rulerPaint)
            canvas.drawLine(barMid, barY - tickShort, barMid, barY + tickShort, rulerPaint)
            canvas.drawLine(barX1, barY - tickLong, barX1, barY + tickLong, rulerPaint)

            val footer = "100.0 mm 校验尺 | 打印时请务必选择「100% / 实际大小」并粘贴于平整硬板上"
            canvas.drawText(footer, (116.0 * PT_PER_MM).toFloat(), barY + 3f, textPaint)

            document.finishPage(page)
            document.writeTo(outputStream)
        } finally {
            document.close()
        }
    }
}
