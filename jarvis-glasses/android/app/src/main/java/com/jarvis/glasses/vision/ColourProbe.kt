package com.jarvis.glasses.vision

import com.jarvis.glasses.camera.Aim
import com.jarvis.glasses.voice.Hebrew
import java.nio.ByteBuffer
import kotlin.math.roundToInt

internal object ColourProbe {
    private val question = Regex(
        """(?:(?:ג'רוויס|ג'ארוויס|ג׳רוויס|ג׳ארוויס|גרוויס|גארוויס) )?(?:תגיד לי )?(?:איזה צבע(?: זה| יש לזה| יש כאן| יש פה)?|מה הצבע(?: של זה)?|באיזה צבע זה)(?: בבקשה)?""" +
        """|(?:jarvis )?(?:what colou?r(?: is (?:this|it|that))?|identify (?:the )?colou?r)(?: please)?"""
    )

    fun asked(text: String) = question.matches(Hebrew.normalize(text))

    class Plane(private val data: ByteBuffer, private val row: Int, private val pixel: Int) {
        fun at(x: Int, y: Int) = data.get(data.position() + y * row + x * pixel).toInt() and 255
    }

    /** YUV_420_888 can use separate or interleaved chroma. Sample inside the visible crop only. */
    class Frame(val y: Plane, val u: Plane, val v: Plane, val left: Int, val top: Int,
                val width: Int, val height: Int, val full: Boolean, val hd: Boolean) {
        init {
            require(width in 1..1920 && height in 1..1920 && left >= 0 && top >= 0)
        }
        fun luminance() = ByteArray(width * height) { i ->
            y.at(left + i % width, top + i / width).toByte()
        }
        fun pixels() = IntArray(width * height) { i -> rgb(left + i % width, top + i / width) }

        /** Median around the middle, or around the calibrated [aim]. The sample never leaves the picture. */
        fun centre(aim: Aim = Aim.CENTRE): Sample {
            val pixels = IntArray(121)
            val at = aim.clamped()
            val midX = width / 2 + (at.x * width).roundToInt()
            val midY = height / 2 + (at.y * height).roundToInt()
            for (i in pixels.indices) {
                val x = left + (midX + (i % 11 - 5) * width / 100).coerceIn(0, width - 1)
                val row = top + (midY + (i / 11 - 5) * height / 100).coerceIn(0, height - 1)
                pixels[i] = rgb(x, row)
            }
            val (r, g, b) = ColorNamer.medianRgb(pixels)
            return Sample(r, g, b)
        }

        private fun rgb(x: Int, row: Int): Int {
            val luma = y.at(x, row)
            val level = if (full) luma.toDouble() else (luma - 16) * (255.0 / 219)
            val scale = if (full) 1.0 else 255.0 / 224
            val cb = (u.at(x / 2, row / 2) - 128) * scale
            val cr = (v.at(x / 2, row / 2) - 128) * scale
            fun channel(n: Double) = (level + n).roundToInt().coerceIn(0, 255)
            val r = channel(cr * if (hd) 1.5748 else 1.402)
            val g = channel(if (hd) -0.187324 * cb - 0.468124 * cr else -0.344136 * cb - 0.714136 * cr)
            val b = channel(cb * if (hd) 1.8556 else 1.772)
            return (255 shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    data class Sample(val r: Int, val g: Int, val b: Int) {
        val name = ColorNamer.name(r,g,b)
        private val light get() = 0.2126 * r + 0.7152 * g + 0.0722 * b
        fun comparisonTo(previous: Sample, english: Boolean): String {
            val difference = light - previous.light
            val shade = when {
                difference > 20 -> if (english) "lighter" else "בהיר יותר"
                difference < -20 -> if (english) "darker" else "כהה יותר"
                else -> if (english) "similar brightness" else "בבהירות דומה"
            }
            return if (english) "First ${previous.name.en}. Now ${name.en}, $shade."
            else "קודם ${previous.name.he}. עכשיו ${name.he}, $shade."
        }
    }

    fun read(y: Plane, u: Plane, v: Plane, left: Int, top: Int, width: Int, height: Int,
             full: Boolean, hd: Boolean) = Frame(y,u,v,left,top,width,height,full,hd).centre().name
}
