package com.jarvis.glasses.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Hebrew speech in/out using the phone's own recogniser and TTS engine (no paid API).
 * Must be used from the main thread. Hebrew availability depends on the installed engines and is
 * reported with actionable messages instead of failing silently.
 */
class SpeechIO(private val context: Context, private val listener: Listener) {
    enum class Mode { COMMAND, WAKE }

    interface Listener {
        fun onTranscript(candidates: List<String>, mode: Mode)
        fun onListening(active: Boolean, mode: Mode)
        fun onSpeechProblem(messageHe: String, fatal: Boolean)
        fun onTtsState(ready: Boolean, messageHe: String)
        /** Best partial transcript while listening (COMMAND mode only). */
        fun onPartial(text: String) {}
        /** Microphone level 0..1 while listening. */
        fun onLevel(level: Float) {}
        /** A listening session ended; [heard] is false after an error, a timeout or [cancel]. */
        fun onListenEnded(heard: Boolean, mode: Mode) {}
        /** The engine started word [word] (1-based) of the utterance being spoken, when it reports ranges. */
        fun onSpeakProgress(word: Int) {}
        /** Everything queued has been spoken (or speech was stopped). */
        fun onSpeakingDone() {}
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var listening = false
    private var mode = Mode.COMMAND
    private var speaking = 0
    private var holds = 0
    private var networkErrors = 0

    var ttsReady = false
        private set
    /** An English (preferably British) voice is installed. */
    var englishReady = false
        private set
    var handsFree = false
        set(v) { field = v; if (v) scheduleWake(300) else if (mode == Mode.WAKE) cancel() }
    var preferOffline = false
    var useBluetoothHeadset = false
        set(v) { field = v; routeAudio(v) }

    val hebrew: Locale = Locale.forLanguageTag("he-IL")
    val british: Locale = Locale.UK
    private val texts = HashMap<String, String>()
    /** The installed British voice the phone uses when George (the PC voice) is not speaking. */
    var englishVoiceName: String? = null
        private set
    private var englishVoice: android.speech.tts.Voice? = null

    /** Called when all speech ended, before listeners hear of it: lets queued PC-voice lines start first. */
    var beforeIdle: (() -> Unit)? = null

    /** The phone engine has utterances outstanding (holds for the PC voice are not counted). */
    val engineBusy: Boolean get() = speaking - holds > 0

    /** Treat the phone as speaking (microphone closed) while another voice plays, until [release]. */
    fun hold() {
        if (listening) cancel()
        main.removeCallbacksAndMessages(WAKE_TOKEN)
        speaking++; holds++
    }

    fun release() {
        if (holds == 0) return
        holds--
        speechFinished()
    }

    fun init() {
        tts = TextToSpeech(context) { status ->
            main.post {
                if (status != TextToSpeech.SUCCESS) {
                    ttsReady = false
                    listener.onTtsState(false, "מנוע ההקראה בטלפון לא זמין. התקן או הפעל מנוע TTS (למשל Google).")
                    return@post
                }
                tts?.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                val en = tts?.isLanguageAvailable(british) ?: TextToSpeech.LANG_NOT_SUPPORTED
                englishReady = en >= TextToSpeech.LANG_AVAILABLE
                englishVoice = runCatching {
                    val voices = tts?.voices.orEmpty().toList()
                    val best = VoicePick.british(voices.map { VoicePick.Candidate(it.name, it.locale.toLanguageTag(),
                        it.isNetworkConnectionRequired, TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED in it.features.orEmpty(),
                        it.quality) })
                    voices.firstOrNull { it.name == best }
                }.getOrNull()
                englishVoiceName = englishVoice?.name
                val r = tts?.setLanguage(hebrew) ?: TextToSpeech.LANG_NOT_SUPPORTED
                ttsReady = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
                listener.onTtsState(ttsReady, if (ttsReady) "הקראה בעברית זמינה" else
                    "אין קול עברי במנוע ההקראה. הגדרות ← ניהול כללי ← שפה וקלט ← המרת טקסט לדיבור ← מנוע Google ← התקנת נתוני קול ← עברית.")
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onRangeStart(id: String?, start: Int, end: Int, frame: Int) {
                        val text = id?.let { synchronized(texts) { texts[it] } } ?: return
                        val word = wordIndexAt(text, start)
                        main.post { listener.onSpeakProgress(word) }
                    }
                    override fun onDone(id: String?) {
                        if (id != null) synchronized(texts) { texts.remove(id) }
                        main.post {
                            if (id?.startsWith("file:") == true) playFile(java.io.File(id.removePrefix("file:"))) else speechFinished()
                        }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        main.post {
                            if (id?.startsWith("file:") == true) { java.io.File(id.removePrefix("file:")).delete(); nextFileChunk() }
                            else speechFinished()
                        }
                    }
                })
            }
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            listener.onSpeechProblem("זיהוי דיבור לא זמין בטלפון. ודא שאפליקציית Google מותקנת ומעודכנת.", true)
        }
    }

    /** True when an installed voice can read [text] (Hebrew text needs the Hebrew voice, other text English). */
    fun canSpeak(text: String): Boolean = tts != null && text.isNotBlank() &&
        SpeechRuns.split(text).all { if (isHebrew(it)) ttsReady else englishReady }

    private fun selectVoice(t: TextToSpeech, run: String): Boolean {
        if (isHebrew(run)) return t.setLanguage(hebrew) >= TextToSpeech.LANG_AVAILABLE
        if (englishVoice != null && t.setVoice(englishVoice) == TextToSpeech.SUCCESS) return true
        return t.setLanguage(british) >= TextToSpeech.LANG_AVAILABLE
    }

    /** Mixed speech stays on the phone. Pick the voice at synthesis time, including delayed SCO files. */
    fun speak(text: String): Boolean {
        val t = tts ?: return false
        if (!canSpeak(text)) return false
        if (listening) cancel()
        val runs = SpeechRuns.split(text)
        if (useBluetoothHeadset && Build.VERSION.SDK_INT >= 31) {
            runs.forEach { speakThroughHeadset(it) }
            return true
        }
        var accepted = false
        for (run in runs) {
            if (!selectVoice(t,run)) continue
            val id = "u${System.nanoTime()}"
            synchronized(texts) { texts[id] = run }
            speaking++
            if (t.speak(run, TextToSpeech.QUEUE_ADD, Bundle(), id) == TextToSpeech.SUCCESS) accepted = true
            else { speaking--; synchronized(texts) { texts.remove(id) } }
        }
        return accepted
    }

    /** Stop speaking now and drop anything queued. */
    fun stopSpeaking() {
        tts?.stop()
        fileQueue.clear(); fileActive = false
        runCatching { player?.stop(); player?.release() }; player = null
        synchronized(texts) { texts.clear() }
        pendingListen = null
        holds = 0
        if (speaking > 0) { speaking = 0; listener.onSpeakingDone() }
    }

    // --- Glasses / headset playback -----------------------------------------------------------
    // CyanBridge PR #32 found that letting the separate TTS service play on the SCO route made Android
    // expire the route; it synthesises to a private WAV and plays it with an app-owned MediaPlayer
    // (voice-communication attributes, preferred device = the headset). Same approach here. UNTESTED.
    private val fileQueue = ArrayDeque<String>()
    private var fileActive = false
    private var player: android.media.MediaPlayer? = null

    private fun speakThroughHeadset(text: String) {
        fileQueue.addAll(chunks(text, TextToSpeech.getMaxSpeechInputLength() - 1))
        if (!fileActive) { fileActive = true; speaking++; nextFileChunk() }
    }

    private fun chunks(text: String, max: Int): List<String> {
        val out = mutableListOf<String>()
        var rest = text.trim()
        while (rest.length > max) {
            var cut = rest.lastIndexOf(' ', max).takeIf { it > max / 2 } ?: max
            if (Character.isHighSurrogate(rest[cut - 1])) cut--
            out += rest.substring(0, cut); rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    private fun nextFileChunk() {
        val chunk = fileQueue.removeFirstOrNull()
        if (chunk == null) { fileActive = false; speechFinished(); return }
        val f = java.io.File(context.cacheDir, "tts-${System.nanoTime()}.wav")
        val engine = tts
        val r = if (engine != null && selectVoice(engine,chunk))
            engine.synthesizeToFile(chunk, Bundle(), f, "file:${f.absolutePath}") else TextToSpeech.ERROR
        if (r != TextToSpeech.SUCCESS) { f.delete(); nextFileChunk() }
    }

    private fun playFile(f: java.io.File) {
        val am = context.getSystemService(AudioManager::class.java)
        val mp = android.media.MediaPlayer()
        player = mp
        fun done() { runCatching { mp.release() }; player = null; f.delete(); nextFileChunk() }
        try {
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            mp.setDataSource(f.absolutePath)
            if (Build.VERSION.SDK_INT >= 31) am?.communicationDevice?.let { mp.setPreferredDevice(it) }
            mp.setOnCompletionListener { done() }
            mp.setOnErrorListener { _, _, _ -> done(); true }
            mp.prepare()
            mp.start()
        } catch (e: Exception) {
            listener.onSpeechProblem("השמעה דרך המשקפיים נכשלה (${e.javaClass.simpleName}).", false)
            done()
        }
    }

    private var pendingListen: Mode? = null

    /** Start listening once the current speech has finished (so the recogniser does not hear the TTS). */
    fun listenAfterSpeech(newMode: Mode = Mode.COMMAND) {
        if (speaking > 0) pendingListen = newMode else listen(newMode)
    }

    private fun speechFinished() {
        speaking = maxOf(0, speaking - 1)
        if (speaking > 0) return
        beforeIdle?.invoke()
        if (speaking > 0) return
        listener.onSpeakingDone()
        val next = pendingListen
        pendingListen = null
        when {
            next != null -> main.postDelayed({ listen(next) }, 250)
            handsFree && !listening -> scheduleWake(400)
        }
    }

    fun listen(newMode: Mode = Mode.COMMAND) {
        if (speaking > 0 && newMode == Mode.WAKE) return
        if (listening) cancel()
        val id = turn.begin(android.os.SystemClock.uptimeMillis())
        val callbacks = callbacks(id)
        val engine = runCatching {
            recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }
        }.getOrNull()
        if (engine == null) {
            turn.finish()
            listener.onSpeechProblem("מנוע זיהוי הדיבור לא זמין.", false)
            return
        }
        mode = newMode
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "he-IL")
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "he-IL")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, newMode == Mode.COMMAND)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        listening = true
        listener.onListening(true, mode)
        if (mode == Mode.COMMAND) main.postDelayed(deadline, 250)
        runCatching {
            engine.setRecognitionListener(callbacks)
            engine.startListening(intent)
        }.onFailure { if (turn.current(id)) cancel() }
    }

    private val turn = ListenWindow()
    private val deadline = object : Runnable {
        override fun run() {
            if (!listening || mode != Mode.COMMAND) return
            finishCommand(false)
            if (listening && mode == Mode.COMMAND) main.postDelayed(this, 250)
        }
    }

    fun finishCommand(manual: Boolean = true) {
        if (!listening || mode != Mode.COMMAND) return
        when (turn.step(android.os.SystemClock.uptimeMillis(), manual)) {
            ListenWindow.Step.WAIT -> Unit
            ListenWindow.Step.STOP -> runCatching { recognizer?.stopListening() }.onFailure { cancel() }
            ListenWindow.Step.EXPIRE -> {
                cancel()
                listener.onSpeechProblem("לא התקבל תמלול סופי. נסה שוב או הקלד את הפקודה.", false)
                if (handsFree && speaking == 0) scheduleWake(400)
            }
        }
    }

    fun cancel() {
        main.removeCallbacksAndMessages(WAKE_TOKEN)
        if (listening) {
            listening = false
            turn.finish()
            main.removeCallbacks(deadline)
            runCatching { recognizer?.cancel() }
            runCatching { recognizer?.destroy() }
            recognizer = null
            listener.onListening(false, mode)
            listener.onListenEnded(false, mode)
        }
    }

    private fun scheduleWake(delayMs: Long) {
        main.removeCallbacksAndMessages(WAKE_TOKEN)
        main.postAtTime({ if (handsFree && !listening && speaking == 0) listen(Mode.WAKE) }, WAKE_TOKEN,
            android.os.SystemClock.uptimeMillis() + delayMs)
    }

    private fun callbacks(id: Long) = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) { if (turn.current(id) && mode == Mode.COMMAND) listener.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { if (turn.current(id)) turn.ended(android.os.SystemClock.uptimeMillis()) }
        override fun onPartialResults(partialResults: Bundle?) {
            val best = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (turn.current(id) && mode == Mode.COMMAND && !best.isNullOrBlank()) {
                turn.heard(best, android.os.SystemClock.uptimeMillis())
                listener.onPartial(best)
            }
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onResults(results: Bundle?) {
            if (!turn.current(id)) return
            turn.finish()
            main.removeCallbacks(deadline)
            listening = false
            networkErrors = 0
            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().filter { it.isNotBlank() }
            listener.onListening(false, mode)
            val m = mode
            if (list.isNotEmpty()) listener.onTranscript(list, m)
            listener.onListenEnded(list.isNotEmpty(), m)
            if (handsFree && speaking == 0) scheduleWake(250)
        }

        override fun onError(error: Int) {
            if (!turn.current(id)) return
            turn.finish()
            main.removeCallbacks(deadline)
            listening = false
            listener.onListening(false, mode)
            listener.onListenEnded(false, mode)
            var retry = 400L
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    if (mode == Mode.COMMAND) listener.onSpeechProblem("לא שמעתי. נסה שוב.", false)
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    listener.onSpeechProblem("אין הרשאת מיקרופון לאפליקציה.", true); handsFree = false; return
                }
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> {
                    networkErrors++
                    retry = minOf(30_000L, 1_000L shl minOf(networkErrors, 5))
                    listener.onSpeechProblem("זיהוי הדיבור צריך רשת או חבילת עברית לא-מקוונת (הגדרות Google ← קול ← זיהוי דיבור לא מקוון).", false)
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> { recognizer?.cancel(); retry = 1_000 }
                else -> {
                    if (Build.VERSION.SDK_INT >= 31 && (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                            error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)) {
                        listener.onSpeechProblem("זיהוי דיבור בעברית לא זמין במכשיר. התקן עברית בהגדרות הזיהוי של Google.", true)
                        handsFree = false
                        return
                    }
                    recognizer?.destroy(); recognizer = null
                }
            }
            if (handsFree && speaking == 0) scheduleWake(retry)
        }
    }

    /** Experimental: route microphone and speech through a Bluetooth headset (HFP/SCO), e.g. the glasses. UNTESTED. */
    private fun routeAudio(on: Boolean) {
        val am = context.getSystemService(AudioManager::class.java) ?: return
        if (Build.VERSION.SDK_INT < 31) return
        if (!on) { am.clearCommunicationDevice(); return }
        val device = am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        if (device == null || !am.setCommunicationDevice(device)) {
            listener.onSpeechProblem("לא נמצא התקן שמע בלוטות' לניתוב (המשקפיים לא מחוברים כאוזניות?).", false)
        }
    }

    fun shutdown() {
        cancel()
        fileQueue.clear(); runCatching { player?.release() }; player = null
        recognizer?.destroy(); recognizer = null
        tts?.shutdown(); tts = null
        if (useBluetoothHeadset) routeAudio(false)
    }

    companion object {
        private val WAKE_TOKEN = Any()
        fun isHebrew(text: String) = Hebrew.isHebrew(text)

        /** 1-based index of the word that starts at or contains [offset]. */
        fun wordIndexAt(text: String, offset: Int): Int {
            var n = 0
            for (m in WORD.findAll(text)) { if (m.range.first > offset) break; n++ }
            return maxOf(1, n)
        }
        private val WORD = Regex("\\S+")
    }
}
