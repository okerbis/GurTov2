package com.jarvis.glasses.ui

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.jarvis.glasses.vision.ColorNamer
import com.jarvis.glasses.vision.TileViewport
import java.util.Locale
import kotlin.math.abs

/** A tap selects the displayed frame, even if a later update arrives before finger-up. */
internal class LensFrameView(context: Context) : View(context) {
    var onSample: ((Bitmap, String, String) -> Unit)? = null
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val dp = resources.displayMetrics.density
    private var bitmap: Bitmap? = null
    private var held: Bitmap? = null
    private var marker: PointF? = null
    private var down = PointF()
    private var origin = PointF()
    private var moved = false
    private var fx = 0f
    private var fy = 0f
    var zoom = 1
        private set

    fun show(next: Bitmap?) {
        if (next == null || next.width != bitmap?.width || next.height != bitmap?.height) {
            held = null; zoom = 1; fx = (next?.width ?: 0)/2f; fy = (next?.height ?: 0)/2f
        }
        if (next !== bitmap) marker = null
        bitmap = next
        invalidate()
    }

    fun cycle() {
        zoom = zoom % 3 + 1
        val b = bitmap ?: return
        fx = marker?.x ?: b.width / 2f; fy = marker?.y ?: b.height / 2f
        invalidate()
    }

    private fun viewFor(b: Bitmap) = TileViewport(b.width, b.height, width.coerceAtLeast(1), height.coerceAtLeast(1), zoom.toFloat(), fx, fy)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val b = held ?: bitmap ?: return
        val v = viewFor(b)
        canvas.drawBitmap(b, null, RectF(v.left,v.top,v.left+b.width*v.scale,v.top+b.height*v.scale),brush)
        marker?.let {
            val x = v.left+it.x*v.scale; val y = v.top+it.y*v.scale
            ring.color = Color.BLACK; ring.strokeWidth = 5*dp
            canvas.drawCircle(x,y,11*dp,ring)
            ring.color = Color.WHITE; ring.strokeWidth = 2*dp
            canvas.drawCircle(x,y,11*dp,ring)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val b = held ?: bitmap ?: return false
        val v = viewFor(b)
        when(e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                held = b; moved = false; down.set(e.x,e.y); origin.set(fx,fy)
                parent.requestDisallowInterceptTouchEvent(zoom > 1)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x-down.x; val dy = e.y-down.y
                if (abs(dx)>slop || abs(dy)>slop) moved = true
                if (moved && zoom>1) {
                    val xPad = minOf(b.width/2f, width/(2*v.scale))
                    val yPad = minOf(b.height/2f, height/(2*v.scale))
                    fx = (origin.x-dx/v.scale).coerceIn(xPad,b.width-xPad)
                    fy = (origin.y-dy/v.scale).coerceIn(yPad,b.height-yPad)
                    invalidate()
                }
            }
            MotionEvent.ACTION_CANCEL -> { held = null; invalidate() }
            MotionEvent.ACTION_UP -> {
                held = null; invalidate()
                if (!moved) {
                    val spot = v.spot(e.x,e.y) ?: return true
                    val pixels = IntArray(spot.width*spot.height)
                    b.getPixels(pixels,0,spot.width,spot.x,spot.y,spot.width,spot.height)
                    val (r,g,blue) = ColorNamer.medianRgb(pixels)
                    val name = ColorNamer.name(r,g,blue)
                    onSample?.invoke(b,name.he+"   ·   "+String.format(Locale.ROOT,"#%02X%02X%02X",r,g,blue),name.en)
                    marker = PointF((e.x-v.left)/v.scale,(e.y-v.top)/v.scale)
                    performClick()
                }
            }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}
