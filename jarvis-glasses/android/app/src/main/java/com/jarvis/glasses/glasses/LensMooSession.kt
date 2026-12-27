/*
 * LensMoo / XKOENPRO session over a byte stream (Bluetooth SPP on the phone, pipes in tests).
 *
 * Behaviour ported from CyanBridge pull request #32 (LensMooSession.kt, LensMooPhotoFlow.kt,
 * LensMooCameraStop.kt) in FerSaiyan/Alternative-HeyCyan-App-and-SDK, Apache License 2.0.
 * Changes: transport abstraction, opt-in lab preview, no Android logging, explicit Hebrew errors.
 * Upstream validated this on XKOENPRO-12 firmware 1.0.2; it is NOT yet verified on the user's unit.
 */
package com.jarvis.glasses.glasses

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

interface ByteTransport : Closeable {
    val input: InputStream
    val output: OutputStream
}

class LensMooSession(
    private val transport: ByteTransport,
    private val onAiButton: () -> Unit = {},
    private val onDisconnected: (String) -> Unit = {},
    private val replyTimeoutMs: Long = 12_000,
    private val eventTimeoutMs: Long = 15_000,
    /** Lab observer: every node the glasses push (URN, format, payload length). Values are never passed on. */
    private val onNode: ((urn: String, format: Int, length: Int) -> Unit)? = null,
) : Closeable {
    data class Info(val model: String, val version: String, val battery: Int?)

    private class Received(val node: LensMooProtocol.Node, val atNanos: Long, val action: Int)

    private val writeLock = Any()
    private val operations = Any()
    private var order = 0
    private var pkg = 0
    private val replies = LinkedBlockingQueue<Received>(256)
    private val events = LinkedBlockingQueue<LensMooProtocol.Node>(256)
    private val media = LinkedBlockingQueue<Pair<Int, ByteArray>>(8)
    private val seen = ArrayDeque<ByteArray>()
    private val photoParts = mutableListOf<ByteArray>()
    private var photoOrder = -1
    private var lastFinal: ByteArray? = null
    private var middle = 0
    private val random = SecureRandom()
    @Volatile private var failure: Throwable? = null
    @Volatile private var closed = false
    private var reader: Thread? = null

    val isOpen: Boolean get() = !closed && failure == null

    private fun send(bytes: ByteArray) = synchronized(writeLock) {
        if (closed) throw GlassesException("המשקפיים מנותקים")
        transport.output.write(bytes)
        transport.output.flush()
    }

    private fun next(): Int = synchronized(writeLock) { order = (order + 1) % 253; order }

    private fun alive() {
        failure?.let { throw GlassesException("החיבור למשקפיים נקטע", it) }
        if (closed) throw GlassesException("המשקפיים מנותקים")
    }

    fun startReader() {
        reader = Thread({
            val parser = LensMooProtocol.Parser()
            val buffer = ByteArray(8192)
            try {
                while (!closed) {
                    val count = transport.input.read(buffer)
                    if (count <= 0) throw LensMooProtocolException("SPP EOF")
                    parser.feed(buffer.copyOf(count)).forEach(::handle)
                }
            } catch (t: Throwable) {
                if (!closed) {
                    failure = t
                    closed = true
                    runCatching { transport.close() }
                    onDisconnected(t.message ?: t.javaClass.simpleName)
                }
            }
        }, "LensMoo-SPP").apply { isDaemon = true; start() }
    }

    private var responseFormat = -1

    private fun request(urn: String, data: ByteArray = byteArrayOf(), action: Int = 1, format: Int = 0): ByteArray {
        alive()
        replies.removeIf { it.node.urn == urn }
        pkg = (pkg + 1) and 65535
        val sentAt = System.nanoTime()
        send(LensMooProtocol.node(next(), pkg, urn, data, action, format))
        val end = sentAt + TimeUnit.MILLISECONDS.toNanos(replyTimeoutMs)
        while (System.nanoTime() < end) {
            alive()
            val r = replies.poll(50, TimeUnit.MILLISECONDS) ?: continue
            if (r.atNanos >= sentAt && r.node.urn == urn && (r.action and 7) != 3) {
                responseFormat = r.node.format
                return r.node.data
            }
        }
        close()
        throw GlassesException("המשקפיים לא ענו לפקודה $urn")
    }

    private fun ok(data: ByteArray) {
        if (!data.contentEquals(byteArrayOf(0))) throw GlassesException("המשקפיים דחו את הפעולה")
    }

    // Use only the normal device-identification prefix. Never authorize an owner here.
    private fun identifyDevice(stage: (String) -> Unit) {
        stage("0001")
        request("0001", ascii(61), 3)
        stage("0002")
        val prefix = ascii(14); val seed = ascii(2); val challenge = ascii(32)
        val auth = prefix + seed + LensMooProtocol.crypt(((seed[0].toInt() and 255) shl 8) or (seed[1].toInt() and 255), challenge) + ascii(16)
        if (!LensMooProtocol.verify(auth, request("0002", auth, 3))) {
            throw GlassesException("אימות המשקפיים נכשל: ייתכן שאלה אינם משקפי LensMoo/XKOENPRO")
        }
        stage("7100")
        request("7100")
    }

    fun probe(stage: (String) -> Unit) = synchronized(operations) {
        try { identifyDevice(stage) } finally { close() }
    }

    /**
     * Lab only: the identification prefix, then nothing is sent except the envelope acknowledgements this session
     * already sends for every frame the glasses push. Waits up to [durationMs] (or until [active] is false) so the
     * user can tap or press; unsolicited nodes reach [onNode]. Owner authorization is never attempted, so the glasses
     * may push nothing at all, which is inconclusive.
     */
    fun listen(stage: (String) -> Unit, durationMs: Long, active: () -> Boolean) = synchronized(operations) {
        try {
            identifyDevice(stage)
            stage("listen")
            val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(durationMs)
            while (System.nanoTime() < end && active()) { alive(); Thread.sleep(100) }
        } finally { close() }
    }

    @Volatile private var authorized = false
    private class Stream(val deliver: (ByteArray) -> Unit, val video: LensMooVideo = LensMooVideo())
    @Volatile private var stream: Stream? = null
    /** Counts of the current or last preview, for the local recording report. */
    @Volatile internal var previewChunks = 0; private set
    @Volatile internal var previewExpired = 0; private set

    fun preview(deliver: (ByteArray) -> Unit, active: () -> Boolean) =
        runPreview(false, deliver, active)

    internal fun samplePreview(deliver: (ByteArray) -> Unit, active: () -> Boolean) =
        runPreview(true, deliver, active)

    private fun runPreview(reuse: Boolean, deliver: (ByteArray) -> Unit, active: () -> Boolean) = synchronized(operations) {
        check(authorized && isOpen && stream == null)
        if (!active()) return@synchronized
        previewChunks = 0; previewExpired = 0
        stream = Stream(deliver)
        var completed = false
        try {
            ok(request("5720", byteArrayOf(1), 3))
            while (active()) { alive(); Thread.sleep(2) }
            completed = true
        } finally {
            stream = null
            var idle = false
            try {
                confirmCameraIdle()
                idle = true
            } finally {
                if (!reuse || !completed || !idle) close()
            }
        }
    }

    enum class OwnerResult { ACCEPTED, NOT_ACCEPTED, UNKNOWN }

    private fun reconnect(ownerId: String, stage: (String) -> Unit): OwnerResult {
        val bytes = ownerId.toByteArray()
        require(ownerId.isNotBlank() && bytes.size in 1..255 && ownerId.none { it.isISOControl() })
        identifyDevice(stage)
        stage("102E")
        val reply = request("102E", byteArrayOf(2) + ByteArray(16) + byteArrayOf(bytes.size.toByte()) + bytes, 3)
        return when {
            reply.contentEquals(byteArrayOf(2, 0)) -> OwnerResult.ACCEPTED
            reply.size == 2 && reply[0].toInt() == 2 -> OwnerResult.NOT_ACCEPTED
            else -> OwnerResult.UNKNOWN
        }
    }

    /** One normal reconnect check for the exact ID supplied by the user. No follow-up commands. */
    fun checkOwner(ownerId: String, stage: (String) -> Unit = {}): OwnerResult = synchronized(operations) {
        try { reconnect(ownerId, stage) } finally { close() }
    }

    /** Handshake order from PR #32. [ownerId] must match the glasses' owner record. */
    fun handshake(ownerId: String): Info = synchronized(operations) {
        try {
            when (reconnect(ownerId) {}) {
                OwnerResult.ACCEPTED -> Unit
                OwnerResult.NOT_ACCEPTED -> throw GlassesException("המשקפיים לא אישרו את מזהה הבעלים (Owner ID).")
                OwnerResult.UNKNOWN -> throw GlassesException("תשובת האימות אינה מוכרת. לא ניתן לאשר את המזהה.")
            }
            request("7110")
            val now = Date()
            val clock = JSONObject()
                .put("currDate", SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now))
                .put("currTime", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(now))
                .put("timeZoo", TimeZone.getDefault().getDisplayName(false, TimeZone.SHORT))
                .put("timestamp", now.time / 1000)
            ok(request("1007", clock.toString().toByteArray(), 3, 2))
            val info = runCatching { JSONObject(request("1001").toString(Charsets.UTF_8)) }.getOrNull()
            val battery = runCatching { battery() }.getOrNull()
            request("5713")
            authorized = true
            Info(info?.optString("prod_mode")?.take(80).orEmpty(), info?.optString("soft_ver")?.take(40).orEmpty(), battery)
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    /** Explicit read-only health check (battery query); not an assumed vendor heartbeat. */
    fun battery(): Int = synchronized(operations) {
        val data = request("1003")
        LensMooProtocol.batteryPercent(responseFormat, data)
    }

    /** Take one photo and download the JPEG (PR #32 LensMooPhotoFlow + LensMooCameraStop). */
    fun capture(onShutter: () -> Unit = {}): ByteArray = synchronized(operations) {
        try {
            confirmCameraIdle()
            val before = listPhotos().toSet()
            events.clear()
            ok(request("57B0", byteArrayOf(), 3))
            waitEvent("57B1", byteArrayOf(1))
            onShutter()
            confirmCameraIdle()
            val added = listPhotos().toSet() - before
            if (added.size != 1) throw GlassesException("לא הצלחתי לזהות את התמונה החדשה במשקפיים")
            download(added.single())
        } catch (t: Throwable) {
            // Never leave the camera running: one bounded stop attempt, then disconnect (as upstream).
            if (isOpen) runCatching { confirmCameraIdle() }.onFailure { close() }
            throw t
        }
    }

    private fun waitEvent(urn: String, value: ByteArray) {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(eventTimeoutMs)
        while (System.nanoTime() < end) {
            alive()
            val n = events.poll(50, TimeUnit.MILLISECONDS) ?: continue
            if (n.urn == urn && n.data.contentEquals(value)) return
        }
        throw GlassesException("המצלמה במשקפיים לא אישרה את הצילום ($urn)")
    }

    private fun confirmCameraIdle() {
        repeat(2) {
            events.clear()
            ok(request("5720", byteArrayOf(0), 3))
            val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(eventTimeoutMs)
            var state: Int? = null
            while (System.nanoTime() < end && state == null) {
                alive()
                val n = events.poll(50, TimeUnit.MILLISECONDS) ?: continue
                if (n.urn == "5710") {
                    if (n.format != 0 || n.data.size != 1) throw GlassesException("מצב מצלמה לא תקין")
                    state = n.data[0].toInt() and 255
                }
            }
            when (state) {
                0 -> return
                2 -> Unit // hardware trace: first stop can report 2, the second reports idle
                null -> throw GlassesException("המצלמה במשקפיים לא חזרה למצב מנוחה")
                else -> throw GlassesException("מצב מצלמה לא מוכר ($state)")
            }
        }
        throw GlassesException("המצלמה במשקפיים לא חזרה למצב מנוחה")
    }

    private fun element(names: Boolean): ByteArray {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < end) {
            alive()
            val item = media.poll(50, TimeUnit.MILLISECONDS) ?: continue
            if ((item.first != 0) != names) throw GlassesException("נתוני מדיה לא צפויים מהמשקפיים")
            return item.second
        }
        throw GlassesException("העברת התמונה מהמשקפיים נתקעה")
    }

    private fun listPhotos(): List<String> {
        try {
            media.clear()
            ok(request("7200", byteArrayOf(0), 3))
            return element(true).toString(Charsets.UTF_8).split('|').filter { it.isNotEmpty() }
        } finally {
            if (isOpen) ok(request("7500", byteArrayOf(0), 3))
        }
    }

    private fun download(name: String): ByteArray {
        try {
            media.clear()
            ok(request("7200", byteArrayOf(0), 3))
            if (name !in element(true).toString(Charsets.UTF_8).split('|')) throw GlassesException("התמונה נעלמה מהמשקפיים")
            val count = request("7310", name.toByteArray(), 2)
            if (count.size != 1 || count[0].toInt() !in 1..127) throw GlassesException("מספר חלקי תמונה לא תקין")
            val out = ByteArrayOutputStream()
            for (i in 1..count[0].toInt()) {
                ok(request("7300", byteArrayOf(i.toByte()), 2))
                val part = element(false)
                if (out.size() + part.size > 32 * 1024 * 1024) throw GlassesException("התמונה גדולה מדי")
                out.write(part)
            }
            val b = out.toByteArray()
            val jpeg = b.size >= 4 && b[0] == 0xff.toByte() && b[1] == 0xd8.toByte() &&
                b[b.size - 2] == 0xff.toByte() && b.last() == 0xd9.toByte()
            if (!jpeg) throw GlassesException("הקובץ מהמשקפיים אינו JPEG תקין")
            return b
        } finally {
            if (isOpen) ok(request("7500", byteArrayOf(0), 3))
        }
    }

    private fun handle(f: ByteArray) {
        when (f[0].toInt() and 255) {
            0x30 -> if ((f[2].toInt() and 255) in 1..2) {
                send(LensMooProtocol.envelope(0x30, next(), 4, byteArrayOf(1, f[1])))
                if (seen.any { it.contentEquals(f) }) return
                seen.addLast(f.copyOf()); if (seen.size > 128) seen.removeFirst()
                val action = LensMooProtocol.frameAction(f)
                for (n in LensMooProtocol.nodes(f)) {
                    onNode?.let { observe -> runCatching { observe(n.urn, n.format, n.data.size) } }
                    if (n.urn in setOf("5710", "57B1", "5790")) { if (!events.offer(n)) { events.poll(); events.offer(n) } }
                    val r = Received(n, System.nanoTime(), action)
                    if (!replies.offer(r)) { replies.poll(); replies.offer(r) }
                    if ((n.urn == "C001" || n.urn == "C002") && n.format == 0 && n.data.isEmpty()) {
                        send(LensMooProtocol.node(next(), 0, n.urn, byteArrayOf(0), 100, 0, 2))
                        if (n.urn == "C001") Thread({ onAiButton() }, "LensMoo-button").start()
                    }
                }
            }
            0x4a -> photo(f)
            0x1e -> stream?.let { current ->
                val packet = current.video.accept(f)
                previewChunks = current.video.chunks
                previewExpired = current.video.expired
                // A repeated final fragment means our acknowledgement was late or lost: answer it, deliver nothing.
                if (packet != null || current.video.repeated) send(LensMooProtocol.envelope(0x1e, order, 2, byteArrayOf(1)))
                packet?.let(current.deliver)
            }
            else -> Unit
        }
    }

    private fun photo(f: ByteArray) {
        if ((f.u16(2) and 0x7fff) != 1) throw LensMooProtocolException("Unexpected media command")
        val kind = f[4].toInt() and 7
        if (kind == 3 && lastFinal?.contentEquals(f) == true) { send(LensMooProtocol.envelope(0x4a, order, 9, byteArrayOf(1))); return }
        if (kind == 0 || kind == 1) lastFinal = null
        var data = f.copyOfRange(16, f.size)
        if (kind in 1..3) {
            if (data.size < 4) throw LensMooProtocolException("Short media chunk")
            val index = data.u32(0)
            if (index !in 0..8191 || (kind == 1) != (index == 0)) throw LensMooProtocolException("Bad media index")
            val chunk = data.copyOfRange(4, data.size)
            if (photoParts.isEmpty()) { if (kind != 1) throw LensMooProtocolException("Media chunk out of order"); photoOrder = f[1].toInt() }
            if (photoOrder != f[1].toInt()) throw LensMooProtocolException("Interleaved media transfer")
            if (index < photoParts.size) { if (!photoParts[index].contentEquals(chunk)) throw LensMooProtocolException("Conflicting media chunk"); return }
            if (index != photoParts.size) throw LensMooProtocolException("Missing media chunk")
            photoParts.add(chunk)
            if (photoParts.sumOf { it.size } > 2 * 1024 * 1024) throw LensMooProtocolException("Media chunk too large")
            if (kind == 2 && ++middle > 20) { send(byteArrayOf(0, 1, 0, 1)); middle = 0 }
            if (kind != 3) return
            data = photoParts.flatMap { it.asIterable() }.toByteArray()
            photoParts.clear()
            send(LensMooProtocol.envelope(0x4a, order, 9, byteArrayOf(1)))
            lastFinal = f.copyOf()
        } else if (kind != 0 || photoParts.isNotEmpty()) throw LensMooProtocolException("Bad media frame")
        if (data.size < 5 || data.u32(1) != data.size) throw LensMooProtocolException("Bad media length")
        if (!media.offer((data[0].toInt() and 255) to data.copyOfRange(5, data.size))) throw LensMooProtocolException("Media queue full")
    }

    private fun ascii(n: Int): ByteArray {
        val alnum = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
        return ByteArray(n) { alnum[random.nextInt(alnum.length)].code.toByte() }
    }

    override fun close() {
        closed = true
        runCatching { transport.close() }
    }
}
