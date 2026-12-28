package com.jarvis.glasses.vision

/** Why a recording ended. [he] is what the user sees or hears; it never contains exception text. */
internal enum class StopReason(val he: String) {
    USER("עצרת את הצילום"), CANCELLED("הצילום בוטל"),
    TIME_LIMIT("הגעת לדקה"), SIZE_LIMIT("הסרטון הגיע לגודל המרבי"),
    NO_PICTURE("לא הגיעה תמונה מהמשקפיים"), STREAM_STALLED("התמונות מהמשקפיים הפסיקו להגיע"),
    BAD_DATA("הגיעו נתוני תמונה פגומים"), FORMAT_CHANGED("המשקפיים שינו את מבנה השידור"),
    DISCONNECTED("החיבור למשקפיים נותק"), VISION_OFF("הרשאת הראייה כובתה"), FAILED("אירעה תקלה בהקלטה"),
}

internal enum class ClipVerdict(val publish: Boolean) {
    OK(true), PARTIAL(true), CANCELLED(false), NO_PICTURE(false), NO_MOTION_DATA(false), TOO_SHORT(false)
}

/** Numbers about one recording. No pictures, identifiers or fingerprints. */
internal class ClipStats {
    var chunks = 0; var expired = 0
    var packets = 0; var rejected = 0
    var queuePeak = 0; var previewDrops = 0; var previewFailed = false
    var decoderIn = 0; var decoderOut = 0; var rendered = 0
    var muxed = 0; var checked = 0
    var maxGapMs = 0L; var elapsedMs = 0L
    var failedStage = ""
}

/**
 * Recording core without Android types. Pictures are kept when they arrive ([offer], Bluetooth reader thread).
 * The screen has its own small queue, so a slow or stuck decoder loses preview pictures and never recorded ones.
 */
internal class ClipRecorder(private val startedMs: Long, val clip: AvcClip = AvcClip()) {
    interface Preview {
        /** False when the decoder has no room now. */
        fun feed(packet: ByteArray): Boolean
        /** Number of pictures put on the screen. */
        fun drain(): Int
    }

    val stats = ClipStats()
    @Volatile var stopReason: StopReason? = null; private set
    private val queue = ArrayDeque<ByteArray>()
    private var needKey = true
    private var needKeySinceUs = Long.MIN_VALUE
    private var badRun = 0
    private var firstUs = -1L
    private var lastUs = -1L

    @Synchronized fun offer(packet: ByteArray, nowUs: Long) {
        if (stopReason != null) return
        stats.packets++
        val restarts = clip.restarts
        when (clip.add(packet, nowUs)) {
            AvcClip.Added.PICTURE -> {
                if (clip.restarts != restarts) {
                    queue.clear()
                    needKey = true
                    firstUs = -1
                }
                badRun = 0
                if (firstUs < 0) firstUs = nowUs else stats.maxGapMs = maxOf(stats.maxGapMs, (nowUs - lastUs) / 1000)
                lastUs = nowUs
            }
            AvcClip.Added.CONTINUED, AvcClip.Added.IGNORED -> Unit
            AvcClip.Added.DAMAGED -> {
                stats.rejected++
                if (++badRun >= MAX_BAD_RUN) stopReason = StopReason.BAD_DATA
                return
            }
            AvcClip.Added.CHANGED -> { stopReason = StopReason.FORMAT_CHANGED; return }
            AvcClip.Added.FULL -> { stopReason = StopReason.SIZE_LIMIT; return }
            AvcClip.Added.TOO_LONG -> { stopReason = StopReason.TIME_LIMIT; return }
        }
        if (stats.previewFailed) return
        var previewPacket = packet
        if (needKey) {
            if (needKeySinceUs == Long.MIN_VALUE) needKeySinceUs = nowUs
            // An encoder may never send another key picture. After a while a rough preview beats a frozen one.
            val units = AvcClip.split(packet).orEmpty()
            val key = units.any { it.type == 5 && it.first }
            if (!key && nowUs - needKeySinceUs < KEY_WAIT_US) { stats.previewDrops++; return }
            // Configuration may arrive separately while waiting for the first IDR,
            // or be lost when a slow preview overflows. Restore it only for the decoder.
            if (key && clip.sps != null && clip.pps != null &&
                (units.none { it.type == 7 } || units.none { it.type == 8 })) {
                previewPacket = java.io.ByteArrayOutputStream().apply {
                    write(clip.sps!!)
                    write(clip.pps!!)
                    units.filterNot { it.type == 7 || it.type == 8 }.forEach { write(it.bytes) }
                }.toByteArray()
            }
            needKey = false
        }
        if (queue.size >= PREVIEW_QUEUE) {
            stats.previewDrops += queue.size + 1
            queue.clear(); needKey = true; needKeySinceUs = nowUs
            return
        }
        queue.addLast(previewPacket)
        stats.queuePeak = maxOf(stats.queuePeak, queue.size)
    }

    /** One step of the owning thread. False once the recording is over. */
    fun pump(nowMs: Long, preview: Preview): Boolean {
        if (stopReason != null) return false
        if (!stats.previewFailed) try {
            while (true) {
                val next = synchronized(this) { queue.firstOrNull() } ?: break
                if (!preview.feed(next)) break
                synchronized(this) { if (queue.firstOrNull() === next) queue.removeFirst() }
                stats.decoderIn++
            }
            stats.rendered += preview.drain()
        } catch (_: Exception) {
            // Only the picture on the screen is lost.
            synchronized(this) { stats.previewFailed = true; queue.clear() }
        }
        synchronized(this) {
            if (stopReason == null) stopReason = when {
                firstUs < 0 && nowMs - startedMs > FIRST_PICTURE_MS -> StopReason.NO_PICTURE
                firstUs >= 0 && nowMs - firstUs / 1000 >= 60_000 -> StopReason.TIME_LIMIT
                firstUs >= 0 && nowMs - lastUs / 1000 > STALL_MS -> StopReason.STREAM_STALLED
                else -> null
            }
            return stopReason == null
        }
    }

    /** Ends the recording. The first reason is kept, except that a cancel always wins. */
    @Synchronized fun finish(reason: StopReason, nowMs: Long) {
        if (stopReason == null || reason == StopReason.CANCELLED) stopReason = reason
        stats.elapsedMs = nowMs - startedMs
        if (lastUs >= 0) stats.maxGapMs = maxOf(stats.maxGapMs, minOf(nowMs - lastUs / 1000, stats.elapsedMs))
        queue.clear()
    }

    fun verdict(): ClipVerdict = when {
        stopReason == StopReason.CANCELLED -> ClipVerdict.CANCELLED
        clip.frames.isEmpty() -> ClipVerdict.NO_PICTURE
        clip.frames.size == 1 -> ClipVerdict.NO_MOTION_DATA
        clip.frames.last().us < MIN_LENGTH_US -> ClipVerdict.TOO_SHORT
        stopReason !in setOf(StopReason.USER, StopReason.TIME_LIMIT, StopReason.SIZE_LIMIT) ||
            stats.maxGapMs > PARTIAL_GAP_MS -> ClipVerdict.PARTIAL
        else -> ClipVerdict.OK
    }

    fun messageHe(): String {
        if (stopReason == StopReason.FORMAT_CHANGED && !verdict().publish)
            return "הגדרות השידור השתנו לפני שהתקבל סרטון מספיק ארוך. נסה תצוגה חיה ואז צלם שוב."
        val why = stopReason?.he ?: ""
        return when (verdict()) {
            ClipVerdict.OK -> "הסרטון נשמר, ${clip.seconds} שניות."
            ClipVerdict.PARTIAL -> if (stopReason == StopReason.USER) "נשמר סרטון, אבל חלק מהתמונות לא הגיעו והתנועה תיעצר לרגע."
                else "נשמר רק חלק מהסרטון, ${clip.seconds} שניות. $why."
            ClipVerdict.CANCELLED -> "הצילום בוטל ולא נשמר קובץ."
            ClipVerdict.NO_PICTURE -> "לא נשמר סרטון. $why. בדוק את החיבור ונסה שוב."
            ClipVerdict.NO_MOTION_DATA -> "לא נשמר סרטון, כי הגיעה רק תמונה אחת. $why. נסה שוב."
            ClipVerdict.TOO_SHORT -> "לא נשמר סרטון, כי הגיע פחות מחצי שנייה. $why. נסה לצלם כמה שניות."
        }
    }

    /** Short text for the user to copy. Counts, times and a stage name only. */
    fun report(): String = buildString {
        val f = clip.frames
        appendLine("JARVIS video report")
        appendLine("stop: ${stopReason ?: "-"}  result: ${verdict()}" + if (stats.failedStage.isEmpty()) "" else "  failed at: ${stats.failedStage}")
        appendLine("chunks: ${stats.chunks}  lost in transfer: ${stats.expired}  packets: ${stats.packets}  damaged: ${stats.rejected}")
        appendLine("header updates: ${clip.refreshes}  warmup resets: ${clip.restarts}  incompatible: ${clip.incompatible}  size: ${clip.size() ?: "-"}")
        appendLine("pictures: ${f.size}  key pictures: ${f.count { it.key }}")
        appendLine("preview queue peak: ${stats.queuePeak}  drops: ${stats.previewDrops}  failed: ${stats.previewFailed}")
        appendLine("decoder in/out: ${stats.decoderIn}/${stats.decoderOut}  rendered: ${stats.rendered}")
        appendLine("muxed: ${stats.muxed}  decoded back: ${stats.checked}")
        append("pts ms: ${(f.firstOrNull()?.us ?: 0) / 1000}-${(f.lastOrNull()?.us ?: 0) / 1000}  max gap ms: ${stats.maxGapMs}  elapsed ms: ${stats.elapsedMs}")
    }

    companion object {
        const val PREVIEW_QUEUE = 16
        const val FIRST_PICTURE_MS = 10_000L
        const val STALL_MS = 5_000L
        const val PARTIAL_GAP_MS = 3_000L
        const val MIN_LENGTH_US = 500_000L
        private const val KEY_WAIT_US = 3_000_000L
        private const val MAX_BAD_RUN = 10

        /** Pictures decoded back from the finished file must reach its start, 10, 50 and 90 percent, and its end. */
        fun playable(decodedUs: List<Long>, lastUs: Long, toleranceUs: Long): Boolean =
            decodedUs.size >= 2 && listOf(0.0, 0.1, 0.5, 0.9, 1.0).all { part ->
                decodedUs.any { kotlin.math.abs(it - (lastUs * part).toLong()) <= toleranceUs }
            }
    }
}
