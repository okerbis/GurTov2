/*
 * Adapted from CyanBridge PR #32 LensMooSession.video (Apache-2.0).
 * Bounded standalone reassembly, no logging, no retained frames after a session.
 */
package com.jarvis.glasses.glasses

internal class LensMooVideo {
    private class Group(val start: Long) {
        val parts = mutableMapOf<Int, ByteArray>()
        var last: Int? = null
        var bytes = 0
    }
    private val groups = mutableMapOf<Int, Group>()

    // Input is a complete CRC-checked frame from LensMooProtocol.Parser.
    fun accept(frame: ByteArray, now: Long = System.nanoTime()): ByteArray? {
        require(frame.size >= 16 && frame[0].toInt() == 0x1e)
        val kind = frame[4].toInt() and 7
        val total = ((frame[4].toInt() and 248) shl 5) or (frame[5].toInt() and 255)
        var data = frame.copyOfRange(16, frame.size)
        require(kind <= 3 && groups.values.none { now - it.start > 5_000_000_000L })
        if (kind != 0) {
            require(data.size >= 4)
            val index = data.u32(0)
            require(index in 0..4096 && (kind == 1) == (index == 0))
            val key = ((frame[1].toInt() and 255) shl 16) or total
            val g = groups.getOrPut(key) { Group(now) }
            require(groups.size <= 8)
            val part = data.copyOfRange(4, data.size)
            val old = g.parts.put(index, part)
            if (old == null) g.bytes += part.size else require(old.contentEquals(part))
            require(g.bytes <= 65535)
            if (kind == 3) {
                require(g.last == null || g.last == index)
                g.last = index
            }
            val last = g.last ?: return null
            require(g.parts.keys.all { it <= last })
            if (g.parts.size != last + 1) return null
            data = ByteArray(g.bytes)
            var offset = 0
            for (i in 0..last) {
                val chunk = g.parts.getValue(i)
                chunk.copyInto(data, offset)
                offset += chunk.size
            }
            groups.remove(key)
        }
        require(data.size in 9..65535 && (total == 0 || total == data.size) && data.u32(1) == data.size - 5)
        require(data[5].toInt() == 0 && data[6].toInt() == 0 &&
            (data[7].toInt() == 1 || (data[7].toInt() == 0 && data[8].toInt() == 1)))
        return data.copyOfRange(5, data.size)
    }
}
