package com.jarvis.glasses

import com.jarvis.glasses.vision.ColourProbe
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class ColourProbeTest {
    @Test fun explicitQuestionsOnly() {
        for (q in listOf("איזה צבע זה?", "ג׳רוויס, מה הצבע של זה?", "איזה צֶבַע?", "באיזה צבע זה",
                "What colour is this?", "Jarvis, what color is it please")) assertTrue(q, ColourProbe.asked(q))
        for (q in listOf("לא משנה איזה צבע זה", "אל תזהה צבע", "תוסיף צבע לרשימת הקניות",
                "don't identify the colour", "colour theory", "what colour is the sky", "")) assertFalse(q, ColourProbe.asked(q))
    }

    @Test fun centreInsideCropWithPaddingAndChromaStride() {
        val y = ByteBuffer.allocate(224 * 120 + 3).apply { position(3) }
        val uv = ByteBuffer.allocate(224 * 60 + 7)
        for (row in 54..66) for (x in 154..166) {
            y.put(3 + row * 224 + x, 81.toByte())
            val p = 7 + row / 2 * 224 + x / 2 * 2
            uv.put(p, 90.toByte())
            uv.put(p+1, 240.toByte())
        }
        y.put(3 + 60 * 224 + 160, 0)
        val colour = ColourProbe.read(ColourProbe.Plane(y,224,1),
            ColourProbe.Plane(uv.duplicate().apply { position(7) },224,2),
            ColourProbe.Plane(uv.duplicate().apply { position(8) },224,2),110,10,100,100,false,false)
        assertEquals("red", colour.base)
        assertEquals(3, y.position())
    }

    @Test fun planarAndBlackFrameAreValid() {
        fun plane(value: Int) = ColourProbe.Plane(ByteBuffer.wrap(ByteArray(400) { value.toByte() }),20,1)
        fun read(y: Int, u: Int, v: Int, full: Boolean, hd: Boolean = false) =
            ColourProbe.read(plane(y),plane(u),plane(v),0,0,20,20,full,hd).base
        assertEquals("black", read(16,128,128,false))
        assertEquals("white", read(255,128,128,true))
        assertEquals("blue", read(29,255,107,true))
        assertEquals("green", read(173,42,26,false,true))
    }
}
