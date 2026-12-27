package com.jarvis.glasses.vision

import android.graphics.ImageFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import com.jarvis.glasses.glasses.LensMooGlasses

/** Live pictures for the framing screen. Pictures stay in memory for one callback; nothing is stored or sent. */
internal object LensPreview {
    fun run(glasses: LensMooGlasses, active: () -> Boolean, onFrame: (ColourProbe.Frame) -> Unit) {
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            codec.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 320, 240).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            }, null, null, 0)
            codec.start()
            val packets = ArrayDeque<ByteArray>()
            var needKey = false
            val info = MediaCodec.BufferInfo()
            var pts = 0L
            glasses.samplePreview({ p ->
                synchronized(packets) {
                    // Falling behind: drop the backlog and continue at a picture that can be decoded alone.
                    if (packets.size >= 32) { packets.clear(); needKey = true }
                    if (!needKey || AvcClip.startsAtKey(p)) { needKey = false; packets.addLast(p) }
                }
            }) {
                if (!active()) return@samplePreview false
                while (true) {
                    val packet = synchronized(packets) { packets.firstOrNull() } ?: break
                    val input = codec.dequeueInputBuffer(0)
                    if (input < 0) break
                    codec.getInputBuffer(input)!!.apply { clear(); put(packet) }
                    codec.queueInputBuffer(input, 0, packet.size, pts, 0)
                    pts += 33_333
                    synchronized(packets) { if (packets.firstOrNull() === packet) packets.removeFirst() }
                }
                val out = codec.dequeueOutputBuffer(info, 0)
                if (out >= 0) try {
                    if (info.size > 0) codec.getOutputImage(out)?.use { image ->
                        require(image.format == ImageFormat.YUV_420_888)
                        val planes = image.planes.map { ColourProbe.Plane(it.buffer, it.rowStride, it.pixelStride) }
                        val crop = image.cropRect
                        val f = codec.getOutputFormat(out)
                        onFrame(ColourProbe.Frame(planes[0], planes[1], planes[2], crop.left, crop.top, crop.width(), crop.height(),
                            f.getInteger(MediaFormat.KEY_COLOR_RANGE, 0) == MediaFormat.COLOR_RANGE_FULL,
                            f.getInteger(MediaFormat.KEY_COLOR_STANDARD, 0) == MediaFormat.COLOR_STANDARD_BT709))
                    }
                } finally { codec.releaseOutputBuffer(out, false) }
                true
            }
        } finally { codec.release() }
    }
}
