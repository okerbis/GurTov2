package com.jarvis.glasses.vision

/** The existing preview supplies Annex B packets. Keep the compressed data, normalize 3/4-byte prefixes, cut only
 * at a decodable random-access picture, and store every picture (all of its slices) as exactly one sample. */
internal class AvcClip(private val limit: Int = 16 * 1024 * 1024) {
    data class Frame(val bytes: ByteArray, val us: Long, val key: Boolean)
    enum class Added { PICTURE, CONTINUED, IGNORED, DAMAGED, CHANGED, FULL, TOO_LONG }

    var sps: ByteArray? = null
        private set
    var pps: ByteArray? = null
        private set
    var initialSps: ByteArray? = null
        private set
    var initialPps: ByteArray? = null
        private set
    var refreshes = 0
        private set
    var restarts = 0
        private set
    var incompatible = false
        private set
    private var pending = false
    val frames = mutableListOf<Frame>()
    private var size = 0
    private var start = 0L
    private var lastType = 0
    val ready get() = frames.size >= 2 && frames.last().us >= 250_000
    val seconds get() = ((frames.lastOrNull()?.us ?: 0) / 1_000_000).toInt()

    /** False requests a clean stop, e.g. capacity reached or codec parameters changed. */
    fun append(packet: ByteArray, elapsedUs: Long): Boolean =
        add(packet, elapsedUs) in setOf(Added.PICTURE, Added.CONTINUED, Added.IGNORED)

    fun add(packet: ByteArray, elapsedUs: Long): Added {
        val nals = split(packet) ?: return Added.DAMAGED
        val newSps = nals.lastOrNull { it.type == 7 }?.bytes ?: sps
        val newPps = nals.lastOrNull { it.type == 8 }?.bytes ?: pps
        if (frames.isNotEmpty() && (!newSps.contentEquals(sps) || !newPps.contentEquals(pps))) {
            val before = size()
            val after = newSps?.let { runCatching { dimensions(it) }.getOrNull() }
            if (before == null || after == null || newPps == null || newPps.size < 6) {
                incompatible = true
                return Added.CHANGED
            }
            if (before != after) {
                // Some cameras start with a short, different-size warm-up burst.
                // Never combine different resolutions in a single MP4 track.
                if (restarts != 0 || elapsedUs - start !in 0L until 500_000L ||
                    nals.none { it.type == 5 && it.first }) {
                    incompatible = true
                    return Added.CHANGED
                }
                frames.clear()
                size = 0
                lastType = 0
                restarts++
                pending = false
            } else pending = true
        }
        sps = newSps; pps = newPps
        var result = Added.IGNORED
        // An access unit delimiter or parameter set also starts a new picture.
        var boundary = false
        for (n in nals) {
            if (n.type in 7..9) { boundary = true; continue }
            if (n.type != 1 && n.type != 5) continue
            if (sps == null || pps == null || (frames.isEmpty() && n.type != 5)) continue
            if (size + n.bytes.size > limit) return Added.FULL
            if (!n.first && !boundary && frames.isNotEmpty() && lastType == n.type) {
                val f = frames.removeAt(frames.lastIndex)
                frames += f.copy(bytes = f.bytes + n.bytes)
                if (result != Added.PICTURE) result = Added.CONTINUED
            } else {
                // The start of this picture was lost. A partial picture would only be shown as damage.
                if (!n.first) return Added.DAMAGED
                if (frames.size >= MAX_FRAMES) return Added.FULL
                if (frames.isEmpty()) {
                    start = elapsedUs
                    initialSps = sps
                    initialPps = pps
                }
                // MP4 tracks use 90 kHz ticks. Burst arrivals keep their order and at least one millisecond each.
                val pts = maxOf(elapsedUs - start, (frames.lastOrNull()?.us ?: -MIN_STEP_US) + MIN_STEP_US)
                if (pts > MAX_US) return Added.TOO_LONG
                // Preserve the original track headers. Supply replacements with the
                // first picture that uses them, even when received separately.
                val bytes = if (pending) {
                    val a = checkNotNull(sps)
                    val b = checkNotNull(pps)
                    if (size + a.size + b.size + n.bytes.size > limit) return Added.FULL
                    size += a.size + b.size
                    pending = false
                    refreshes++
                    a + b + n.bytes
                } else n.bytes
                frames += Frame(bytes, pts, n.type == 5)
                lastType = n.type
                result = Added.PICTURE
            }
            size += n.bytes.size
            boundary = false
        }
        return result
    }

    /** Picture size from the parameter set, so the file does not depend on the preview decoder. */
    fun size(): Pair<Int, Int>? = sps?.let { runCatching { dimensions(it) }.getOrNull() }

    internal class Nal(val type: Int, val first: Boolean, val bytes: ByteArray)

    companion object {
        const val MAX_US = 60_000_000L
        const val MAX_FRAMES = 3600
        const val MIN_STEP_US = 1_000L

        /** Null when the packet is not a sequence of non-empty units that starts with a start code. */
        internal fun split(packet: ByteArray): List<Nal>? {
            val offsets = mutableListOf<Pair<Int, Int>>()
            var i = 0
            while (i + 2 < packet.size) {
                if (packet[i].toInt() == 0 && packet[i + 1].toInt() == 0 && packet[i + 2].toInt() == 1) {
                    offsets.add((if (i > 0 && packet[i - 1].toInt() == 0) i - 1 else i) to i + 3)
                    i += 3
                } else i++
            }
            if (offsets.isEmpty() || offsets.first().first != 0) return null
            return offsets.mapIndexed { n, (_, from) ->
                val to = offsets.getOrNull(n + 1)?.first ?: packet.size
                if (to <= from) return null
                val type = packet[from].toInt() and 31
                if ((type == 1 || type == 5) && to - from < 2) return null
                // first_mb_in_slice is the first ue(v) after the header: zero is a single 1 bit.
                Nal(type, to - from > 1 && packet[from + 1].toInt() < 0, byteArrayOf(0, 0, 0, 1) + packet.copyOfRange(from, to))
            }
        }

        fun startsAtKey(packet: ByteArray) = split(packet)?.any { it.type == 5 && it.first } == true

        private fun dimensions(sps: ByteArray): Pair<Int, Int>? {
            val raw = java.io.ByteArrayOutputStream()
            var zeros = 0
            for (b in sps.drop(5)) {
                if (zeros >= 2 && b.toInt() == 3) { zeros = 0; continue }
                raw.write(b.toInt()); zeros = if (b.toInt() == 0) zeros + 1 else 0
            }
            val d = raw.toByteArray()
            var at = 0
            fun bit(): Int { val v = (d[at shr 3].toInt() shr (7 - (at and 7))) and 1; at++; return v }
            fun ue(): Int { var n = 0; while (bit() == 0) { n++; require(n < 31) }; var v = 1; repeat(n) { v = (v shl 1) or bit() }; return v - 1 }
            fun se(): Int { val v = ue(); return if (v and 1 == 1) (v + 1) / 2 else -(v / 2) }
            val profile = d[0].toInt() and 255
            at = 24
            ue()
            var chroma = 1
            if (profile in listOf(100, 110, 122, 244, 44, 83, 86, 118, 128)) {
                chroma = ue(); if (chroma == 3) bit()
                ue(); ue(); bit()
                if (bit() == 1) repeat(if (chroma == 3) 12 else 8) { k ->
                    if (bit() == 1) {
                        var last = 8; var next = 8
                        repeat(if (k < 6) 16 else 64) { if (next != 0) next = (last + se() + 256) % 256; if (next != 0) last = next }
                    }
                }
            }
            ue()
            when (ue()) { 0 -> ue(); 1 -> { bit(); se(); se(); repeat(ue()) { se() } } }
            ue(); bit()
            val wide = ue() + 1; val high = ue() + 1
            val framesOnly = bit(); if (framesOnly == 0) bit()
            bit()
            var w = wide * 16; var h = high * 16 * (2 - framesOnly)
            if (bit() == 1) {
                val cx = if (chroma == 1 || chroma == 2) 2 else 1
                val cy = (if (chroma == 1) 2 else 1) * (2 - framesOnly)
                w -= (ue() + ue()) * cx; h -= (ue() + ue()) * cy
            }
            return if (w in 16..4096 && h in 16..4096) w to h else null
        }
    }
}
