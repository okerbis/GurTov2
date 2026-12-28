package com.jarvis.glasses

import com.jarvis.glasses.glasses.LensMooProtocol
import com.jarvis.glasses.glasses.LensMooVideo
import com.jarvis.glasses.vision.AvcClip
import com.jarvis.glasses.vision.ClipRecorder
import com.jarvis.glasses.vision.ClipVerdict
import com.jarvis.glasses.vision.StopReason
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** CAM-01. Everything here is JVM only: MediaCodec, MediaMuxer and MediaStore are covered by the device check. */
class ClipRecorderTest {
    private val prefix = byteArrayOf(0, 0, 0, 1)
    private val config = prefix + byteArrayOf(103, 66, 22) + prefix + byteArrayOf(104, 72)
    private fun idr(n: Int) = prefix + byteArrayOf(101, 0x88.toByte(), n.toByte())
    private fun delta(n: Int) = prefix + byteArrayOf(65, 0x9a.toByte(), n.toByte(), 1)
    /** first_mb_in_slice > 0: the rest of the same picture. */
    private fun more(n: Int) = prefix + byteArrayOf(65, 0x10, n.toByte(), 1)

    private class Preview(var stuck: Boolean = false) : ClipRecorder.Preview {
        var fed = 0
        override fun feed(packet: ByteArray): Boolean { if (stuck) return false; fed++; return true }
        override fun drain() = 0
    }

    /** Fake clock: one packet every [stepMs], the pump runs after each. Returns false once the recorder stops. */
    private fun ClipRecorder.play(packets: List<ByteArray>, preview: ClipRecorder.Preview, from: Long = 0, stepMs: Long = 100): Long {
        var now = from
        for (p in packets) { offer(p, now * 1000); if (!pump(now, preview)) break; now += stepMs }
        return now
    }

    @Test fun oneStillPictureIsNeverASuccess() {
        val r = ClipRecorder(0)
        r.play(listOf(config + idr(1)), Preview())
        assertTrue(r.pump(500, Preview()))
        r.finish(StopReason.USER, 6_000)
        assertEquals(ClipVerdict.NO_MOTION_DATA, r.verdict())
        assertFalse(r.verdict().publish)
        assertTrue(r.messageHe(), r.messageHe().contains("תמונה אחת"))
    }

    @Test fun fragmentOfASecondIsNotSavedAsAVideo() {
        // The 0.6.3 rule (two pictures 250 ms apart) published this as a finished recording.
        val r = ClipRecorder(0)
        r.play(listOf(config + idr(1), delta(1), delta(2), delta(3)), Preview())
        r.finish(StopReason.USER, 400)
        assertEquals(ClipVerdict.TOO_SHORT, r.verdict())
    }

    @Test fun streamThatStallsAfterTheFirstPictureStopsWithAClearReason() {
        val r = ClipRecorder(0)
        val p = Preview()
        var now = r.play(listOf(config + idr(1)), p)
        while (r.pump(now, p) && now < 60_000) now += 100
        assertEquals(StopReason.STREAM_STALLED, r.stopReason)
        assertTrue("stopped at $now", now in 4_000..8_000)
        assertFalse(r.verdict().publish)
    }

    @Test fun laterStallKeepsThePartThatWasRecordedAndSaysSo() {
        val r = ClipRecorder(0)
        val p = Preview()
        var now = r.play(listOf(config + idr(1)) + (1..30).map(::delta), p)
        while (r.pump(now, p) && now < 60_000) now += 100
        assertEquals(StopReason.STREAM_STALLED, r.stopReason)
        assertEquals(ClipVerdict.PARTIAL, r.verdict())
        assertTrue(r.messageHe(), r.messageHe().contains("חלק"))
        assertEquals(3, r.clip.seconds)
    }

    @Test fun frozenPreviewDoesNotStopTheRecording() {
        val r = ClipRecorder(0)
        val p = Preview(stuck = true)
        r.play(listOf(config + idr(1)) + (1..170).map { if (it % 50 == 0) config + idr(it) else delta(it) }, p)
        assertNull(r.stopReason)
        assertEquals(171, r.clip.frames.size)          // every arriving picture is kept
        assertTrue(r.stats.previewDrops > 0)
        assertTrue(r.stats.queuePeak <= ClipRecorder.PREVIEW_QUEUE)
        p.stuck = false
        // The decoder must restart at a decodable picture, not in the middle of a broken chain.
        r.play((1..5).map(::delta), p, 17_100)
        assertEquals(0, p.fed)
        r.play(listOf(config + idr(9), delta(1)), p, 17_600)
        assertEquals(2, p.fed)
        r.finish(StopReason.USER, 18_000)
        assertEquals(ClipVerdict.OK, r.verdict())
    }

    @Test fun burstOverflowIsNotAStopReason() {
        // 0.6.3 stopped (and saved a fraction of a second) as soon as 32 packets waited for the decoder.
        val r = ClipRecorder(0)
        r.offer(config + idr(0), 0)
        repeat(100) { r.offer(delta(it), it * 20_000L) }
        assertTrue(r.pump(2_000, Preview()))
        assertEquals(101, r.clip.frames.size)
    }

    @Test fun damagedPacketIsSkippedAndManyStopThePart() {
        val r = ClipRecorder(0)
        val p = Preview()
        var now = r.play(listOf(config + idr(1)) + (1..20).map(::delta) + listOf(byteArrayOf(9, 9, 9)) + (1..20).map(::delta), p)
        assertNull(r.stopReason)
        assertEquals(41, r.clip.frames.size)
        assertEquals(1, r.stats.rejected)
        now = r.play(List(20) { byteArrayOf(9, 9) }, p, now)
        assertEquals(StopReason.BAD_DATA, r.stopReason)
        assertEquals(ClipVerdict.PARTIAL, r.verdict())
    }

    @Test fun changedParametersEndTheClipInsteadOfCorruptingIt() {
        val r = ClipRecorder(0)
        r.play(listOf(config + idr(1)) + (1..20).map(::delta) + listOf(prefix + byteArrayOf(103, 1, 2) + idr(4)), Preview())
        assertEquals(StopReason.FORMAT_CHANGED, r.stopReason)
        assertEquals(21, r.clip.frames.size)
        assertEquals(ClipVerdict.PARTIAL, r.verdict())
    }

    @Test fun slicesOfOnePictureBecomeOneSample() {
        for (split in listOf(false, true)) {
            val r = ClipRecorder(0)
            val packets = mutableListOf(config + idr(1))
            for (i in 1..20) if (split) { packets += delta(i); packets += more(i); packets += more(i + 40) }
                else packets += delta(i) + more(i) + more(i + 40)
            r.play(packets, Preview(), stepMs = 50)
            r.finish(StopReason.USER, 5_000)
            assertEquals("split=$split", 21, r.clip.frames.size)
            assertEquals(24, r.clip.frames.last().bytes.size)
        }
    }

    @Test fun timestampJitterStaysMonotonicAndMuxable() {
        val c = AvcClip()
        c.append(config + idr(1), 1_000_000)
        val arrivals = longArrayOf(1_100_000, 1_100_000, 1_090_000, 1_500_000, 1_499_999)
        arrivals.forEachIndexed { i, us -> assertTrue(c.append(delta(i), us)) }
        // A 90 kHz track timescale cannot hold microsecond steps, so they must be at least a millisecond.
        c.frames.zipWithNext { a, b -> assertTrue("${a.us} ${b.us}", b.us - a.us >= 1_000) }
        assertEquals(501_000, c.frames.last().us)
    }

    @Test fun cancelStopsAtOnceAndPublishesNothing() {
        val r = ClipRecorder(0)
        val p = Preview()
        val now = r.play(listOf(config + idr(1)) + (1..50).map(::delta), p)
        r.finish(StopReason.CANCELLED, now)
        assertFalse(r.pump(now, p))
        assertEquals(ClipVerdict.CANCELLED, r.verdict())
        r.offer(delta(7), now * 1000)
        assertEquals("late packets are ignored", 51, r.clip.frames.size)
        // A new recording starts clean.
        val again = ClipRecorder(now)
        assertEquals(0, again.stats.packets)
    }

    @Test fun lostPictureFlowRecoversWithinTheLimit() {
        val r = ClipRecorder(0)
        val p = Preview()
        var now = r.play(listOf(config + idr(1)) + (1..10).map(::delta), p)
        repeat(20) { assertTrue(r.pump(now, p)); now += 100 }           // two quiet seconds
        now = r.play((1..20).map(::delta), p, now)
        r.finish(StopReason.USER, now)
        assertEquals(ClipVerdict.OK, r.verdict())
        assertTrue(r.stats.maxGapMs in 2_000..2_300)
    }

    @Test fun stillSceneIsAValidVideo() {
        val r = ClipRecorder(0)
        val now = r.play(listOf(config + idr(1)) + List(100) { delta(5) }, Preview())
        r.finish(StopReason.USER, now)
        assertEquals(ClipVerdict.OK, r.verdict())
        assertEquals(10, r.clip.seconds)
    }

    @Test fun limitsEndTheRecordingAsASuccess() {
        val r = ClipRecorder(0)
        val p = Preview()
        var now = 0L
        r.offer(config + idr(1), 0)
        while (r.pump(now, p)) { now += 100; r.offer(delta(1), now * 1000) }
        assertEquals(StopReason.TIME_LIMIT, r.stopReason)
        assertEquals(ClipVerdict.OK, r.verdict())
        assertTrue(r.clip.frames.last().us <= 60_000_000)
    }

    @Test fun nothingArrivingIsReportedAsNoPicture() {
        val r = ClipRecorder(0)
        var now = 0L
        while (r.pump(now, Preview()) && now < 60_000) now += 100
        assertEquals(StopReason.NO_PICTURE, r.stopReason)
        assertEquals(ClipVerdict.NO_PICTURE, r.verdict())
    }

    @Test fun reportHasCountsAndReasonsButNoContent() {
        val r = ClipRecorder(0)
        val now = r.play(listOf(config + idr(1)) + (1..30).map(::delta), Preview())
        r.finish(StopReason.USER, now)
        val text = r.report()
        for (key in listOf("chunks", "packets", "queue peak", "drops", "pictures", "decoder", "rendered", "muxed", "pts", "max gap", "elapsed", "stop"))
            assertTrue(key + "\n" + text, text.contains(key))
        assertFalse(Regex("[0-9a-fA-F]{16,}").containsMatchIn(text))
        assertTrue(text.length < 700)
    }

    @Test fun playbackCheckNeedsPicturesAcrossTheWholeFile() {
        fun check(vararg at: Long) = ClipRecorder.playable(at.toList(), 10_000_000, 200_000)
        assertTrue(ClipRecorder.playable((0..100).map { it * 100_000L }, 10_000_000, 200_000))
        assertFalse("only the first frame", check(0))
        assertFalse("frozen after the start", check(0, 100_000, 200_000))
        assertFalse("no ending", ClipRecorder.playable((0..60).map { it * 100_000L }, 10_000_000, 200_000))
        assertFalse(check())
    }

    // ------------------------------------------------------------------ reassembly
    private fun frame(bytes: ByteArray, kind: Int, order: Int = 7) = LensMooProtocol.envelope(0x1e, order, 1, bytes, kind)

    @Test fun retransmittedLastFragmentDoesNotKillTheStreamLater() {
        val nal = prefix + byteArrayOf(103, 42, 1, 2)
        val body = byteArrayOf(0, nal.size.toByte(), 0, 0, 0) + nal
        val v = LensMooVideo()
        val first = frame(ByteArray(4) + body.copyOf(6), 1)
        val last = frame(byteArrayOf(1, 0, 0, 0) + body.copyOfRange(6, body.size), 3)
        assertNull(v.accept(first, 0))
        assertArrayEquals(nal, v.accept(last, 1))
        // The glasses repeat the final fragment when the acknowledgement was late. In 0.6.3 this opened a group
        // that never completed, and five seconds later the whole connection was closed.
        assertNull(v.accept(last, 2))
        assertTrue(v.repeated)
        assertArrayEquals(nal, v.accept(frame(body, 0, 9), 6_000_000_000L))
        assertFalse(v.repeated)
    }

    @Test fun incompletePictureIsDroppedNotFatal() {
        val nal = prefix + byteArrayOf(65, 42, 1, 2)
        val body = byteArrayOf(0, nal.size.toByte(), 0, 0, 0) + nal
        val v = LensMooVideo()
        assertNull(v.accept(frame(ByteArray(4) + body.copyOf(6), 1), 0))
        assertArrayEquals(nal, v.accept(frame(body, 0, 9), 6_000_000_000L))
        assertEquals(1, v.expired)
    }

    // ------------------------------------------------------------------ synthetic moving marker
    private fun units(name: String): List<ByteArray> {
        val b = checkNotNull(javaClass.classLoader!!.getResourceAsStream(name)).readBytes()
        val cuts = b.indices.filter { i -> i + 4 < b.size && b[i].toInt() == 0 && b[i+1].toInt() == 0 && b[i+2].toInt() == 0 &&
            b[i+3].toInt() == 1 && (b[i+4].toInt() and 31) == 9 } + b.size
        return (0 until cuts.lastIndex).map { b.copyOfRange(cuts[it], cuts[it + 1]) }
    }

    /** Through the real framing: envelope, fragments, reassembly, recorder. */
    private fun marker(name: String): AvcClip {
        val video = LensMooVideo()
        val r = ClipRecorder(0)
        val p = Preview()
        var now = 0L
        units(name).forEachIndexed { n, unit ->
            val body = byteArrayOf(0) + java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(unit.size).array() + unit
            val parts = body.toList().chunked(100).map { it.toByteArray() }
            val got = if (parts.size == 1) video.accept(frame(body, 0, n)) else parts.mapIndexed { i, part ->
                video.accept(frame(byteArrayOf(i.toByte(), 0, 0, 0) + part, if (i == 0) 1 else if (i == parts.lastIndex) 3 else 2, n))
            }.last()
            r.offer(checkNotNull(got), now * 1000)
            assertTrue(r.pump(now, p))
            now += 100
        }
        r.finish(StopReason.USER, now)
        assertEquals(ClipVerdict.OK, r.verdict())
        assertEquals(60, r.clip.frames.size)
        assertEquals(5_900_000, r.clip.frames.last().us)
        assertEquals(160 to 120, r.clip.size())
        return r.clip
    }

    @Test fun movingMarkerSurvivesTheProductionPath() { marker("moving_marker.h264"); marker("moving_marker_slices.h264") }

    /** Decodes the captured samples with FFmpeg when installed. This is not Android's muxer or decoder. */
    @Test fun movingMarkerIsAtDifferentPlacesWhenDecoded() {
        assumeTrue(runCatching { ProcessBuilder("ffmpeg", "-version").redirectErrorStream(true).start().run { inputStream.readBytes(); waitFor() } == 0 }.getOrDefault(false))
        for (name in listOf("moving_marker.h264", "moving_marker_slices.h264")) {
            val clip = marker(name)
            val file = File.createTempFile("marker", ".h264")
            try {
                file.outputStream().use { out -> out.write(clip.sps!!); out.write(clip.pps!!); clip.frames.forEach { out.write(it.bytes) } }
                val run = ProcessBuilder("ffmpeg", "-v", "error", "-i", file.path, "-f", "rawvideo", "-pix_fmt", "gray", "-").start()
                val raw = run.inputStream.readBytes()
                assertEquals("", String(run.errorStream.readBytes()))
                val size = 160 * 120
                assertEquals(60, raw.size / size)
                val x = listOf(0.1, 0.5, 0.9).map { f ->
                    val at = (59 * f).toInt() * size + 60 * 160
                    val lit = (0 until 160).filter { (raw[at + it].toInt() and 255) > 128 }
                    lit.average()
                }
                assertTrue("$name $x", x[1] - x[0] > 30 && x[2] - x[1] > 30)
            } finally { file.delete() }
        }
    }

    @Test fun previewRestoresConfigAfterOverflowAndPartialHeader() {
        val r = ClipRecorder(0)
        r.offer(config + idr(1), 0)
        repeat(ClipRecorder.PREVIEW_QUEUE) { r.offer(delta(it), (it + 1) * 100_000L) }
        r.offer(prefix + byteArrayOf(104,72) + idr(2), 2_000_000)
        var received = 0
        r.pump(2001, object : ClipRecorder.Preview {
            override fun feed(packet: ByteArray): Boolean {
                assertArrayEquals(config + idr(2), packet)
                received++
                return true
            }
            override fun drain() = 0
        })
        assertEquals(1, received)
        assertEquals(ClipRecorder.PREVIEW_QUEUE + 2, r.clip.frames.size)
    }

    @Test fun previewGetsSeparateParameterSetsWithItsFirstKeyPicture() {
        val r = ClipRecorder(0)
        val seen = mutableListOf<ByteArray>()
        val preview = object : ClipRecorder.Preview {
            override fun feed(packet: ByteArray): Boolean { seen += packet; return true }
            override fun drain() = 0
        }
        r.play(listOf(config, idr(1), delta(2)), preview)
        assertArrayEquals(config + idr(1), seen.first())
        assertArrayEquals(delta(2), seen.last())
        assertArrayEquals(idr(1), r.clip.frames.first().bytes)
        val inline = ClipRecorder(0)
        inline.play(listOf(config + idr(2)), preview)
        assertArrayEquals(config + idr(2), seen.last())
    }
}
