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
    private val groups = LinkedHashMap<Int, Group>()
    /** Recently completed pictures, only to recognise a fragment that the glasses send again. */
    private val done = LinkedHashMap<Int, Group>()

    /** Chunks seen, and pictures abandoned because a fragment never came. Counts only. */
    var chunks = 0; private set
    var expired = 0; private set
    /** True when the last call was a repeat of a finished picture: acknowledge again, deliver nothing. */
    var repeated = false; private set

    // Input is a complete CRC-checked frame from LensMooProtocol.Parser.
    fun accept(frame: ByteArray, now: Long = System.nanoTime()): ByteArray? {
        require(frame.size >= 16 && frame[0].toInt() == 0x1e)
        chunks++
        repeated = false
        val kind = frame[4].toInt() and 7
        val total = ((frame[4].toInt() and 248) shl 5) or (frame[5].toInt() and 255)
        val key = ((frame[1].toInt() and 255) shl 16) or total
        var data = frame.copyOfRange(16, frame.size)
        require(kind <= 3)
        // One lost fragment costs one picture. It must not end the connection.
        while (groups.isNotEmpty() && now - groups.values.first().start > EXPIRY) { groups.remove(groups.keys.first()); expired++ }
        done.values.removeIf { now - it.start > EXPIRY }
        val whole: Group
        if (kind != 0) {
            require(data.size >= 4)
            val index = data.u32(0)
            require(index in 0..4096 && (kind == 1) == (index == 0))
            val part = data.copyOfRange(4, data.size)
            if (key !in groups && done[key]?.parts?.get(index)?.contentEquals(part) == true) {
                repeated = kind == 3
                return null
            }
            if (key !in groups && groups.size >= 8) { groups.remove(groups.keys.first()); expired++ }
            val g = groups.getOrPut(key) { Group(now) }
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
            whole = Group(now).apply { parts += g.parts }
        } else {
            if (done[key]?.parts?.get(WHOLE)?.contentEquals(data) == true) { repeated = true; return null }
            whole = Group(now).apply { parts[WHOLE] = data }
        }
        require(data.size in 9..65535 && (total == 0 || total == data.size) && data.u32(1) == data.size - 5)
        require(data[5].toInt() == 0 && data[6].toInt() == 0 &&
            (data[7].toInt() == 1 || (data[7].toInt() == 0 && data[8].toInt() == 1)))
        done.remove(key)
        done[key] = whole
        if (done.size > 8) done.remove(done.keys.first())
        return data.copyOfRange(5, data.size)
    }

    private companion object { const val EXPIRY = 5_000_000_000L; const val WHOLE = -1 }
}
