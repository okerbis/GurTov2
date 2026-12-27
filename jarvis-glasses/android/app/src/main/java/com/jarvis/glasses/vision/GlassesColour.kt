package com.jarvis.glasses.vision

import android.graphics.ImageFormat
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import com.jarvis.glasses.camera.Aim
import com.jarvis.glasses.glasses.LensMooGlasses
import java.util.concurrent.ArrayBlockingQueue

/** Runs on the glasses worker. The Bluetooth reader only offers compressed packets.
 * No filesystem, network, camera fallback, or retained image outside this request. */
internal object GlassesColour {
    enum class Mode { COLOUR, PHOTO, PRODUCT }
    data class Result(val sample: ColourProbe.Sample, val jpeg: ByteArray? = null, val code: String? = null)

    private fun encode(frame: ColourProbe.Frame): ByteArray {
        val bitmap = Bitmap.createBitmap(frame.pixels(), frame.width, frame.height, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    fun sample(glasses: LensMooGlasses, mode: Mode, aim: Aim = Aim.CENTRE, active: () -> Boolean): Result? {
        if (!active()) return null
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 320, 240)
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            codec.configure(format, null, null, 0)
            codec.start()
            val queue = ArrayBlockingQueue<ByteArray>(12)
            val info = MediaCodec.BufferInfo()
            val start = SystemClock.elapsedRealtime()
            var pts = 0L
            var result: Result? = null
            var lastScan = -1000L
            var first = 0L
            glasses.samplePreview({ queue.offer(it) }) pump@{
                val now = SystemClock.elapsedRealtime()
                if (!active() || now - start >= 7000) return@pump false
                if (result != null && when (mode) {
                        Mode.COLOUR -> now - first >= 350
                        Mode.PHOTO -> now - first >= 550
                        Mode.PRODUCT -> result?.code != null
                    }) return@pump false
                if (queue.isNotEmpty()) {
                    val input = codec.dequeueInputBuffer(0)
                    if (input >= 0) {
                        val packet = queue.remove()
                        codec.getInputBuffer(input)!!.apply { clear(); put(packet) }
                        codec.queueInputBuffer(input, 0, packet.size, pts, 0)
                        pts += 33_333
                    }
                }
                val out = codec.dequeueOutputBuffer(info, 0)
                if (out >= 0) try {
                    if (info.size > 0) codec.getOutputImage(out)?.use { image ->
                        require(image.format == ImageFormat.YUV_420_888)
                        val planes = image.planes.map { ColourProbe.Plane(it.buffer, it.rowStride, it.pixelStride) }
                        val crop = image.cropRect
                        val f = codec.getOutputFormat(out)
                        if (result == null) first = now
                        val frame = ColourProbe.Frame(planes[0], planes[1], planes[2],
                            crop.left, crop.top, crop.width(), crop.height(),
                            f.getInteger(MediaFormat.KEY_COLOR_RANGE, 0) == MediaFormat.COLOR_RANGE_FULL,
                            f.getInteger(MediaFormat.KEY_COLOR_STANDARD, 0) == MediaFormat.COLOR_STANDARD_BT709)
                        val sample = frame.centre(aim)
                        when (mode) {
                            Mode.COLOUR -> result = Result(sample)
                            Mode.PHOTO -> if (result == null || now - first >= 320) result = Result(sample, encode(frame))
                            Mode.PRODUCT -> if (now - lastScan >= 180) {
                                lastScan = now
                                result = Result(sample, code = ProductReader.scan(frame.luminance(), frame.width, frame.height))
                            }
                        }
                    }
                } finally { codec.releaseOutputBuffer(out, false) }
                true
            }
            return result.takeIf { active() }
        } finally {
            codec.release()
        }
    }
}
