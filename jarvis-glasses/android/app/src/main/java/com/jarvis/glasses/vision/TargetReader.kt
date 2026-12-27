package com.jarvis.glasses.vision

import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.jarvis.glasses.camera.Target
import kotlin.math.abs

/** Finds where a printed QR code or product barcode is. Its content is neither kept nor used. */
internal object TargetReader {
    private val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE, BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A),
        DecodeHintType.TRY_HARDER to true)

    /** At most two: one target is a position, two are already ambiguous (also when both show the same code). */
    fun find(y: ByteArray, width: Int, height: Int): List<Target> {
        val first = read(y, width, height) ?: return emptyList()
        // Cover the first code and look again.
        val rest = y.copyOf()
        val (x0, x1, y0, y1) = first.box
        for (row in y0..y1) rest.fill(-1, row * width + x0, row * width + x1 + 1)
        return listOfNotNull(first.target, read(rest, width, height)?.target)
    }

    private class Found(val target: Target, val box: List<Int>)

    private fun read(y: ByteArray, width: Int, height: Int): Found? {
        val source = PlanarYUVLuminanceSource(y, width, height, 0, 0, width, height, false)
        val r = try { MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(source)), hints) } catch (_: ReaderException) { return null }
        val p = r.resultPoints?.filterNotNull()?.takeIf { it.size >= 2 } ?: return null
        val square = r.barcodeFormat == BarcodeFormat.QR_CODE && p.size >= 3
        val target = if (square) {
            // Finder patterns in order: bottom left, top left, top right. The middle is between the first and third.
            val ux = p[2].x - p[1].x; val uy = p[2].y - p[1].y
            val vx = p[0].x - p[1].x; val vy = p[0].y - p[1].y
            val mirrored = ux * vy - uy * vx < 0
            val upright = ux > 0 && abs(uy) < abs(ux) * 0.6f
            Target((p[0].x + p[2].x) / 2 / width, (p[0].y + p[2].y) / 2 / height, mirrored || !upright)
        } else {
            val dx = p.last().x - p.first().x; val dy = p.last().y - p.first().y
            Target((p.first().x + p.last().x) / 2 / width, (p.first().y + p.last().y) / 2 / height, dx <= 0 || abs(dy) > abs(dx) * 0.6f)
        }
        // The points are inside the code, so widen the covered area. Bars are as high as they are wide at most.
        val pad = (p.maxOf { it.x } - p.minOf { it.x }).coerceAtLeast(20f) * if (square) 0.35f else 0.1f
        val padY = if (square) pad else (p.maxOf { it.x } - p.minOf { it.x }) * 0.5f
        return Found(target, listOf((p.minOf { it.x } - pad).toInt().coerceIn(0, width - 1), (p.maxOf { it.x } + pad).toInt().coerceIn(0, width - 1),
            (p.minOf { it.y } - padY).toInt().coerceIn(0, height - 1), (p.maxOf { it.y } + padY).toInt().coerceIn(0, height - 1)))
    }

    fun brightness(y: ByteArray): Int { var sum = 0L; var n = 0; for (i in y.indices step 37) { sum += y[i].toInt() and 255; n++ }; return if (n == 0) 0 else (sum / n).toInt() }
}
