package com.jarvis.glasses

import android.graphics.SurfaceTexture
import android.media.ImageReader
import android.media.MediaCodec
import android.net.Uri
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jarvis.glasses.vision.GlassesClip
import com.jarvis.glasses.vision.StopReason
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** CAM-01 on real Android codecs, muxer and MediaStore with synthetic pictures. No glasses are involved. */
@RunWith(AndroidJUnit4::class)
class ClipDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun units(name: String): List<ByteArray> {
        val b = inst.context.assets.open(name).use { it.readBytes() }
        val cuts = b.indices.filter { i -> i + 4 < b.size && b[i].toInt() == 0 && b[i+1].toInt() == 0 && b[i+2].toInt() == 0 &&
            b[i+3].toInt() == 1 && (b[i+4].toInt() and 31) == 9 } + b.size
        return (0 until cuts.lastIndex).map { b.copyOfRange(cuts[it], cuts[it + 1]) }
    }

    /** Plays the packets like the glasses do, then ends the recording. */
    private fun run(packets: List<ByteArray>, surface: Surface, end: StopReason? = StopReason.USER, stepMs: Long = 100): GlassesClip.Result {
        var done = false
        return GlassesClip.record(inst.targetContext, object : GlassesClip.Link {
            override val connected = true
            override val counts = packets.size to 0
            override fun preview(deliver: (ByteArray) -> Unit, active: () -> Boolean) {
                val feeder = Thread { packets.forEach { deliver(it); Thread.sleep(stepMs) }; done = true }.apply { start() }
                while (active()) Thread.sleep(2)
                feeder.join()
            }
        }, surface, { if (done) end else null }) {}
    }

    private fun markers(uri: Uri): Pair<List<Long>, List<Double>> {
        val copy = File.createTempFile("check", ".mp4", inst.targetContext.cacheDir)
        try {
            inst.targetContext.contentResolver.openInputStream(uri)!!.use { i -> copy.outputStream().use { i.copyTo(it) } }
            val x = mutableListOf<Double>()
            val times = GlassesClip.decode(copy) { codec: MediaCodec, out: Int, _: Long ->
                val y = codec.getOutputImage(out)!!.planes[0]
                val lit = (0 until 160).filter { (y.buffer.get(60 * y.rowStride + it * y.pixelStride).toInt() and 255) > 128 }
                x += lit.average()
            }
            return times to x
        } finally { copy.delete(); inst.targetContext.contentResolver.delete(uri, null, null) }
    }

    private fun moving(name: String, surface: Surface) {
        val result = run(units(name), surface)
        assertNotNull(result.messageHe + "\n" + result.report, result.uri)
        val (times, x) = markers(result.uri!!)
        assertEquals(result.report, 60, x.size)
        assertTrue(times.zipWithNext().all { (a, b) -> b > a })
        assertTrue("${times.last()}", times.last() > 5_500_000)
        fun at(part: Double) = x[(59 * part).toInt()]
        assertTrue("$x", at(.5) - at(.1) > 30 && at(.9) - at(.5) > 30)
    }

    @Test fun movingMarkerIsRecordedDecodedAndPublished() {
        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        try { moving("moving_marker.h264", surface) } finally { surface.release(); texture.release() }
    }

    @Test fun multiSlicePicturesAreRecorded() {
        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        try { moving("moving_marker_slices.h264", surface) } finally { surface.release(); texture.release() }
    }

    /** Nobody takes pictures from this surface, so the preview decoder gets stuck. The file must still be whole. */
    @Test fun stuckScreenDoesNotShortenTheVideo() {
        val reader = ImageReader.newInstance(160, 120, android.graphics.ImageFormat.YUV_420_888, 1)
        try { moving("moving_marker.h264", reader.surface) } finally { reader.close() }
    }

    @Test fun oneStillPictureIsNotPublished() {
        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        try {
            val result = run(units("moving_marker.h264").take(1), surface, end = null)
            assertNull(result.uri)
            assertTrue(result.report, result.report.contains("STREAM_STALLED"))
        } finally { surface.release(); texture.release() }
    }

    @Test fun cancelLeavesNoFile() {
        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        try { assertNull(run(units("moving_marker.h264").take(20), surface, StopReason.CANCELLED).uri) }
        finally { surface.release(); texture.release() }
    }
}
