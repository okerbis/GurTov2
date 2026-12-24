package com.jarvis.glasses.vision

import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.jarvis.glasses.assist.Products

/** Retail codes only. No URL handling or network lookup. */
internal object ProductReader {
    private val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A),
        DecodeHintType.TRY_HARDER to true
    )
    fun scan(y: ByteArray, width: Int, height: Int): String? {
        val source = PlanarYUVLuminanceSource(y, width, height, 0, 0, width, height, false)
        return try {
            val result = MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(source)), hints)
            result.text.takeIf(Products::valid)?.let(Products::canonical)
        } catch (_: ReaderException) { null }
    }
}
