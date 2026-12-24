package com.jarvis.glasses.vision

import kotlin.math.abs

/** Approximate visual changes across the shared tile, not frame rate or camera authentication.
 * Compare a small grid against the last changed tile, so gradual movement can accumulate.
 * Transitions and callbacks while LensMoo is in front cannot count as in-lab changes.
 */
class PreviewChanges {
    private var previous: IntArray? = null
    private var focusedAt: Long? = null
    var total = 0
        private set
    var inLab = 0
        private set
    var lastChangeMs: Long? = null
        private set

    fun setFocused(focused: Boolean, now: Long) {
        if (focused == (focusedAt != null)) return
        focusedAt = if (focused) now else null
        previous = null
        lastChangeMs = null
    }

    fun add(s: PreviewCrop.Sample, now: Long) {
        val grid = IntArray(16 * 12) { i ->
            val x = (2 * (i % 16) + 1) * s.width / 32
            val y = (2 * (i / 16) + 1) * s.height / 24
            s.pixels[y * s.width + x]
        }
        val old = previous
        val focused = focusedAt
        if (old == null || (focused != null && now - focused < 800)) {
            previous = grid
            return
        }
        var different = 0
        for (i in grid.indices) {
            fun delta(shift: Int) = abs(((grid[i] shr shift) and 255) - ((old[i] shr shift) and 255))
            if (delta(16) + delta(8) + delta(0) >= 60) different++
        }
        if (different >= 16) {
            previous = grid
            total++
            if (focused != null) inLab++
            lastChangeMs = now
        }
    }
}

/** One transform for both drawing and finger coordinates. No sampling in the letterbox. */
class TileViewport(val w: Int, val h: Int, width: Int, height: Int, zoom: Float,
                   focusX: Float, focusY: Float) {
    init { require(minOf(w,h,width,height) > 0 && zoom in 1f..4f) }
    val scale = minOf(width.toFloat()/w, height.toFloat()/h) * zoom
    private fun offset(outer: Int, inner: Float, focus: Float): Float =
        if (inner <= outer) (outer-inner)/2 else (outer/2f-focus*scale).coerceIn(outer-inner, 0f)
    val left = offset(width, w*scale, focusX)
    val top = offset(height, h*scale, focusY)
    fun spot(x: Float, y: Float) = PhotoSpot.area((x-left)/scale, (y-top)/scale, w, h)
}
