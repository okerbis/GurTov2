package com.jarvis.glasses

import com.jarvis.glasses.vision.*
import org.junit.Assert.*
import org.junit.Test

class PreviewAnalysisTest {
    private fun tile(rgb: Int) = PreviewCrop.Sample(16,12,IntArray(192) { rgb },100)

    @Test fun repeatsAndMinorNoiseAreNotMovement() {
        val c = PreviewChanges()
        c.add(tile(0x282828), 0)
        c.add(tile(0x282828), 100)
        c.add(tile(0x353535), 300)
        c.add(tile(0x282828).apply { pixels[0] = 0xff0000 }, 600)
        assertEquals(0, c.total)
        assertNull(c.lastChangeMs)
    }
    @Test fun countInLabOnlyAfterReturnAndSettling() {
        val c = PreviewChanges()
        c.add(tile(0xff0000), 0)
        c.add(tile(0x00ff00), 200)
        assertEquals(1, c.total)
        assertEquals(0, c.inLab)
        c.setFocused(true, 300)
        c.add(tile(0x0000ff), 350)
        c.add(tile(0xff0000), 900)
        c.add(tile(0xff0000), 1450)
        assertEquals(0, c.inLab)
        c.add(tile(0x00ff00), 1550)
        assertEquals(1, c.inLab)
        assertEquals(1550L, c.lastChangeMs)
        c.setFocused(false, 1650)
        c.add(tile(0x0000ff), 1750)
        c.add(tile(0xff0000), 1900)
        assertEquals(1, c.inLab)
        assertEquals(3, c.total)
    }
    @Test fun firstFrameAfterLongReturnIsOnlyABaseline() {
        val c = PreviewChanges()
        c.add(tile(0xff0000), 0)
        c.setFocused(true, 100)
        c.add(tile(0x0000ff), 3000)
        assertEquals(0, c.inLab)
    }
    @Test fun tapMapsToImageAndIgnoresEmptyBars() {
        val v = TileViewport(320,240,640,640,1f,160f,120f)
        assertNull(v.spot(250f,79f))
        assertNull(v.spot(255f,560f))
        assertEquals(PhotoSpot.area(160f,120f,320,240), v.spot(320f,320f))
    }
    @Test fun zoomAndPanAreClampedAtBothEdges() {
        val v = TileViewport(400,300,400,300,2f,300f,225f)
        assertEquals(PhotoSpot.area(300f,225f,400,300), v.spot(200f,150f))
        assertEquals(PhotoSpot.area(399.5f,299.5f,400,300), v.spot(399f,299f))
        val corner = TileViewport(400,300,400,300,3f,-70f,-90f)
        assertEquals(PhotoSpot.area(0f,0f,400,300), corner.spot(0f,0f))
    }
}
