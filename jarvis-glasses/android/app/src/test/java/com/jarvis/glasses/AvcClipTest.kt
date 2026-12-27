package com.jarvis.glasses

import com.jarvis.glasses.vision.AvcClip
import org.junit.Assert.*
import org.junit.Test

class AvcClipTest {
    private val prefix = byteArrayOf(0,0,0,1)
    private val config = prefix+byteArrayOf(103,66,22,0,0,1,104,72)
    private val idr = prefix+byteArrayOf(101,-116,34)
    private val delta = byteArrayOf(0,0,1,65,-115,22)
    @Test fun cutAtFirstKeyAndFixTimestamp() {
        val c=AvcClip()
        assertTrue(c.append(delta,10))
        assertTrue(c.append(config+delta,15))
        assertTrue(c.frames.isEmpty())
        assertTrue(c.append(config+idr,100))
        assertTrue(c.append(delta,98))
        assertEquals(0L,c.frames.first().us)
        assertEquals(1000L,c.frames.last().us)
        assertTrue(c.frames.first().key)
        assertArrayEquals(prefix+byteArrayOf(104,72),c.pps)
        assertFalse(c.ready)
        assertTrue(c.append(delta,400_000))
        assertTrue(c.ready)
        assertFalse(c.append(delta,61_000_000))
    }
    @Test fun refuseDamagedOversizedOrChangedParameters() {
        val c=AvcClip(10)
        assertFalse(c.append(byteArrayOf(1),0))
        assertFalse(c.append(prefix,0))
        assertTrue(c.append(config+idr,1))
        assertFalse(c.append(prefix+byteArrayOf(103,1,2),2))
        assertFalse(c.append(delta,400_000))
        assertFalse(c.ready)
    }
    @Test fun optionalEncoderFixture() {
        val file = System.getenv("JARVIS_TEST_AVC") ?: return
        val bytes=java.io.File(file).readBytes()
        val cuts=bytes.indices.filter { i -> i+4<bytes.size && bytes[i]==0.toByte() && bytes[i+1]==0.toByte() &&
            bytes[i+2]==0.toByte() && bytes[i+3]==1.toByte() && (bytes[i+4].toInt() and 31)==9 }+bytes.size
        val clip=AvcClip()
        for (i in 0 until cuts.lastIndex) assertTrue(clip.append(bytes.copyOfRange(cuts[i],cuts[i+1]),i*100_000L))
        assertEquals(20,clip.frames.size)
        assertTrue(clip.ready)
        java.io.File(file+".copy").outputStream().use { out ->
            out.write(checkNotNull(clip.sps)); out.write(checkNotNull(clip.pps))
            clip.frames.forEach { out.write(it.bytes) }
        }
    }
}
