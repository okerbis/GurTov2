package com.jarvis.glasses

import com.jarvis.glasses.protocol.Incoming
import com.jarvis.glasses.protocol.Messages
import com.jarvis.glasses.protocol.PcVoiceInfo
import com.jarvis.glasses.voice.VoicePick
import com.jarvis.glasses.voice.VoiceRouter
import com.jarvis.glasses.voice.VoiceRouter.Route
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** One voice at a time: George from the PC, the phone voice as fallback, never both. */
class VoiceRouterTest {
    private val log = mutableListOf<String>()

    private inner class Phone : VoiceRouter.Phone {
        var englishOk = true
        var hebrewOk = true
        var queued = 0
        var holds = 0
        override fun canSpeak(text: String) = if (text.contains(Regex("[\\u0590-\\u05FF]"))) hebrewOk else englishOk
        override fun speak(text: String): Boolean { if (!canSpeak(text)) return false; queued++; log += "phone:$text"; return true }
        override val busy get() = queued > 0
        override fun hold() { holds++; log += "hold" }
        override fun release() { holds--; log += "release"; if (holds == 0 && queued == 0) router.onPhoneIdle() }
        override fun stop() { queued = 0; holds = 0; log += "phone-stop" }
        fun finishOne() { queued--; if (queued == 0 && holds == 0) router.onPhoneIdle() }
    }

    private inner class Pc : VoiceRouter.Pc {
        var up = true
        var n = 0
        val cancelled = mutableListOf<String>()
        override val available get() = up
        override fun speak(text: String, personal: Boolean): String { n++; log += "pc:$text${if (personal) " (personal)" else ""}"; return "s$n" }
        override fun cancel(id: String) { cancelled += id; log += "cancel:$id" }
    }

    private inner class Sink : VoiceRouter.Sink {
        var started = 0
        var bytes = 0
        var finished = false
        var startOk = true
        override var playedFrames = 0L
        override fun start(rate: Int): Boolean { if (startOk) { started++; finished = false; bytes = 0 }; return startOk }
        override fun write(pcm: ByteArray) { bytes += pcm.size }
        override fun finish() { finished = true }
        override fun stop() { log += "sink-stop" }
    }

    private inner class Clock : VoiceRouter.Timer {
        var t = 0L
        private val tasks = mutableListOf<Pair<Long, () -> Unit>>()
        override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
            val e = (t + delayMs) to task
            tasks += e
            return { tasks.remove(e) }
        }
        fun advance(ms: Long) {
            val until = t + ms
            while (true) {
                val next = tasks.filter { it.first <= until }.minByOrNull { it.first } ?: break
                tasks.remove(next); t = next.first; next.second()
            }
            t = until
        }
    }

    private val phone = Phone()
    private val pc = Pc()
    private val sink = Sink()
    private val clock = Clock()
    private val words = mutableListOf<Int>()
    private val routes = mutableListOf<Pair<Route, String?>>()
    private lateinit var router: VoiceRouter

    @Before fun setUp() {
        router = VoiceRouter(phone, pc, sink, clock, object : VoiceRouter.Events {
            override fun onRoute(route: Route, reason: String?) { routes += route to reason }
            override fun onWord(word: Int) { words += word }
        }, now = { clock.t })
    }

    private fun frame(id: String, sentence: Int, text: String?, frames: Int = 2400) =
        Incoming.Speech(id, 0, sentence, text, 24_000, ByteArray(frames * 2))

    private fun end(id: String, ok: Boolean = true, code: String = "") = Incoming.SpeechEnd(id, ok, code, 1, 100, 200)

    @Test fun englishGoesToGeorgeAndHoldsThePhone() {
        assertTrue(router.say("Launching Chrome, sir."))
        assertEquals(listOf("pc:Launching Chrome, sir.", "hold"), log)
        router.onSpeech(frame("s1", 0, "Launching Chrome, sir."))
        assertEquals(1, sink.started)
        router.onSpeechEnd(end("s1"))
        assertTrue(sink.finished)
        assertEquals(1, phone.holds)        // still speaking until the audio has played
        router.onDrained()
        assertEquals(0, phone.holds)
        assertEquals(3, words.last())       // all words revealed at the end
        assertFalse(router.busy)
    }

    @Test fun noAudioInTimeFallsBackToThePhoneOnce() {
        router.say("Your ten o'clock moved, sir.")
        clock.advance(5_001)
        assertEquals(listOf("s1"), pc.cancelled)
        assertTrue(log.contains("phone:Your ten o'clock moved, sir."))
        assertEquals(Route.PHONE to "timeout", routes.last())
        router.onSpeech(frame("s1", 0, "Your ten o'clock moved, sir."))   // late audio is ignored
        assertEquals(0, sink.started)
    }

    @Test fun silentFallbackNeverUsesAnotherVoice() {
        router.fallback = VoiceRouter.Fallback.SILENT
        router.say("Hello, sir.")
        clock.advance(6_000)
        assertFalse(log.any { it.startsWith("phone:") })
        assertEquals(Route.SILENT to "timeout", routes.last())
        assertEquals(0, phone.holds)
        pc.up = false
        assertFalse(router.canSpeak("Hello, sir."))
        assertFalse(router.say("Hello, sir."))
    }

    @Test fun hebrewAndAnOfflinePcGoToThePhone() {
        router.say("השעה שלוש")
        assertEquals(listOf("phone:השעה שלוש"), log)
        assertEquals(Route.PHONE to "language", routes.last())
        phone.finishOne(); log.clear()
        pc.up = false
        router.say("Noted, sir.")
        assertEquals(listOf("phone:Noted, sir."), log)
        assertEquals(Route.PHONE to "pc-unavailable", routes.last())
    }

    @Test fun phoneEnginePreferenceSkipsThePc() {
        router.engine = VoiceRouter.Engine.PHONE
        router.say("Noted, sir.")
        assertEquals(listOf("phone:Noted, sir."), log)
        assertEquals(0, pc.n)
    }

    @Test fun linesQueueAndNeverOverlap() {
        router.say("First, sir.")                 // George
        router.say("השעה שלוש")                    // phone, waits for George
        router.say("Third, sir.")                 // George, waits for the phone
        assertEquals(listOf("pc:First, sir.", "hold"), log)
        router.onSpeech(frame("s1", 0, "First, sir.")); router.onSpeechEnd(end("s1")); router.onDrained()
        // The Hebrew line starts before the hold is released, so the microphone never opens in between.
        assertEquals(listOf("pc:First, sir.", "hold", "phone:השעה שלוש", "release"), log)
        assertEquals(1, pc.n)                     // "Third" waits while the phone talks
        phone.finishOne()
        assertEquals("pc:Third, sir.", log[log.size - 2]); assertEquals("hold", log.last())
    }

    @Test fun pcErrorBeforeAudioFallsBackAndUnavailableSticksUntilWelcome() {
        router.say("Hello, sir.")
        router.onSpeechEnd(end("s1", ok = false, code = "TTS_UNAVAILABLE"))
        assertEquals(Route.PHONE to "TTS_UNAVAILABLE", routes.last())
        phone.finishOne()
        router.say("Again, sir.")
        assertEquals(1, pc.n)                     // not asked again
        router.pcChanged()
        phone.finishOne()
        router.say("Once more, sir.")
        assertEquals(2, pc.n)
    }

    @Test fun failureMidReplyKeepsWhatPlayedWithoutSwitchingVoice() {
        router.say("One sentence. Two sentences.")
        router.onSpeech(frame("s1", 0, "One sentence."))
        router.onSpeechEnd(end("s1", ok = false, code = "TTS_FAILED"))
        assertTrue(sink.finished)
        router.onDrained()
        assertFalse(log.any { it.startsWith("phone:") })
        assertEquals(0, phone.holds)
    }

    @Test fun linkLossFallsBackOrFinishesWhatArrived() {
        router.say("Hello, sir.")
        router.pcLost()
        assertEquals(Route.PHONE to "pc-lost", routes.last())
        phone.finishOne()
        router.say("Second line, sir.")
        router.onSpeech(frame("s2", 0, "Second line, sir."))
        router.pcLost()
        assertTrue(sink.finished)
        router.onDrained()
        assertFalse(router.busy)
    }

    @Test fun stopCancelsEverything() {
        router.say("A long answer, sir.")
        router.say("And another, sir.")
        router.onSpeech(frame("s1", 0, "A long answer, sir."))
        router.stop()
        assertEquals(listOf("s1"), pc.cancelled)
        assertTrue(log.contains("sink-stop") && log.contains("phone-stop"))
        assertFalse(router.busy)
        router.onSpeech(frame("s1", 0, null))     // stray frame after stop
        assertEquals(1, sink.started)
    }

    @Test fun wordsAreRevealedFromThePlaybackPosition() {
        router.say("One two three. Four five six seven.")
        router.onSpeech(frame("s1", 0, "One two three.", 3000))
        router.onSpeech(frame("s1", 1, "Four five six seven.", 4000))
        sink.playedFrames = 1500; clock.advance(130)
        assertEquals(2, words.last())             // half of the first sentence
        sink.playedFrames = 5000; clock.advance(130)
        assertEquals(5, words.last())             // half of the second
        sink.playedFrames = 7000; clock.advance(130)
        assertEquals(7, words.last())
    }

    @Test fun sinkFailureFallsBack() {
        sink.startOk = false
        router.say("Hello, sir.")
        router.onSpeech(frame("s1", 0, "Hello, sir."))
        assertEquals(listOf("s1"), pc.cancelled)
        assertEquals(Route.PHONE to "audio-output", routes.last())
    }

    @Test fun personalLinesAreMarked() {
        router.say("A message from Dana, sir.", personal = true)
        assertEquals("pc:A message from Dana, sir. (personal)", log.first())
    }

    @Test fun protocolMessages() {
        val speak = Messages.speak("Hello", personal = true)
        assertEquals("speak", speak.getString("type")); assertTrue(speak.getBoolean("personal"))
        assertEquals("s1", Messages.speakCancel("s1").getString("target"))
        val f = Incoming.parse(JSONObject("""{"type":"speech","in_reply_to":"s1","seq":0,"sentence":0,"text":"Hi.",
            "rate":24000,"format":"pcm_s16le","data_b64":"AAABAA=="}"""))
        assertTrue(f is Incoming.Speech && f.pcm.size == 4 && f.text == "Hi." && f.inReplyTo == "s1")
        val other = Incoming.parse(JSONObject("""{"type":"speech","in_reply_to":"s1","format":"opus","data_b64":""}"""))
        assertTrue(other is Incoming.Other)
        val e = Incoming.parse(JSONObject("""{"type":"speech_end","in_reply_to":"s1","ok":false,"code":"TTS_LANGUAGE","total_ms":3}"""))
        assertTrue(e is Incoming.SpeechEnd && !e.ok && e.code == "TTS_LANGUAGE" && e.firstMs == null && e.totalMs == 3L)
        val w = Incoming.parse(JSONObject("""{"type":"welcome","device_id":"d","pc_name":"PC","server_version":"1",
            "features":{"speech":{"available":true,"engine":"kokoro","voice":"bm_george"}}}""")) as Incoming.Welcome
        assertEquals(PcVoiceInfo(true, "kokoro", "bm_george", ""), w.voice)
        val old = Incoming.parse(JSONObject("""{"type":"welcome","device_id":"d","pc_name":"PC","server_version":"0"}""")) as Incoming.Welcome
        assertFalse(old.voice.available)
        val c = Incoming.parse(JSONObject("""{"type":"confirm_request","confirmation_id":"c","summary_he":"לפתוח?"}""")) as Incoming.ConfirmRequest
        assertEquals("לפתוח?", c.summary)       // older PC agents send summary_he only
        val err = Incoming.parse(JSONObject("""{"type":"error","error":{"code":"X","message_he":"א","message_en":"Oops, sir."}}""")) as Incoming.Error
        assertEquals("Oops, sir.", err.messageEn)
    }

    @Test fun britishVoicePrefersInstalledMaleVoices() {
        fun c(name: String, locale: String = "en-GB", net: Boolean = false, missing: Boolean = false, q: Int = 400) =
            VoicePick.Candidate(name, locale, net, missing, q)
        assertEquals("en-gb-x-rjs-local", VoicePick.british(listOf(c("en-gb-x-gba-local", q = 500), c("en-gb-x-rjs-local"),
            c("en-gb-x-gbd-network", net = true), c("en-us-x-iom-local", "en-US"))))
        assertEquals("en-gb-x-gbd-local", VoicePick.british(listOf(c("en-gb-x-rjs-local", missing = true), c("en-gb-x-gbd-local"))))
        assertEquals("en-gb-x-gba-local", VoicePick.british(listOf(c("en-gb-x-gba-local"), c("en-us-x-iol-local", "en-US"))))
        assertNull(VoicePick.british(listOf(c("he-il-x-heb-local", "he-IL"))))
    }
}
