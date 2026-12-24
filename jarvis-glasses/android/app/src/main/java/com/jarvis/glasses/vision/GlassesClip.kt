package com.jarvis.glasses.vision

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Surface
import com.jarvis.glasses.glasses.LensMooGlasses
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/** Only the already supported preview is used. No audio, second socket, new camera opcodes or network. */
internal object GlassesClip {
    private data class Packet(val bytes: ByteArray, val us: Long)
    fun record(context: Context, glasses: LensMooGlasses, surface: Surface, running: () -> Boolean,
               discard: () -> Boolean, tick: (Int) -> Unit): Uri? {
        val clip = AvcClip()
        val packets = ArrayBlockingQueue<Packet>(32)
        val overflow = AtomicBoolean()
        val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var width = 320
        var height = 240
        var rendered = false
        var previous = -1
        try {
            decoder.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,width,height),surface,null,0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            val started = SystemClock.elapsedRealtime()
            var last = started
            glasses.samplePreview({ bytes ->
                if (!packets.offer(Packet(bytes,SystemClock.elapsedRealtimeNanos()/1000))) overflow.set(true)
            }) pump@{
                val now = SystemClock.elapsedRealtime()
                if (!running() || !surface.isValid || overflow.get() || now-started >= 60_000 ||
                    now-last > 8_000 || (!rendered && now-started > 10_000)) return@pump false
                val slot = if (packets.isNotEmpty()) decoder.dequeueInputBuffer(2_000) else -1
                if (slot >= 0) {
                    val packet = packets.remove()
                    if (!clip.append(packet.bytes,packet.us)) return@pump false
                    decoder.getInputBuffer(slot)!!.apply { clear(); put(packet.bytes) }
                    decoder.queueInputBuffer(slot,0,packet.bytes.size,packet.us,0)
                }
                while (true) {
                    val out = decoder.dequeueOutputBuffer(info,0)
                    if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val fmt = decoder.outputFormat
                        width = fmt.getInteger(MediaFormat.KEY_WIDTH)
                        height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                        continue
                    }
                    if (out < 0) break
                    decoder.releaseOutputBuffer(out,info.size > 0)
                    if (info.size > 0) { last = now; rendered = true }
                }
                if (rendered && clip.frames.isNotEmpty() && previous != clip.seconds) {
                    previous = clip.seconds
                    tick(previous)
                }
                true
            }
        } finally { decoder.release() }
        if (discard() || !rendered || !clip.ready) return null
        val temp = File.createTempFile("daily-", ".mp4", context.cacheDir)
        try {
            val mux = MediaMuxer(temp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,width,height).apply {
                    setByteBuffer("csd-0",ByteBuffer.wrap(checkNotNull(clip.sps)))
                    setByteBuffer("csd-1",ByteBuffer.wrap(checkNotNull(clip.pps)))
                }
                val track = mux.addTrack(format)
                mux.start()
                val info = MediaCodec.BufferInfo()
                clip.frames.forEach { frame ->
                    info.set(0,frame.bytes.size,frame.us,if (frame.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    mux.writeSampleData(track,ByteBuffer.wrap(frame.bytes),info)
                }
                mux.stop()
            } finally { mux.release() }
            val probe = MediaMetadataRetriever()
            try {
                probe.setDataSource(temp.absolutePath)
                val image = checkNotNull(probe.getFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
                image.recycle()
            } finally { probe.release() }
            if (discard()) return null
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME,"JARVIS_${System.currentTimeMillis()}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE,"video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH,"Movies/JARVIS")
                put(MediaStore.Video.Media.IS_PENDING,1)
            }
            val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,values))
            try {
                checkNotNull(resolver.openOutputStream(uri)).use { out -> temp.inputStream().use { it.copyTo(out) } }
                check(!discard())
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING,0)
                check(resolver.update(uri,values,null,null)==1)
                return uri
            } catch (e: Exception) { resolver.delete(uri,null,null); throw e }
        } finally { temp.delete() }
    }
}
