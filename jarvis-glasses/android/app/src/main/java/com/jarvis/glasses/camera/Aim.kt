package com.jarvis.glasses.camera

import kotlin.math.abs

/** Where the wearer's target appears, as an offset from the middle of the source picture (-0.5..0.5). */
internal data class Aim(val x: Float = 0f, val y: Float = 0f) {
    /** The whole colour sample (5 percent each way) has to stay inside the picture. */
    fun clamped() = Aim(limit(x), limit(y))
    private fun limit(v: Float) = if (v.isFinite()) v.coerceIn(-MAX, MAX) else 0f
    fun encode() = "%.4f,%.4f".format(java.util.Locale.ROOT, x, y)

    companion object {
        const val MAX = 0.44f
        val CENTRE = Aim()
        fun decode(s: String?): Aim? {
            val p = s?.split(',')?.mapNotNull { it.toFloatOrNull() } ?: return null
            return if (p.size == 2 && p.all { it.isFinite() && abs(it) <= 0.5f }) Aim(p[0], p[1]).clamped() else null
        }
    }
}

/**
 * One transform between the source picture and a view, for drawing and for taps: fit inside the view with bars,
 * quarter-turn rotation, mirror, and an optional visible crop. Points are normalised to the whole source (0..1).
 */
internal class PictureMap(srcW: Int, srcH: Int, private val viewW: Int, private val viewH: Int,
                          rotation: Int = 0, private val mirror: Boolean = false, private val crop: Crop = Crop()) {
    data class Crop(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f)

    private val turn = Math.floorMod(rotation, 360)
    val left: Float; val top: Float; val width: Float; val height: Float

    init {
        require(srcW > 0 && srcH > 0 && viewW > 0 && viewH > 0 && turn % 90 == 0)
        require(crop.left >= 0 && crop.top >= 0 && crop.right <= 1 && crop.bottom <= 1 && crop.right > crop.left && crop.bottom > crop.top)
        val cw = srcW * (crop.right - crop.left); val ch = srcH * (crop.bottom - crop.top)
        val w = if (turn % 180 == 0) cw else ch; val h = if (turn % 180 == 0) ch else cw
        val scale = minOf(viewW / w, viewH / h)
        width = w * scale; height = h * scale
        left = (viewW - width) / 2; top = (viewH - height) / 2
    }

    /** Null in the bars around the picture. */
    fun toSource(x: Float, y: Float): Pair<Float, Float>? {
        var u = (x - left) / width; val v = (y - top) / height
        if (!(u in 0f..1f && v in 0f..1f)) return null
        if (mirror) u = 1 - u
        val (a, b) = when (turn) { 90 -> v to 1 - u; 180 -> 1 - u to 1 - v; 270 -> 1 - v to u; else -> u to v }
        return crop.left + a * (crop.right - crop.left) to crop.top + b * (crop.bottom - crop.top)
    }

    fun toView(sx: Float, sy: Float): Pair<Float, Float> {
        val a = (sx - crop.left) / (crop.right - crop.left); val b = (sy - crop.top) / (crop.bottom - crop.top)
        var (u, v) = when (turn) { 90 -> 1 - b to a; 180 -> 1 - a to 1 - b; 270 -> b to 1 - a; else -> a to b }
        if (mirror) u = 1 - u
        return left + u * width to top + v * height
    }

    /** The aim for a tap on the place where the target is shown, or null outside the picture. */
    fun aimAt(x: Float, y: Float): Aim? = toSource(x, y)?.let { (a, b) -> Aim(a - 0.5f, b - 0.5f).clamped() }
}
