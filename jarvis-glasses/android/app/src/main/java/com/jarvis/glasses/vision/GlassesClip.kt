package com.jarvis.glasses.vision

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Surface
import com.jarvis.glasses.glasses.LensMooGlasses
import java.io.File
import java.nio.ByteBuffer

/** Only the already supported preview is used. No audio, second socket, new camera opcodes or network. */
internal object GlassesClip {
    class Result(val uri: Uri?, val messageHe: String, val report: String, val partial: Boolean)

    /** What the recorder needs from the camera link. */
    internal interface Link {
        val connected: Boolean
        val counts: Pair<Int, Int>
        fun preview(deliver: (ByteArray) -> Unit, active: () -> Boolean)
    }

    fun record(context: Context, glasses: LensMooGlasses, surface: Surface, stop: () -> StopReason?, previewOnly: Boolean = false, tick: (Int) -> Unit) =
        if (previewOnly) live(glasses, surface, stop, tick) else record(context, object : Link {
            override val connected get() = glasses.connected
            override val counts get() = glasses.previewCounts
            override fun preview(deliver: (ByteArray) -> Unit, active: () -> Boolean) = glasses.samplePreview(deliver, active)
        }, surface, stop, tick)

    /** Preview follows the lab decoder path without recording or retaining a clip. */
    private fun live(glasses: LensMooGlasses, surface: Surface, stop: () -> StopReason?, tick: (Int) -> Unit): Result {
        val stats = ClipStats()
        val packets = java.util.concurrent.ArrayBlockingQueue<ByteArray>(12)
        val start = SystemClock.elapsedRealtime()
        var last = start
        var shown = 0
        var decoder: SurfacePreview? = null
        try {
            val screen = SurfacePreview(surface, stats)
            decoder = screen
            glasses.samplePreview({ packets.offer(it) }) {
                val now = SystemClock.elapsedRealtime()
                if (stop() != null || !surface.isValid || now - start >= 60000 || now - last >= 8000) false
                else {
                    packets.peek()?.let { if (screen.feed(it)) packets.poll() }
                    val frames = screen.drain()
                    if (frames > 0) {
                        if (shown == 0) tick(0)
                        shown += frames
                        last = now
                    }
                    true
                }
            }
        } catch (_: Exception) { stats.previewFailed = true }
        finally { runCatching { decoder?.release() }; packets.clear() }
        val stalled = SystemClock.elapsedRealtime() - last >= 8000
        val message = if (stats.previewFailed || stalled || shown < 2) "התצוגה נקטעה. אפשר להעתיק דוח קצר."
            else "התצוגה הסתיימה ללא שמירה. לחץ התחל צילום להקלטה."
        return Result(null, message, "Live preview only. Rendered: $shown  stalled: $stalled  failed: ${stats.previewFailed}", false)
    }

    /** Screen side only. Its failures and delays cannot reach the recorded pictures. */
    private class SurfacePreview(private val surface: Surface, private val stats: ClipStats) : ClipRecorder.Preview {
        private val info = MediaCodec.BufferInfo()
        private val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        init {
            try {
                decoder.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 320, 240), surface, null, 0)
                decoder.start()
            } catch (e: Exception) { decoder.release(); throw e }
        }
        override fun feed(packet: ByteArray): Boolean {
            val slot = decoder.dequeueInputBuffer(0)
            if (slot < 0) return false
            decoder.getInputBuffer(slot)!!.apply { clear(); put(packet) }
            decoder.queueInputBuffer(slot, 0, packet.size, SystemClock.elapsedRealtimeNanos() / 1000, 0)
            return true
        }
        override fun drain(): Int {
            var shown = 0
            while (true) {
                val out = decoder.dequeueOutputBuffer(info, 0)
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                if (out < 0) return shown
                val picture = info.size > 0
                if (picture) stats.decoderOut++
                // Render immediately as in Lens Lab.
                if (picture && surface.isValid) { decoder.releaseOutputBuffer(out, true); shown++ }
                else decoder.releaseOutputBuffer(out, false)
            }
        }
        fun release() = decoder.release()
    }

    internal fun record(context: Context, link: Link, surface: Surface, stop: () -> StopReason?, tick: (Int) -> Unit): Result {
        val r = ClipRecorder(SystemClock.elapsedRealtime())
        var preview: SurfacePreview? = null
        var previous = -1
        var stage = "preview"
        try {
            preview = runCatching { SurfacePreview(surface, r.stats) }.getOrNull()
            if (preview == null) r.stats.previewFailed = true
            val screen: ClipRecorder.Preview = preview ?: object : ClipRecorder.Preview {
                override fun feed(packet: ByteArray) = true
                override fun drain() = 0
            }
            stage = "camera"
            link.preview({ r.offer(it, SystemClock.elapsedRealtimeNanos() / 1000) }) {
                val why = stop()
                if (why != null) { r.finish(why, SystemClock.elapsedRealtime()); false }
                else r.pump(SystemClock.elapsedRealtime(), screen).also {
                    val seconds = synchronized(r) { if (r.clip.frames.isEmpty()) -1 else r.clip.seconds }
                    if (seconds != previous) { previous = seconds; tick(seconds) }
                }
            }
            r.finish(StopReason.FAILED, SystemClock.elapsedRealtime())   // no effect when a reason is already known
        } catch (_: Exception) {
            // Pictures that arrived before the link failed are still worth saving.
            r.stats.failedStage = stage
            r.finish(if (link.connected) StopReason.FAILED else StopReason.DISCONNECTED, SystemClock.elapsedRealtime())
        } finally { runCatching { preview?.release() } }
        link.counts.let { (chunks, expired) -> r.stats.chunks = chunks; r.stats.expired = expired }

        fun cancelled() = stop() in setOf(StopReason.CANCELLED, StopReason.VISION_OFF)
        fun failed(message: String) = Result(null, message, r.report(), false)
        if (cancelled()) r.finish(StopReason.CANCELLED, SystemClock.elapsedRealtime())
        if (!r.verdict().publish) return failed(r.messageHe())
        val temp = File.createTempFile("daily-", ".mp4", context.cacheDir)
        try {
            stage = "mux"
            mux(r.clip, temp, r.stats)
            if (cancelled()) { r.finish(StopReason.CANCELLED, SystemClock.elapsedRealtime()); return failed(r.messageHe()) }
            stage = "verify"
            val times = decode(temp)
            r.stats.checked = times.size
            check(ClipRecorder.playable(times, r.clip.frames.last().us, maxOf(500_000L, r.stats.maxGapMs * 1000 + 100_000)))
            if (cancelled()) { r.finish(StopReason.CANCELLED, SystemClock.elapsedRealtime()); return failed(r.messageHe()) }
            stage = "save"
            return Result(publish(context, temp, ::cancelled), r.messageHe(), r.report(), r.verdict() == ClipVerdict.PARTIAL)
        } catch (_: Exception) {
            if (cancelled()) { r.finish(StopReason.CANCELLED, SystemClock.elapsedRealtime()); return failed(r.messageHe()) }
            r.stats.failedStage = stage
            return failed(when (stage) {
                "save" -> "הסרטון צולם אבל השמירה בגלריה נכשלה. בדוק מקום פנוי ונסה שוב."
                "verify" -> "הקובץ שנוצר לא מתנגן עד הסוף, ולכן לא נשמר. נסה שוב."
                else -> "לא הצלחתי ליצור קובץ וידאו. בדוק מקום פנוי ונסה שוב."
            })
        } finally { temp.delete() }
    }

    internal fun mux(clip: AvcClip, file: File, stats: ClipStats) {
        val (width, height) = clip.size() ?: (320 to 240)
        val mux = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val track = mux.addTrack(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(checkNotNull(clip.initialSps)))
                setByteBuffer("csd-1", ByteBuffer.wrap(checkNotNull(clip.initialPps)))
            })
            mux.start()
            val info = MediaCodec.BufferInfo()
            clip.frames.forEach { frame ->
                info.set(0, frame.bytes.size, frame.us, if (frame.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                mux.writeSampleData(track, ByteBuffer.wrap(frame.bytes), info)
                stats.muxed++
            }
            mux.stop()
        } finally { mux.release() }
    }

    /** Decodes the finished file and returns the time of every picture that came out. */
    internal fun decode(file: File, picture: (MediaCodec, Int, Long) -> Unit = { _, _, _ -> }): List<Long> {
        val source = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            source.setDataSource(file.absolutePath)
            check(source.trackCount == 1)
            val format = source.getTrackFormat(0)
            source.selectTrack(0)
            val codec = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
            decoder = codec
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            val times = mutableListOf<Long>()
            var ended = false
            var progress = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - progress < 5_000) {
                val slot = if (ended) -1 else codec.dequeueInputBuffer(5_000)
                if (slot >= 0) {
                    val n = source.readSampleData(codec.getInputBuffer(slot)!!, 0)
                    if (n < 0) { codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); ended = true }
                    else { codec.queueInputBuffer(slot, 0, n, source.sampleTime, 0); source.advance() }
                    progress = SystemClock.elapsedRealtime()
                }
                val out = codec.dequeueOutputBuffer(info, 5_000)
                if (out < 0) continue
                progress = SystemClock.elapsedRealtime()
                if (info.size > 0) { times += info.presentationTimeUs; picture(codec, out, info.presentationTimeUs) }
                val last = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                codec.releaseOutputBuffer(out, false)
                if (last) return times
            }
            error("decoder stopped")
        } finally {
            decoder?.release()
            source.release()
        }
    }

    private fun publish(context: Context, temp: File, cancelled: () -> Boolean): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "JARVIS_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/JARVIS")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { out -> temp.inputStream().use { it.copyTo(out) } }
            check(!cancelled())
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1)
            return uri
        } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
    }
}
