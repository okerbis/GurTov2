package com.jarvis.glasses

import com.jarvis.glasses.net.JarvisConnection
import com.jarvis.glasses.net.LinkState
import com.jarvis.glasses.net.PairingClient
import com.jarvis.glasses.protocol.Incoming
import com.jarvis.glasses.protocol.Messages
import com.jarvis.glasses.protocol.PairingPayload
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import com.jarvis.glasses.core.TvShow
import com.jarvis.glasses.camera.PhotoCommand.Slide.Op
import org.json.JSONObject
import java.io.File
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Contract test: this Kotlin client against the real Python server (tools/contract_server.py).
 * Runs only when JARVIS_PYTHON points to a Python with the server's dependencies installed.
 */
class PythonContractTest {
    private var proc: Process? = null
    private lateinit var payload: PairingPayload
    private lateinit var redShirt: ByteArray

    @Before fun startServer() {
        val python = System.getenv("JARVIS_PYTHON")
        assumeTrue("JARVIS_PYTHON not set; skipping contract test", !python.isNullOrBlank())
        var root: File? = File("").absoluteFile
        while (root != null && !File(root, "tools/contract_server.py").exists()) root = root.parentFile
        requireNotNull(root) { "tools/contract_server.py not found" }
        val p = ProcessBuilder(python, "tools/contract_server.py").directory(root).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        proc = p
        val out = p.inputStream.bufferedReader()
        payload = PairingPayload.parse(out.readLine() ?: error("server did not start"))
        redShirt = Base64.getDecoder().decode(out.readLine() ?: error("no sample photo"))
    }

    @After fun stopServer() {
        proc?.let { runCatching { it.outputStream.close() }; if (!it.waitFor(5, TimeUnit.SECONDS)) it.destroyForcibly() }
    }

    private class Inbox : JarvisConnection.Listener {
        val states = LinkedBlockingQueue<LinkState>()
        val messages = LinkedBlockingQueue<Incoming>()
        override fun onState(state: LinkState, detail: String) { states += state }
        override fun onMessage(message: Incoming) { messages += message }
        fun <T : Incoming> next(type: Class<T>, timeoutS: Long = 15, filter: (T) -> Boolean = { true }): T {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutS)
            while (System.nanoTime() < end) {
                val m = messages.poll(100, TimeUnit.MILLISECONDS) ?: continue
                if (type.isInstance(m) && filter(type.cast(m)!!)) return type.cast(m)!!
            }
            error("no ${type.simpleName} within ${timeoutS}s")
        }
    }


    @Test fun pairConnectConfirmAndAnalyse() {
        val paired = PairingClient().pair(payload, "contract-phone", "JVM")
        assertTrue(paired.endpoint.pcName.isNotBlank())  // the PC reports its own host name
        assertTrue(paired.endpoint.deviceId.isNotBlank())
        // The one-time code is single use.
        assertTrue(runCatching { PairingClient().pair(payload, "again", "JVM") }.isFailure)

        val inbox = Inbox()
        val conn = JarvisConnection(paired.endpoint, paired.token, inbox)
        conn.start()
        val welcome = inbox.next(Incoming.Welcome::class.java)
        assertTrue(welcome.voice.available)
        assertEquals("bm_george", welcome.voice.voice)

        // Sensitive desktop action → confirmation gate → approve from the phone.
        val open = conn.send(Messages.utterance("פתח כרום"))
        val confirm = inbox.next(Incoming.ConfirmRequest::class.java)
        assertEquals("SENSITIVE", confirm.risk)
        assertTrue(confirm.summary, confirm.summary.endsWith("?") && !confirm.summary.contains(Regex("[\\u0590-\\u05FF]")))
        conn.send(Messages.confirmResponse(confirm.confirmationId, true))
        val opened = inbox.next(Incoming.Reply::class.java) { it.inReplyTo == open }
        assertTrue(opened.speech, opened.speech.isNotBlank())

        // Voice command that needs a photo → capture_request → phone sends the image.
        val ask = conn.send(Messages.utterance("מה הצבע"))
        val cap = inbox.next(Incoming.CaptureRequest::class.java) { it.inReplyTo == ask }
        assertEquals("color.identify", cap.purpose)
        val img = conn.send(Messages.image(redShirt, cap.purpose, cap.question, cap.label, cap.screen))
        val colour = inbox.next(Incoming.Reply::class.java) { it.inReplyTo == img }
        assertTrue(colour.speech, colour.speech.contains("red"))     // British English by default
        val askHe = conn.send(Messages.utterance("מה הצבע").put("reply_lang", "he"))
        val capHe = inbox.next(Incoming.CaptureRequest::class.java) { it.inReplyTo == askHe }
        val imgHe = conn.send(Messages.image(redShirt, capHe.purpose, capHe.question, capHe.label, capHe.screen).put("reply_lang", "he"))
        assertTrue(inbox.next(Incoming.Reply::class.java) { it.inReplyTo == imgHe }.speech.contains("אדום"))

        // George's voice: speak → PCM frames → speech_end, sent only while connected and never queued.
        val say = conn.send(Messages.speak("Good evening, sir. All systems are ready.", personal = false), expectReply = false)
        val first = inbox.next(Incoming.Speech::class.java) { it.inReplyTo == say }
        assertEquals(24_000, first.rate); assertEquals("Good evening, sir.", first.text)
        assertTrue(first.pcm.size == 9_600)
        val done = inbox.next(Incoming.SpeechEnd::class.java) { it.inReplyTo == say }
        assertTrue(done.ok); assertEquals(2, done.chunks)
        val heb = conn.send(Messages.speak("שלום", personal = true), expectReply = false)
        assertEquals("TTS_LANGUAGE", inbox.next(Incoming.SpeechEnd::class.java) { it.inReplyTo == heb }.code)

        // Rejected confirmation is reported, not executed.
        val close = conn.send(Messages.command("window.close", org.json.JSONObject().put("handle", 101)))
        val c2 = inbox.next(Incoming.ConfirmRequest::class.java)
        assertEquals("DESTRUCTIVE", c2.risk)
        conn.send(Messages.confirmResponse(c2.confirmationId, false))
        val rejected = inbox.next(Incoming.Error::class.java) { it.inReplyTo == close }
        assertEquals("CONFIRMATION_REJECTED", rejected.code)

        assertEquals(0, conn.pendingCount)
        conn.stop()
    }

    @Test fun badTokenIsRejected() {
        val paired = PairingClient().pair(payload, "contract-phone", "JVM")
        val inbox = Inbox()
        val conn = JarvisConnection(paired.endpoint, paired.token + "x", inbox)
        conn.start()
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < end && conn.state != LinkState.AUTH_FAILED) Thread.sleep(50)
        assertEquals(LinkState.AUTH_FAILED, conn.state)
        conn.stop()
    }

    @Test fun realAlbumProtocolRefusesThenPresentsAndStops() {
        val paired = PairingClient().pair(payload, "album-test", "JVM")
        val inbox = Inbox()
        val conn = JarvisConnection(paired.endpoint, paired.token, inbox)
        conn.start()
        try {
            val limits = requireNotNull(inbox.next(Incoming.Welcome::class.java).slideshow)
            val query = conn.sendOnce(Messages.command("desktop.list_monitors"))
            val monitor = inbox.next(Incoming.Reply::class.java) { it.inReplyTo == query }
                .data.getJSONArray("monitors").getJSONObject(1)
            val screen = TvShow.Screen(monitor.getInt("index"), monitor.getString("name"), monitor.getBoolean("primary"))
            val pending = ArrayDeque<Pair<String, (Incoming) -> Unit>>()
            val commands = mutableListOf<String>()
            val tv = TvShow(FakeTimer(), object : TvShow.Io {
                override fun send(name: String, args: JSONObject, answer: (Incoming) -> Unit): Boolean {
                    commands += name
                    pending.addLast(requireNotNull(conn.sendOnce(Messages.command(name, args))) to answer)
                    return true
                }
                override fun tell(text: String) {}
                override fun changed() {}
            })
            fun receive() {
                val (id, callback) = pending.removeFirst()
                callback(inbox.next(Incoming::class.java) { it.inReplyTo == id })
            }
            val photos = listOf("pic-1", "pic-2").map { TvShow.Picture(it, redShirt) }
            for (approve in listOf(false, true)) {
                assertEquals(null, tv.begin("נובי גוד", photos, screen, limits))
                val request = inbox.next(Incoming.ConfirmRequest::class.java)
                assertEquals("EXTERNAL", request.risk)
                conn.send(Messages.confirmResponse(request.confirmationId, approve))
                receive()
                if (!approve) {
                    assertEquals(listOf("slideshow.begin"), commands)
                    assertEquals(null, tv.state)
                }
            }
            repeat(2) { receive() }
            assertEquals(TvShow.State.PLAYING, tv.state)
            for (op in listOf(Op.PAUSE, Op.RESUME, Op.NEXT, Op.STOP)) {
                assertTrue(tv.control(op))
                receive()
                assertEquals(when (op) {
                    Op.PAUSE -> TvShow.State.PAUSED
                    Op.STOP -> null
                    else -> TvShow.State.PLAYING
                }, tv.state)
            }
            assertTrue(pending.isEmpty())
        } finally { conn.stop() }
    }
}
