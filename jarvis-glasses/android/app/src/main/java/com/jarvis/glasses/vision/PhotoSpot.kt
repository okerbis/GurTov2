package com.jarvis.glasses.vision

/** Convert a tap on a fit-centre image into a small, bounded sample of the source image. */
object PhotoSpot {
    data class Area(val x: Int, val y: Int, val width: Int, val height: Int)
    fun area(x: Float, y: Float, w: Int, h: Int): Area? {
        if (x < 0 || y < 0 || x >= w || y >= h || !x.isFinite() || !y.isFinite()) return null
        val radius = (minOf(w, h) / 120).coerceIn(1, 10)
        val left = maxOf(0, x.toInt() - radius)
        val top = maxOf(0, y.toInt() - radius)
        return Area(left, top, minOf(w, x.toInt()+radius+1)-left, minOf(h, y.toInt()+radius+1)-top)
    }
}
