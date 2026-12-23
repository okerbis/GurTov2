/*
 * LensMoo / XKOENPRO "SJ" frame codec.
 *
 * Ported from CyanBridge pull request #32 (LensMooProtocol.kt) in
 * FerSaiyan/Alternative-HeyCyan-App-and-SDK, licensed under the Apache License 2.0.
 * Changes: package name, explicit errors, no Android logging. See NOTICE in this directory's project.
 */
package com.jarvis.glasses.glasses

import java.nio.ByteBuffer
import java.nio.ByteOrder

class LensMooProtocolException(message: String) : Exception(message)

internal fun ByteArray.u16(i: Int) = (this[i].toInt() and 255) or ((this[i + 1].toInt() and 255) shl 8)
internal fun ByteArray.u32(i: Int): Int = ByteBuffer.wrap(this, i, 4).order(ByteOrder.LITTLE_ENDIAN).int

object LensMooProtocol {
    val KNOWN_HEADERS = setOf(0x30, 0x1e, 0x1f, 0x2b, 0x1a, 0x0e, 0x4a)

    fun crc(data: ByteArray): Int {
        var crc = 65535
        for (b in data) {
            crc = crc xor ((b.toInt() and 255) shl 8)
            repeat(8) { crc = ((crc shl 1) xor (if (crc and 32768 != 0) 0x1021 else 0)) and 65535 }
        }
        return crc
    }

    fun envelope(head: Int, order: Int, cmd: Int, data: ByteArray, divide: Int = 0): ByteArray =
        ByteBuffer.allocate(16 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(head.toByte()).put(order.toByte()).putShort(cmd.toShort()).putShort(divide.toShort())
            .putShort(data.size.toShort()).putInt(0).putInt(crc(data)).put(data).array()

    fun node(order: Int, pkg: Int, urn: String, data: ByteArray, action: Int, format: Int, command: Int = 1): ByteArray {
        require(urn.length == 4 && data.size <= 3000)
        val payload = ByteBuffer.allocate(17 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(pkg.toShort()).putInt(-1).putShort(action.toShort()).put(0).put(1)
            .put(urn.toByteArray(Charsets.US_ASCII)).put(format.toByte()).putShort(data.size.toShort()).put(data).array()
        return envelope(0x30, order, command, payload, if (format == 2) 4 else 0)
    }

    data class Node(val pkg: Int, val urn: String, val format: Int, val data: ByteArray)

    /**
     * Two public sources (xk-one-pro-sdk, p3-companion) describe the 102E owner ID as a 32-character hexadecimal
     * LensMoo account ID. Used only for a hint after a rejection: nothing is blocked and no variant is ever tried.
     */
    fun looksLikeAccountId(value: String): Boolean = Regex("^[0-9a-fA-F]{32}$").matches(value.trim())

    /** The node action field of a 0x30 frame (u16 at byte 22). */
    fun frameAction(frame: ByteArray): Int = frame.u16(22)

    fun nodes(frame: ByteArray): List<Node> {
        val p = frame.copyOfRange(16, frame.size)
        if (p.size < 10) throw LensMooProtocolException("Short node payload")
        var offset = 10
        val result = mutableListOf<Node>()
        repeat(p[9].toInt() and 255) {
            if (offset + 7 > p.size) throw LensMooProtocolException("Truncated node header")
            val n = p.u16(offset + 5)
            if (offset + 7 + n > p.size) throw LensMooProtocolException("Truncated node data")
            result += Node(p.u16(0), String(p, offset, 4, Charsets.US_ASCII), p[offset + 4].toInt() and 255,
                p.copyOfRange(offset + 7, offset + 7 + n))
            offset += 7 + n
        }
        if (offset != p.size) throw LensMooProtocolException("Trailing node bytes")
        return result
    }

    /** Re-assembles frames from an SPP byte stream and checks each CRC. */
    class Parser {
        private var pending = byteArrayOf()

        fun feed(data: ByteArray): List<ByteArray> {
            pending += data
            if (pending.size > 131072) throw LensMooProtocolException("Receive buffer overflow")
            val out = mutableListOf<ByteArray>()
            while (pending.size >= 16) {
                if ((pending[0].toInt() and 255) !in KNOWN_HEADERS) throw LensMooProtocolException("Unknown SJ header")
                val size = 16 + pending.u16(6)
                if (size > 32784) throw LensMooProtocolException("Frame too large")
                if (pending.size < size) break
                val f = pending.copyOfRange(0, size)
                if (f.u32(12) != crc(f.copyOfRange(16, size))) throw LensMooProtocolException("SJ CRC mismatch")
                out += f
                pending = pending.copyOfRange(size, pending.size)
            }
            return out
        }
    }

    fun crypt(seed: Int, data: ByteArray): ByteArray {
        var state = seed and 65535
        return data.map { byte ->
            var v = 0
            for (bit in 7 downTo 0) {
                val high = (state shr 15) and 1
                v = (v shl 1) or (((byte.toInt() shr bit) and 1) xor high)
                state = ((state shl 1) xor (if (high == 1) 0xd103 else 0)) and 65535
            }
            v.toByte()
        }.toByteArray()
    }

    fun verify(request: ByteArray, response: ByteArray): Boolean {
        if (request.size != 64 || response.size != 64) return false
        val original = crypt(((request[14].toInt() and 255) shl 8) or (request[15].toInt() and 255), request.copyOfRange(16, 48))
        val restored = crypt(request.copyOfRange(16, 48).sumOf { it.toInt() and 255 }, response.copyOfRange(16, 48))
        return restored.indices.all { (restored[it].toInt() xor request[48 + it % 16].toInt()).toByte() == original[it] }
    }

    /** What a genuine device answers to URN 0002 (used by the simulator in tests). */
    fun deviceAuthResponse(request: ByteArray): ByteArray {
        val challenge = crypt(((request[14].toInt() and 255) shl 8) or (request[15].toInt() and 255), request.copyOfRange(16, 48))
        val masked = ByteArray(32) { (challenge[it].toInt() xor request[48 + it % 16].toInt()).toByte() }
        return ByteArray(16) + crypt(request.copyOfRange(16, 48).sumOf { it.toInt() and 255 }, masked) + ByteArray(16)
    }

    fun batteryPercent(format: Int, data: ByteArray): Int {
        if (format != 0 || data.size < 2) throw LensMooProtocolException("Invalid battery response format")
        val pct = data[1].toInt() and 255
        if (pct > 100) throw LensMooProtocolException("Invalid battery percentage")
        return pct
    }
}
