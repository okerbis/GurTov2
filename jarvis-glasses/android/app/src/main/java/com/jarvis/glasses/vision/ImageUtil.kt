package com.jarvis.glasses.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

object ImageUtil {
    /** Decode, apply EXIF rotation, shrink to [maxSide] and re-encode as JPEG for transfer. */
    fun prepareJpeg(bytes: ByteArray, maxSide: Int = 1280, quality: Int = 85): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0) { "התמונה לא תקינה" }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IllegalArgumentException("התמונה לא תקינה")
        val rotation = runCatching {
            when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        }.getOrDefault(0f)
        val scale = minOf(1f, maxSide.toFloat() / maxOf(bmp.width, bmp.height))
        if (rotation != 0f || scale < 1f) {
            val m = Matrix().apply { postRotate(rotation); postScale(scale, scale) }
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
    }

    /** Local fallback for "what colour is this": median of a centred box, named with [ColorNamer]. */
    fun centerColor(jpeg: ByteArray): ColorNamer.Name {
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: throw IllegalArgumentException("התמונה לא תקינה")
        val box = maxOf(4, minOf(bmp.width, bmp.height) / 10)
        val x0 = (bmp.width - box) / 2; val y0 = (bmp.height - box) / 2
        val pixels = IntArray(box * box)
        bmp.getPixels(pixels, 0, box, x0, y0, box, box)
        val (r, g, b) = ColorNamer.medianRgb(pixels)
        return ColorNamer.name(r, g, b)
    }

    /** Synthetic scenes for MockGlasses: a garment-coloured block on a neutral background. */
    val SCENES = listOf(
        "חולצה אדומה" to Color.rgb(200, 30, 40),
        "חולצה כחולה כהה" to Color.rgb(25, 35, 80),
        "מכנסיים בז'" to Color.rgb(214, 196, 160),
        "חולצה ירוקה" to Color.rgb(40, 140, 60),
        "סוודר סגול" to Color.rgb(110, 50, 150),
    )

    fun synthScene(index: Int, width: Int = 640, height: Int = 480): ByteArray {
        val (_, color) = SCENES[Math.floorMod(index, SCENES.size)]
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(235, 235, 235))
        c.drawRect(width * 0.2f, height * 0.15f, width * 0.8f, height * 0.9f, Paint().apply { this.color = color })
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }
}
