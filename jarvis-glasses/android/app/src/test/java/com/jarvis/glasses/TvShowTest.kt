package com.jarvis.glasses

import com.jarvis.glasses.camera.PhotoCommand.Slide.Op
import com.jarvis.glasses.core.TvShow
import com.jarvis.glasses.protocol.Incoming
import com.jarvis.glasses.protocol.SlideshowInfo
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TvShowTest {
    private val timer = FakeTimer()
    private var linked = true
    private val sent = mutableListOf<Triple<String, JSONObject, (Incoming) -> Unit>>()
    private val said = mutableListOf<String>()
    private val tv = TvShow(timer, object : TvShow.Io {
        override fun send(name: String, args: JSONObject, answer: (Incoming) -> Unit): Boolean {
            if (linked) sent += Triple(name, args, answer)
            return linked
        }
        override fun tell(text: String) { said += text }
        override fun changed() {}
    })
    private val limits = SlideshowInfo(60, 1000)
    private val screen = TvShow.Screen(2, "TV", false)
    private fun pics(vararg n: Int) = n.map { TvShow.Picture("p$it", byteArrayOf(it.toByte(), 1, 2)) }
    private fun reply(data: String) = Incoming.parse(JSONObject("""{"v":1,"type":"reply","text":"","data":$data}"""))
    private fun error() = Incoming.parse(JSONObject("""{"v":1,"type":"error","error":{"code":"X","message":"m","message_he":"המסך התנתק"}}"""))
    private fun answer(m: Incoming) = sent.last().third(m)
    private fun play(vararg n: Int) {
        assertNull(tv.begin("a", pics(*n), screen, limits))
        answer(reply("""{"show":"s1"}"""))
        n.forEach { _ -> answer(reply("""{"state":"playing"}""")) }
        assertEquals(TvShow.State.PLAYING, tv.state)
    }

    @Test fun exactListIsAskedOnceAndSentInOrder() {
        play(3, 1, 2)
        assertEquals(listOf("slideshow.begin", "slideshow.image", "slideshow.image", "slideshow.image"), sent.map { it.first })
        val ask = sent[0].second
        assertEquals(setOf("album", "items", "screen", "monitor"), ask.keys().asSequence().toSet())
        assertEquals(listOf("p3", "p1", "p2"), (0..2).map { ask.getJSONArray("items").getJSONObject(it).getString("id") })
        assertEquals(TvShow.sha(byteArrayOf(3, 1, 2)), ask.getJSONArray("items").getJSONObject(0).getString("sha256"))
        assertEquals(listOf("p3", "p1", "p2"), sent.drop(1).map { it.second.getString("id") })
    }

    @Test fun nothingIsSentBeforeApprovalOrAfterDenial() {
        tv.begin("a", pics(1), screen, limits)
        assertEquals(1, sent.size)
        answer(error())
        assertNull(tv.state); assertEquals(1, sent.size); assertEquals(1, said.size)
    }

    @Test fun oldPcOfflineAndLimitsAreExplained() {
        assertTrue(tv.begin("a", pics(1), screen, null)!!.contains("עדכן"))
        assertNotNull(tv.begin("a", emptyList(), screen, limits))
        assertNotNull(tv.begin("a", pics(1, 2), screen, SlideshowInfo(1, 1000)))
        assertNotNull(tv.begin("a", pics(1), screen, SlideshowInfo(5, 2)))
        linked = false
        assertNotNull(tv.begin("a", pics(1), screen, limits))
        assertNull(tv.state); assertTrue(sent.isEmpty())
    }

    @Test fun lateApprovalAfterTimeoutOrStopSendsNoPicture() {
        tv.begin("a", pics(1), screen, limits)
        val late = sent[0].third
        timer.advance(TvShow.ASK_MS)
        assertNull(tv.state)
        late(reply("""{"show":"s1"}"""))
        assertNull(tv.state); assertEquals(1, sent.size)
        tv.begin("a", pics(1), screen, limits); tv.stop()
        answer(reply("""{"show":"s2"}"""))
        assertNull(tv.state); assertEquals(2, sent.size)
    }

    @Test fun controlsStopAndPcEnding() {
        assertFalse(tv.control(Op.NEXT))
        play(1)
        tv.control(Op.PAUSE); assertEquals("pause", sent.last().second.getString("op"))
        answer(reply("""{"state":"paused"}""")); assertEquals(TvShow.State.PAUSED, tv.state)
        timer.advance(TvShow.POLL_MS); assertEquals("status", sent.last().second.getString("op"))
        answer(error()); assertNull(tv.state); assertEquals("המסך התנתק", said.last())
        play(1)
        tv.stop(); assertEquals("stop", sent.last().second.getString("op")); assertNull(tv.state)
        val n = sent.size; timer.advance(600_000); assertEquals(n, sent.size)
    }

    @Test fun lostLinkEndsWithoutRetry() {
        play(1)
        val n = sent.size
        linked = false; tv.linkLost(); linked = true
        timer.advance(600_000)
        assertNull(tv.state); assertEquals(n, sent.size)
    }

    @Test fun welcomeFeature() {
        fun info(f: String) = (Incoming.parse(JSONObject("""{"v":1,"type":"welcome","features":{$f}}""")) as Incoming.Welcome).slideshow
        assertEquals(60, info(""""slideshow":{"available":true,"max_images":60,"max_image_bytes":9}""")!!.maxImages)
        assertNull(info("")); assertNull(info(""""slideshow":{"available":false}"""))
    }
}
