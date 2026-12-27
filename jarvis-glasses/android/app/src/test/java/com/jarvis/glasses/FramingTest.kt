package com.jarvis.glasses

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.jarvis.glasses.camera.*
import com.jarvis.glasses.camera.FramingGuide.State
import com.jarvis.glasses.vision.ColourProbe
import com.jarvis.glasses.vision.TargetReader
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class FramingTest {
    private val w = 320; private val h = 240

    /** White paper with printed codes. [place] may turn or mirror each code. */
    private fun picture(vararg at: Pair<Int, Int>, level: Int = 230, place: (Int, Int, Int) -> Pair<Int, Int> = { x, y, _ -> x to y },
                        format: BarcodeFormat = BarcodeFormat.QR_CODE, text: String = "JARVIS", cw: Int = 84, ch: Int = 84): ByteArray {
        val m = MultiFormatWriter().encode(text, format, cw, ch)
        val out = ByteArray(w * h) { level.toByte() }
        for ((cx, cy) in at) for (y in 0 until m.height) for (x in 0 until m.width) if (m[x, y]) {
            val (px, py) = place(x, y, m.width)
            val a = cx - m.width / 2 + px; val b = cy - m.height / 2 + py
            if (a in 0 until w && b in 0 until h) out[b * w + a] = (level / 12).toByte()
        }
        return out
    }
    private fun guide(aim: Aim = Aim.CENTRE, pic: ByteArray, frames: Int = 30, from: Long = 0, g: FramingGuide = FramingGuide(aim)): Pair<FramingGuide, List<String>> {
        val said = mutableListOf<String>()
        val t = TargetReader.find(pic, w, h)
        for (i in 0 until frames) g.frame(from + i * 100L, t, TargetReader.brightness(pic))?.let(said::add)
        return g to said
    }

    @Test fun centreEdgesAndCorners() {
        fun text(x: Int, y: Int) = guide(pic = picture(x to y)).first.view.text
        assertEquals("המטרה במרכז", text(160, 120))
        assertEquals("המטרה מימין בפריים, סובב מעט ימינה", text(260, 120))
        assertEquals("המטרה משמאל בפריים, סובב מעט שמאלה", text(60, 120))
        assertEquals("המטרה למעלה בפריים, הרם מעט את הראש", text(160, 50))
        assertEquals("המטרה למטה בפריים, הורד מעט את הראש", text(160, 190))
        assertEquals("המטרה מימין ולמעלה בפריים, סובב מעט ימינה והרם מעט את הראש", text(260, 50))
        assertEquals("המטרה משמאל ולמטה בפריים, סובב מעט שמאלה והורד מעט את הראש", text(60, 190))
    }

    @Test fun barcodeIsATargetToo() {
        val pic = picture(230 to 120, format = BarcodeFormat.EAN_13, text = "7290000000008", cw = 130, ch = 60)
        assertTrue(guide(pic = pic).first.view.text.contains("מימין"))
    }

    @Test fun absentTargetIsNeverCentredAndHasNoDirection() {
        val (g, said) = guide(pic = ByteArray(w * h) { 200.toByte() }, frames = 40)
        assertEquals(State.MISSING, g.view.state)
        assertEquals(listOf(FramingGuide.LOST), said)
        assertFalse(said.any { it.contains("ימינה") || it.contains("שמאלה") || it.contains("במרכז") })
    }

    @Test fun darkAndSeveralTargetsAreSaidPlainly() {
        assertEquals(State.DARK, guide(pic = ByteArray(w * h) { 8 }, frames = 40).first.view.state)
        val (g, said) = guide(pic = picture(80 to 120, 240 to 120))
        assertEquals(State.MULTIPLE, g.view.state)
        assertFalse(said.any { it.contains("סובב") })
    }

    @Test fun turnedOrMirroredTargetGivesNoDirection() {
        val places = listOf<(Int, Int, Int) -> Pair<Int, Int>>({ x, y, n -> n - 1 - y to x }, { x, y, n -> n - 1 - x to n - 1 - y },
            { x, y, n -> y to n - 1 - x }, { x, y, n -> n - 1 - x to y })
        for ((i, p) in places.withIndex()) {
            val (g, said) = guide(pic = picture(260 to 120, place = p))
            assertEquals("case $i", State.TURNED, g.view.state)
            assertFalse(said.any { it.contains("ימינה") })
        }
    }

    @Test fun jitterInsideTheDeadBandIsQuiet() {
        val g = FramingGuide(); val said = mutableListOf<String>()
        for (i in 0 until 100) g.frame(i * 100L, listOf(Target(0.5f + if (i % 2 == 0) 0.08f else -0.08f, 0.5f)), 200)?.let(said::add)
        // Reaches past the entry limit but not past the exit limit.
        for (i in 100 until 200) g.frame(i * 100L, listOf(Target(0.5f + if (i % 2 == 0) 0.14f else 0f, 0.5f)), 200)?.let(said::add)
        assertEquals(listOf("המטרה במרכז"), said)
        assertEquals(State.CENTRED, g.view.state)
    }

    @Test fun oneBadPictureDoesNotChangeTheCueAndRepeatsAreSpaced() {
        val g = FramingGuide(); val said = mutableListOf<Long>()
        for (i in 0 until 200) if (g.frame(i * 100L, if (i % 9 == 8) emptyList() else listOf(Target(.8f, .5f)), 200) != null) said += i * 100L
        assertEquals(State.OFF_CENTRE, g.view.state)
        assertTrue("$said", said.size in 2..3)
        assertTrue(said.zipWithNext().all { (a, b) -> b - a >= FramingGuide.REPEAT_MS })
    }

    @Test fun losingACentredTargetStopsTheClaimAtOnceAndOldPicturesAreStale() {
        val (g, _) = guide(pic = picture(160 to 120))
        assertEquals(State.CENTRED, g.view.state)
        g.frame(3_100, emptyList(), 200)
        assertNotEquals(State.CENTRED, g.view.state)
        assertTrue(g.fresh(3_200)); assertFalse(g.fresh(5_000))
        g.tick(5_000)
        assertEquals(State.STALE, g.view.state)
    }

    @Test fun calibratedAimMovesTheTargetPosition() {
        assertEquals(State.CENTRED, guide(Aim(0.3f, 0f), picture(256 to 120)).first.view.state)
        assertTrue(guide(Aim(0.3f, 0f), picture(160 to 120)).first.view.text.contains("משמאל"))
    }

    // ---------------------------------------------------------------------- approval for one capture
    @Test fun confirmationWorksOnceAndOnlyWithACurrentPicture() {
        val s = FramingSession(FramingPurpose.PHOTO, 0)
        assertEquals(FramingSession.Result.STALE, s.confirm(1_000, false, false))
        assertEquals(FramingSession.Result.GO, s.confirm(1_500, true, false))
        assertEquals(FramingSession.Result.CLOSED, s.confirm(1_501, true, false))
    }

    @Test fun pendingPcApprovalAndTimeoutCloseIt() {
        val s = FramingSession(FramingPurpose.VIDEO, 0)
        assertEquals(FramingSession.Result.CLOSED, s.confirm(1_000, true, true))
        assertEquals("closed for good", FramingSession.Result.CLOSED, s.confirm(1_100, true, false))
        val late = FramingSession(FramingPurpose.PHOTO, 0)
        assertEquals(1, late.secondsLeft(59_500))
        assertEquals(FramingSession.Result.CLOSED, late.confirm(60_000, true, false))
    }

    @Test fun wordsAreExact() {
        assertEquals(FramingSession.Say.CONFIRM, FramingSession.parse("כן."))
        assertEquals(FramingSession.Say.CANCEL, FramingSession.parse("בטל"))
        assertEquals(FramingSession.Say.RETRY, FramingSession.parse("נסה שוב"))
        assertNull(FramingSession.parse("כן תמחק את הקובץ"))
        assertNull(FramingSession.parse("מה השעה"))
    }

    // ---------------------------------------------------------------------- calibration
    @Test fun tapMapsBackThroughBarsRotationMirrorAndCrop() {
        for (turn in listOf(0, 90, 180, 270)) for (mirror in listOf(false, true)) for (crop in listOf(PictureMap.Crop(), PictureMap.Crop(.1f, .2f, .9f, .8f))) {
            val m = PictureMap(320, 240, 1000, 500, turn, mirror, crop)
            for ((x, y) in listOf(.5f to .5f, .3f to .6f, .8f to .25f)) {
                val (vx, vy) = m.toView(x, y)
                val (bx, by) = m.toSource(vx, vy)!!
                assertEquals(x, bx, 1e-4f); assertEquals(y, by, 1e-4f)
            }
        }
        val m = PictureMap(320, 240, 1000, 500)
        assertNull("bar", m.toSource(10f, 250f))
        assertEquals(500 * 4 / 3f, m.width, .1f)
        val r = PictureMap(320, 240, 240, 320, 90)
        val (x, y) = r.toView(0f, 0f)          // the source's top left goes to the top right after a quarter turn
        assertEquals(240f, x, .1f); assertEquals(0f, y, .1f)
        val f = PictureMap(320, 240, 320, 240, 0, true)
        assertEquals(-.25f, f.aimAt(240f, 120f)!!.x, 1e-4f)
    }

    @Test fun aimIsClampedStoredAndRejectedWhenBroken() {
        assertEquals(Aim(.44f, -.44f), Aim(.5f, -.5f).clamped())
        assertEquals(Aim(.1f, -.2f), Aim.decode(Aim(.1f, -.2f).encode()))
        for (bad in listOf(null, "", "x,y", "0.1", "3,0", "NaN,0")) assertNull(Aim.decode(bad))
    }

    @Test fun colourSampleFollowsTheAimAndStaysInside() {
        val y = ByteArray(w * h) { i -> if (i % w >= 200) 235.toByte() else 16 }
        val c = ByteArray(w / 2 * h / 2) { 128.toByte() }
        fun p(b: ByteArray, row: Int) = ColourProbe.Plane(ByteBuffer.wrap(b), row, 1)
        val f = ColourProbe.Frame(p(y, w), p(c, w / 2), p(c, w / 2), 0, 0, w, h, false, false)
        assertEquals(0, f.centre().r)
        assertEquals(255, f.centre(Aim(.3f, 0f)).r)
        for (a in listOf(Aim(.5f, .5f), Aim(-.5f, -.5f), Aim(9f, -9f))) f.centre(a)   // no index outside the picture
    }

    @Test fun cameraHasOneOwner() {
        val lease = CameraLease()
        val a = lease.acquire(CameraLease.Use.VIDEO)!!
        for (u in CameraLease.Use.entries) assertNull(lease.acquire(u))
        a.release(); a.release()
        val b = lease.acquire(CameraLease.Use.STILL)!!
        a.release()                       // a late release of an old ticket cannot free the new owner
        assertTrue(b.held); assertEquals(CameraLease.Use.STILL, lease.holder)
        b.release(); assertNull(lease.holder)
    }
}
