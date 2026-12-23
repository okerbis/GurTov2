package com.jarvis.glasses.vision

import java.nio.ByteBuffer

/** Approximate interior of the live tile in the observed portrait LensMoo UI.
 * Ignore the right-hand account/device panel, row padding and most of the blurred border.
 * A visible crop can still be a placeholder. Only the user can confirm what it depicts.
 */
object PreviewCrop {
    data class Sample(val width: Int, val height: Int, val pixels: IntArray, val nonBlackPct: Int)

    fun read(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): Sample {
        require(width in 100..2048 && height in width..2048 && pixelStride in 4..16)
        require(rowStride >= width * pixelStride &&
            (height-1L) * rowStride + (width-1L) * pixelStride + 4 <= buffer.remaining())
        val x0 = width * 6 / 100
        val y0 = height * 10 / 100
        val w = width * 48 / 100 - x0
        val h = height * 25 / 100 - y0
        val pixels = IntArray(w * h)
        var visible = 0
        for (y in 0 until h) {
            var offset = buffer.position() + (y0 + y) * rowStride + x0 * pixelStride
            for (x in 0 until w) {
                val r = buffer.get(offset).toInt() and 255
                val g = buffer.get(offset + 1).toInt() and 255
                val b = buffer.get(offset + 2).toInt() and 255
                if (maxOf(r, g, b) > 16) visible++
                pixels[y * w + x] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
                offset += pixelStride
            }
        }
        return Sample(w, h, pixels, visible * 100 / pixels.size)
    }
}
