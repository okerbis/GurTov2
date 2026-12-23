package com.jarvis.glasses

import com.jarvis.glasses.vision.PreviewCrop
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class PreviewCropTest {
    @Test fun ignoresUiOutsideTheTileAndRowPadding() {
        val row = 448
        val b = ByteBuffer.wrap(ByteArray(row*200+7) { -1 }).apply { position(7) }
        for (y in 20 until 50) for (x in 6 until 48) b.putInt(7+y*row+x*4, 0x000000ff)
        val s = PreviewCrop.read(b, 100, 200, row, 4)
        assertEquals(42, s.width)
        assertEquals(30, s.height)
        assertEquals(0, s.nonBlackPct)
        assertTrue(s.pixels.all { it == 0xff000000.toInt() })
        assertEquals(7, b.position())
    }
    @Test fun readsPaddedPixelsAsRgba() {
        val b = ByteBuffer.allocate(800*200)
        for (y in 20 until 35) for (x in 6 until 48) b.putInt(y*800+x*8, 0xe32012ff.toInt())
        val s = PreviewCrop.read(b, 100, 200, 800, 8)
        assertEquals(0xffe32012.toInt(), s.pixels.first())
        assertEquals(50, s.nonBlackPct)
    }
    @Test fun rejectsTruncatedOrUnsupportedLayouts() {
        val b = ByteBuffer.allocate(80000)
        for ((w,h,row,px) in listOf(listOf(200,100,800,4),listOf(100,200,401,4),
            listOf(100,200,400,3),listOf(100,200,399,4),listOf(100,3000,400,4))) {
            assertThrows(IllegalArgumentException::class.java) { PreviewCrop.read(b,w,h,row,px) }
        }
    }
}
