package com.jarvis.glasses

import com.jarvis.glasses.voice.ListenWindow
import com.jarvis.glasses.voice.ListenWindow.Step
import com.jarvis.glasses.glasses.LensMooGlasses
import com.jarvis.glasses.vision.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import java.io.File

class RecoveryTest {
    @Test fun stuckCommandStopsThenExpires() {
        val w = ListenWindow()
        w.begin(0)
        assertEquals(Step.WAIT,w.step(14999))
        assertEquals(Step.STOP,w.step(15000))
        assertEquals(Step.WAIT,w.step(18000))
        assertEquals(Step.EXPIRE,w.step(18500))
    }
    @Test fun unchangedPartialAndManualEnd() {
        val w = ListenWindow()
        val old = w.begin(0)
        w.heard("מה",1); w.heard("מה השעה",500); w.heard("מה השעה",2600)
        assertEquals(Step.WAIT,w.step(2999))
        assertEquals(Step.STOP,w.step(3000))
        w.finish()
        val next = w.begin(3100)
        assertFalse(w.current(old))
        assertTrue(w.current(next))
        assertEquals(Step.STOP,w.step(3200,true))
        w.ended(6000)
        assertEquals(Step.EXPIRE,w.step(6700))
    }
    @Test fun transportOnly() {
        for (failure in listOf(java.io.IOException(),SecurityException())) {
            val g = LensMooGlasses("test","synthetic") { throw failure }
            assertTrue(runCatching { g.connect() }.isFailure)
            assertEquals(failure is java.io.IOException,g.transportFailure)
        }
    }
    @Test fun fourthToFifthPictureWithNewHeaders() {
        assumeTrue(runCatching { ProcessBuilder("ffmpeg","-version").start().waitFor()==0 }.getOrDefault(false))
        fun generate(rate:Int, count:Int, size:String="160x120"):List<ByteArray> {
            val p=ProcessBuilder("ffmpeg","-v","error","-f","lavfi","-i","testsrc2=size=$size:rate=$rate","-frames:v","$count","-c:v","libx264","-threads","1","-g","1","-x264-params","aud=1","-f","h264","-").start()
            val bytes=p.inputStream.readBytes()
            assertEquals(String(p.errorStream.readBytes()),0,p.waitFor())
            val cuts=bytes.indices.filter { i -> i+4<bytes.size && bytes[i].toInt()==0 && bytes[i+1].toInt()==0 && bytes[i+2].toInt()==0 && bytes[i+3].toInt()==1 && (bytes[i+4].toInt() and 31)==9 } + bytes.size
            return cuts.zipWithNext { a,b -> bytes.copyOfRange(a,b) }
        }
        val first=generate(50,4)
        val rest=generate(10,60)
        val r=ClipRecorder(0)
        first.forEachIndexed { i,b -> r.offer(b,20000L*i) }
        rest.forEachIndexed { i,b -> r.offer(b,364000L+i*100000) }
        r.finish(StopReason.USER,6500)
        assertEquals(ClipVerdict.OK,r.verdict())
        val c=r.clip
        assertEquals(64,c.frames.size)
        assertTrue(c.frames.zipWithNext().all { (a,b) -> b.us > a.us })
        assertEquals(60_000L,c.frames[3].us)
        assertEquals(364_000L,c.frames[4].us)
        assertEquals(6_264_000L,c.frames.last().us)
        assertEquals(1,c.refreshes)
        val tmp=File.createTempFile("dynamic",".h264")
        try {
            tmp.outputStream().use { o -> o.write(c.initialSps!!); o.write(c.initialPps!!); c.frames.forEach { o.write(it.bytes) } }
            val decode=ProcessBuilder("ffmpeg","-v","error","-r","50","-i",tmp.path,"-vsync","0","-pix_fmt","gray","-f","rawvideo","-").start()
            val out=decode.inputStream.readBytes()
            assertEquals("",String(decode.errorStream.readBytes()))
            assertEquals(0,decode.waitFor())
            assertEquals(64*160*120,out.size)
        } finally { tmp.delete() }
        val resized=generate(10,1,"320x240").single()
        assertEquals(AvcClip.Added.CHANGED,c.add(resized,7_000_000))
        val warm=AvcClip()
        first.forEachIndexed { i,b -> warm.add(b,i*20000L) }
        assertEquals(AvcClip.Added.PICTURE,warm.add(resized,364000))
        assertEquals(320 to 240,warm.size())
        assertEquals(1,warm.frames.size)
    }
}
