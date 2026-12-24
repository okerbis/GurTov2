package com.jarvis.glasses.vision

/** The existing preview supplies one Annex B access unit per packet. Keep the compressed data,
 * normalize 3/4-byte prefixes, and cut only at a decodable random-access picture. */
internal class AvcClip(private val limit: Int = 16 * 1024 * 1024) {
    data class Frame(val bytes: ByteArray, val us: Long, val key: Boolean)
    var sps: ByteArray? = null
        private set
    var pps: ByteArray? = null
        private set
    val frames = mutableListOf<Frame>()
    private var size = 0
    private var start = 0L
    val ready get() = frames.size >= 2 && frames.last().us >= 250_000
    val seconds get() = ((frames.lastOrNull()?.us ?: 0) / 1_000_000).toInt()

    /** False requests a clean stop, e.g. capacity reached or codec parameters changed. */
    fun append(packet: ByteArray, elapsedUs: Long): Boolean {
        val offsets = mutableListOf<Pair<Int,Int>>()
        var i = 0
        while (i+2 < packet.size) {
            if (packet[i].toInt() == 0 && packet[i+1].toInt() == 0 && packet[i+2].toInt() == 1) {
                offsets.add((if (i > 0 && packet[i-1].toInt() == 0) i-1 else i) to i+3)
                i += 3
            } else i++
        }
        if (offsets.isEmpty() || offsets.first().first != 0) return false
        val picture = java.io.ByteArrayOutputStream()
        var key = false
        offsets.forEachIndexed { n, (_,from) ->
            val to = offsets.getOrNull(n+1)?.first ?: packet.size
            if (to <= from) return false
            val type = packet[from].toInt() and 31
            if (type in listOf(1,5,7,8)) {
                val nal = byteArrayOf(0,0,0,1) + packet.copyOfRange(from,to)
                when (type) {
                    7 -> { if (frames.isNotEmpty() && !nal.contentEquals(sps)) return false; sps = nal }
                    8 -> { if (frames.isNotEmpty() && !nal.contentEquals(pps)) return false; pps = nal }
                    else -> { if (type == 5) key = true; picture.write(nal) }
                }
            }
        }
        if (picture.size() == 0 || sps == null || pps == null) return true
        if (frames.isEmpty()) { if (!key) return true; start = elapsedUs }
        size += picture.size()
        if (size > limit || frames.size >= 3600) return false
        val pts = maxOf(elapsedUs - start, (frames.lastOrNull()?.us ?: -1L)+1L)
        if (pts > 60_000_000) return false
        frames += Frame(picture.toByteArray(), pts, key)
        return true
    }
}
