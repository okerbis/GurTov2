package com.jarvis.glasses

import com.jarvis.glasses.glasses.ByteTransport
import com.jarvis.glasses.glasses.Evidence
import com.jarvis.glasses.glasses.Family
import com.jarvis.glasses.glasses.GlassesEvent
import com.jarvis.glasses.glasses.GlassesException
import com.jarvis.glasses.glasses.GlassesProfiles
import com.jarvis.glasses.glasses.LensMooGlasses
import com.jarvis.glasses.glasses.LensMooProtocol
import com.jarvis.glasses.glasses.LensMooProtocolException
import com.jarvis.glasses.glasses.LensMooSession
import com.jarvis.glasses.glasses.MockGlasses
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class GlassesTest {
    // ---------------------------------------------------------------------------------- protocol
    @Test fun goldenVectorsFromPr32() {
        assertEquals(0x29b1, LensMooProtocol.crc("123456789".toByteArray()))
        val enc = LensMooProtocol.crypt(0x1234, "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".toByteArray())
        assertEquals("297dd3b84ae60236e301e5adbf4fdbc8253a09ec9ea19e8204d446b8c7d697dcd061d4fd",
            enc.joinToString("") { "%02x".format(it) })
    }

    @Test fun nodeRoundTripAndParser() {
        val f = LensMooProtocol.node(7, 513, "1003", byteArrayOf(0, 76), 2, 0)
        val frames = LensMooProtocol.Parser().run { feed(f.copyOfRange(0, 10)) + feed(f.copyOfRange(10, f.size) + f) }
        assertEquals(2, frames.size)
        val n = LensMooProtocol.nodes(frames[0]).single()
        assertEquals("1003", n.urn); assertEquals(513, n.pkg); assertArrayEquals(byteArrayOf(0, 76), n.data)
        assertEquals(2, LensMooProtocol.frameAction(frames[0]))
        assertEquals(76, LensMooProtocol.batteryPercent(0, n.data))
    }

    @Test fun parserRejectsCorruption() {
        val f = LensMooProtocol.node(1, 1, "1001", "{}".toByteArray(), 1, 0)
        f[f.size - 1] = 0
        try { LensMooProtocol.Parser().feed(f); fail() } catch (e: LensMooProtocolException) { assertEquals("SJ CRC mismatch", e.message) }
        try { LensMooProtocol.Parser().feed(ByteArray(16) { 0x55 }); fail() } catch (e: LensMooProtocolException) { assertEquals("Unknown SJ header", e.message) }
    }

    @Test fun verifyAcceptsGenuineDeviceAnswerOnly() {
        val req = ByteArray(64) { (48 + it % 40).toByte() }
        val good = LensMooProtocol.deviceAuthResponse(req)
        assertTrue(LensMooProtocol.verify(req, good))
        assertFalse(LensMooProtocol.verify(req, good.copyOf().also { it[20] = (it[20] + 1).toByte() }))
        assertFalse(LensMooProtocol.verify(req, ByteArray(10)))
    }

    // ---------------------------------------------------------------------------- identification
    @Test fun classifiesNamesLikePython() {
        val rows = Golden.array("glasses_names.json")
        for (i in 0 until rows.length()) {
            val o = rows.getJSONObject(i)
            assertEquals(o.getString("name"), o.getString("family"), GlassesProfiles.classifyName(o.getString("name")).name)
        }
    }

    @Test fun nothingIsVerifiedAndDisplayIsNeverAssumed() {
        for (f in Family.values()) {
            val caps = GlassesProfiles.forFamily(f)
            assertEquals(GlassesProfiles.NAMES.toSet(), caps.map { it.name }.toSet())
            assertTrue(caps.none { it.evidence == Evidence.VERIFIED })
            val display = caps.single { it.name == "display" }.evidence
            assertTrue(display == Evidence.UNTESTED || display == Evidence.UNSUPPORTED)
        }
    }

    @Test fun mockGlassesCaptureAndFaultInjection() {
        var n = 0
        val g = MockGlasses({ byteArrayOf(0xff.toByte(), 0xd8.toByte(), (n++).toByte()) }, latencyMs = 0)
        try { g.capturePhoto(); fail() } catch (e: GlassesException) { /* not connected */ }
        g.connect()
        assertEquals(0, g.capturePhoto()[2].toInt())
        g.failNextCapture = true
        try { g.capturePhoto(); fail() } catch (e: GlassesException) { /* injected */ }
        assertEquals(1, g.capturePhoto()[2].toInt())
        assertTrue(g.capabilities().all { it.evidence == Evidence.SIMULATED || it.name == "display" })
    }

    // ------------------------------------------------------------------------- session vs simulator
    private class Pipe : ByteTransport {
        val toDevice = PipedOutputStream()
        val fromPhone = PipedInputStream(toDevice, 1 shl 20)
        val toPhone = PipedOutputStream()
        val fromDevice = PipedInputStream(toPhone, 1 shl 20)
        override val input: InputStream get() = fromDevice
        override val output: OutputStream get() = toDevice
        override fun close() { runCatching { toDevice.close() }; runCatching { fromDevice.close() } }
    }

    /** Device side of the documented LensMoo flows (not a firmware model). */
    private class SimDevice(private val pipe: Pipe, val owner: String = "owner-123", val battery: Int = 76,
                            val photo: ByteArray = jpeg(5000), val ignoreUrn: String? = null,
                            val unexpectedOwner: Boolean = false, val stopState: Int = 0) {
        val seen = mutableListOf<String>()
        private var order = 0
        private val photos = mutableListOf("IMG_0001.jpg")
        private val out = pipe.toPhone

        init { Thread(::loop, "sim-device").apply { isDaemon = true; start() } }

        private fun write(b: ByteArray) = synchronized(out) { out.write(b); out.flush() }
        private fun next(): Int { order = (order + 1) % 253; return order }
        private fun reply(urn: String, pkg: Int, data: ByteArray) = write(LensMooProtocol.node(next(), pkg, urn, data, 2, 0, 1))
        private fun event(urn: String, value: Int) = write(LensMooProtocol.node(next(), 0, urn, byteArrayOf(value.toByte()), 1, 0, 1))
        fun pressAiButton() = write(LensMooProtocol.node(next(), 0, "C001", byteArrayOf(), 1, 0, 1))
        fun push(urn: String, data: ByteArray) = write(LensMooProtocol.node(next(), 0, urn, data, 1, 0, 1))

        private fun media(type: Int, payload: ByteArray) {
            val data = ByteBuffer.allocate(5 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
                .put(type.toByte()).putInt(5 + payload.size).put(payload).array()
            write(LensMooProtocol.envelope(0x4a, next(), 1, data))
        }

        private fun loop() {
            val parser = LensMooProtocol.Parser()
            val buf = ByteArray(8192)
            try {
                while (true) {
                    val n = pipe.fromPhone.read(buf)
                    if (n <= 0) return
                    for (f in parser.feed(buf.copyOf(n))) {
                        if (f[0].toInt() != 0x30 || f[2].toInt() != 1) continue
                        for (node in LensMooProtocol.nodes(f)) { seen += node.urn; respond(node) }
                    }
                }
            } catch (e: Exception) { /* closed */ }
        }

        private fun respond(n: LensMooProtocol.Node) {
            if (n.urn == ignoreUrn) return
            when (n.urn) {
                "0002" -> reply("0002", n.pkg, LensMooProtocol.deviceAuthResponse(n.data))
                "102E" -> {
                    val len = n.data[17].toInt() and 255
                    val got = String(n.data, 18, len)
                    reply("102E", n.pkg, if (unexpectedOwner) byteArrayOf(0) else if (got == owner) byteArrayOf(2, 0) else byteArrayOf(2, 1))
                }
                "1001" -> reply("1001", n.pkg, JSONObject().put("prod_mode", "XKOENPRO-SIM").put("soft_ver", "0.0.0").toString().toByteArray())
                "1003" -> reply("1003", n.pkg, byteArrayOf(0, battery.toByte()))
                "5720" -> {
                    reply("5720", n.pkg, byteArrayOf(0))
                    if (n.data.contentEquals(byteArrayOf(1))) {
                        write(LensMooProtocol.envelope(0x1e, next(), 1, byteArrayOf(0,5,0,0,0,0,0,1,103,42)))
                    } else event("5710", stopState)
                }
                "57B0" -> { reply("57B0", n.pkg, byteArrayOf(0)); photos += "IMG_%04d.jpg".format(photos.size + 1); event("57B1", 1) }
                "7200" -> { reply("7200", n.pkg, byteArrayOf(0)); media(1, photos.joinToString("|").toByteArray()) }
                "7310" -> reply("7310", n.pkg, byteArrayOf(2))
                "7300" -> {
                    reply("7300", n.pkg, byteArrayOf(0))
                    val half = photo.size / 2
                    media(0, if (n.data[0].toInt() == 1) photo.copyOfRange(0, half) else photo.copyOfRange(half, photo.size))
                }
                else -> reply(n.urn, n.pkg, byteArrayOf(0))
            }
        }

        companion object {
            fun jpeg(size: Int) = ByteArray(size) { (it % 251).toByte() }.also {
                it[0] = 0xff.toByte(); it[1] = 0xd8.toByte(); it[size - 2] = 0xff.toByte(); it[size - 1] = 0xd9.toByte()
            }
        }
    }

    @Test fun probeEndsBeforeAuthorizationAndCamera() {
        val pipe = Pipe()
        val sim = SimDevice(pipe)
        val s = LensMooSession(pipe, replyTimeoutMs = 800)
        s.startReader()
        val steps = mutableListOf<String>()
        s.probe { steps.add(it) }
        assertEquals(listOf("0001", "0002", "7100"), steps)
        assertEquals(steps, sim.seen)
        assertFalse(s.isOpen)
    }

    @Test fun listenSendsOnlyThePrefixAndReportsPushedNodeNamesAndLengths() {
        val pipe = Pipe()
        val sim = SimDevice(pipe)
        val nodes = java.util.Collections.synchronizedList(mutableListOf<String>())
        val s = LensMooSession(pipe, replyTimeoutMs = 800, onNode = { urn, _, length -> nodes.add("$urn/$length") })
        s.startReader()
        val listening = CountDownLatch(1)
        val active = java.util.concurrent.atomic.AtomicBoolean(true)
        val steps = mutableListOf<String>()
        val t = Thread { s.listen({ steps.add(it); if (it == "listen") listening.countDown() }, 5000) { active.get() } }
        t.start()
        assertTrue(listening.await(5, TimeUnit.SECONDS))
        sim.pressAiButton()
        sim.push("C101", byteArrayOf(1, 2))
        val until = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < until && !nodes.contains("C101/2")) Thread.sleep(20)
        active.set(false)
        t.join(3000)
        assertEquals(listOf("0001", "0002", "7100", "listen"), steps)
        assertEquals(listOf("0001", "0002", "7100"), sim.seen.toList())   // no owner bind, no new commands
        assertTrue(nodes.toString(), nodes.contains("C001/0") && nodes.contains("C101/2"))
        assertFalse(s.isOpen)
    }

    @Test fun accountIdHintMatchesOnlyThirtyTwoHexCharacters() {
        assertTrue(LensMooProtocol.looksLikeAccountId("0123456789abcdef0123456789ABCDEF"))
        assertTrue(LensMooProtocol.looksLikeAccountId(" 0123456789abcdef0123456789abcdef "))
        for (bad in listOf("", "owner-123", "0123456789abcdef0123456789abcde", "0123456789abcdef0123456789abcdef0",
            "0123456789abcdef-0123456789abcde", "g123456789abcdef0123456789abcdef")) assertFalse(bad, LensMooProtocol.looksLikeAccountId(bad))
    }

    @Test fun probeTimeoutShowsStageAndCloses() {
        val pipe = Pipe()
        SimDevice(pipe, ignoreUrn = "0002")
        val s = LensMooSession(pipe, replyTimeoutMs = 300)
        s.startReader()
        var step = ""
        try { s.probe { step = it }; fail() } catch (_: GlassesException) {}
        assertEquals("0002", step)
        assertFalse(s.isOpen)
    }

    @Test fun checkOnlyClosesBeforeClockOrMedia() {
        val id = "EXAMPLE-ID---"
        for (expected in LensMooSession.OwnerResult.values()) {
            val pipe = Pipe()
            val sim = SimDevice(pipe, owner = id, unexpectedOwner = expected == LensMooSession.OwnerResult.UNKNOWN)
            val session = LensMooSession(pipe, replyTimeoutMs = 800)
            session.startReader()
            val input = if (expected == LensMooSession.OwnerResult.NOT_ACCEPTED) "other" else id
            assertEquals(expected, session.checkOwner(input))
            assertEquals(listOf("0001", "0002", "7100", "102E"), sim.seen)
            assertFalse(session.isOpen)
        }
    }

    @Test fun checkOnlyTimeoutIsNotARejection() {
        val pipe = Pipe()
        val sim = SimDevice(pipe, ignoreUrn = "102E")
        val s = LensMooSession(pipe, replyTimeoutMs = 400)
        s.startReader()
        try { s.checkOwner("example"); fail() } catch (e: GlassesException) {
            assertTrue(e.messageHe.contains("102E"))
        }
        assertFalse(s.isOpen)
        assertEquals(1, sim.seen.count { it == "102E" })
    }

    @Test fun checkOnlyInvalidInputNeverSent() {
        for (invalid in listOf("", "   ", "a\nb", "x".repeat(256))) {
            val pipe = Pipe()
            val s = LensMooSession(pipe)
            try { s.checkOwner(invalid); fail() } catch (_: IllegalArgumentException) {}
            assertFalse(s.isOpen)
            assertEquals(0, pipe.fromPhone.available())
        }
    }

    @Test fun previewRequiresAuthorization() {
        val pipe = Pipe()
        LensMooSession(pipe).use { s ->
            try { s.preview({}, { false }); fail() } catch (_: IllegalStateException) {}
        }
    }

    @Test fun previewStartsOnlyOnRequestAndConfirmsStop() {
        val pipe = Pipe()
        val sim = SimDevice(pipe)
        val s = LensMooSession(pipe, replyTimeoutMs = 1000, eventTimeoutMs = 1000)
        s.startReader()
        s.handshake("owner-123")
        assertFalse(sim.seen.contains("5720"))
        val frames = java.util.concurrent.ArrayBlockingQueue<ByteArray>(1)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        s.preview({ frames.offer(it) }) { frames.isEmpty() && System.nanoTime() < deadline }
        assertArrayEquals(byteArrayOf(0,0,1,103,42), frames.poll())
        assertEquals(listOf("5720","5720"), sim.seen.takeLast(2))
        assertFalse(s.isOpen)
    }

    @Test fun consecutiveSamplesReuseAuthenticatedIdleSession() {
        val pipe = Pipe()
        val sim = SimDevice(pipe)
        LensMooSession(pipe, replyTimeoutMs = 1000, eventTimeoutMs = 1000).use { s ->
            s.startReader()
            s.handshake("owner-123")
            s.samplePreview({ fail() }, { false })
            assertFalse(sim.seen.contains("5720"))
            repeat(2) {
                val frames = java.util.concurrent.ArrayBlockingQueue<ByteArray>(1)
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                s.samplePreview({ frames.offer(it) }) { frames.isEmpty() && System.nanoTime() < deadline }
                assertTrue(frames.poll() != null)
                assertTrue(s.isOpen)
                assertEquals(76, s.battery())
            }
            assertEquals(4, sim.seen.count { it == "5720" })
            assertEquals(1, sim.seen.count { it == "102E" })
        }
    }

    @Test fun sampleClosesIfIdleNotConfirmed() {
        val pipe = Pipe()
        val sim = SimDevice(pipe, stopState = 2)
        val s = LensMooSession(pipe, replyTimeoutMs = 1000, eventTimeoutMs = 1000)
        s.startReader()
        s.handshake("owner-123")
        var start = true
        try {
            s.samplePreview({}) { start.also { start = false } }
            fail()
        } catch (_: GlassesException) {}
        assertFalse(s.isOpen)
        assertEquals(3, sim.seen.count { it == "5720" })
    }

    @Test fun sampleClosesIfDecoderFails() {
        val pipe = Pipe()
        val sim = SimDevice(pipe)
        val s = LensMooSession(pipe, replyTimeoutMs = 1000, eventTimeoutMs = 1000)
        s.startReader()
        s.handshake("owner-123")
        var start = true
        try {
            s.samplePreview({}) { if (!start) error("decoder"); start = false; true }
            fail()
        } catch (_: IllegalStateException) {}
        assertFalse(s.isOpen)
        assertEquals(2, sim.seen.count { it == "5720" })
    }

    @Test fun videoPacketAndFragments() {
        val v = com.jarvis.glasses.glasses.LensMooVideo()
        val nal = byteArrayOf(0,0,0,1,103,42)
        val body = byteArrayOf(0,6,0,0,0) + nal
        fun frame(bytes: ByteArray, kind: Int) = LensMooProtocol.envelope(0x1e, 7, 1, bytes, kind)
        assertArrayEquals(nal, v.accept(frame(body, 0)))
        assertEquals(null, v.accept(frame(ByteArray(4) + body.take(6).toByteArray(), 1)))
        assertArrayEquals(nal, v.accept(frame(byteArrayOf(1,0,0,0) + body.drop(6).toByteArray(), 3)))
        try { v.accept(frame(body.copyOf(9),0)); fail() } catch (_: IllegalArgumentException) {}
    }

    @Test fun handshakeBatteryAndPhotoAgainstSimulator() {
        val pipe = Pipe()
        val dev = SimDevice(pipe)
        val button = CountDownLatch(1)
        val s = LensMooSession(pipe, onAiButton = { button.countDown() })
        s.startReader()
        val info = s.handshake("owner-123")
        assertEquals("XKOENPRO-SIM", info.model); assertEquals(76, info.battery)
        assertEquals(listOf("0001", "0002", "7100", "102E", "7110", "1007", "1001", "1003", "5713"), dev.seen.toList())
        assertEquals(76, s.battery())
        val photo = s.capture()
        assertArrayEquals(dev.photo, photo)
        dev.pressAiButton()
        assertTrue(button.await(5, TimeUnit.SECONDS))
        s.close()
        assertFalse(s.isOpen)
    }

    @Test fun wrongOwnerIdIsRejectedWithActionableMessage() {
        val pipe = Pipe()
        SimDevice(pipe, owner = "real-owner")
        val s = LensMooSession(pipe)
        s.startReader()
        try { s.handshake("wrong"); fail() } catch (e: GlassesException) { assertTrue(e.messageHe.contains("Owner ID")) }
        assertFalse(s.isOpen)
    }

    @Test fun silentDeviceTimesOutAndCloses() {
        val pipe = Pipe()
        SimDevice(pipe, ignoreUrn = "7100")
        val s = LensMooSession(pipe, replyTimeoutMs = 500)
        s.startReader()
        try { s.handshake("owner-123"); fail() } catch (e: GlassesException) { assertTrue(e.messageHe.contains("7100")) }
        assertFalse(s.isOpen)
    }

    @Test fun linkLossIsReported() {
        val pipe = Pipe()
        SimDevice(pipe)
        val lost = CountDownLatch(1)
        val s = LensMooSession(pipe, onDisconnected = { lost.countDown() })
        s.startReader()
        s.handshake("owner-123")
        pipe.toPhone.close()
        assertTrue(lost.await(5, TimeUnit.SECONDS))
        assertFalse(s.isOpen)
        try { s.battery(); fail() } catch (e: GlassesException) { /* expected */ }
    }
    @Test fun adapterOpensFreshAuthenticatedSessionPerCapture() {
        val devices = mutableListOf<SimDevice>()
        val g = LensMooGlasses("XKOENPRO-SIM", "owner-123") { Pipe().also { devices += SimDevice(it) } }
        val events = mutableListOf<GlassesEvent>()
        g.onEvent = { synchronized(events) { events += it } }
        g.connect()
        assertTrue(g.connected); assertEquals("XKOENPRO-SIM", g.info?.model)
        assertArrayEquals(devices[0].photo, g.capturePhoto())
        assertArrayEquals(devices[1].photo, g.capturePhoto())
        assertEquals(3, devices.size)  // connect + one fresh session per capture (PR #32 workaround)
        for (d in devices) assertEquals("0001", d.seen.first())
        assertTrue(devices[0].seen.none { it == "57B0" })
        assertTrue(devices[2].seen.contains("57B0"))
        Thread.sleep(200)
        assertTrue("closing the old session must not look like a link loss",
            synchronized(events) { events.none { it is GlassesEvent.Disconnected } })
        g.disconnect()
        assertFalse(g.connected)
    }

    @Test fun adapterReportsFailedReopenAndStaysDisconnected() {
        var n = 0
        val g = LensMooGlasses("XKOENPRO-SIM", "owner-123") {
            if (n++ == 0) Pipe().also { SimDevice(it) } else throw GlassesException("BT down")
        }
        val events = mutableListOf<GlassesEvent>()
        g.onEvent = { synchronized(events) { events += it } }
        g.connect()
        try { g.capturePhoto(); fail() } catch (e: GlassesException) { assertEquals("BT down", e.messageHe) }
        assertFalse(g.connected)
        assertTrue(synchronized(events) { events.any { it is GlassesEvent.Disconnected } })
        try { g.capturePhoto(); fail() } catch (e: GlassesException) { /* not connected */ }
    }

    @Test fun adapterRequiresOwnerId() {
        val g = LensMooGlasses("x", "") { error("must not open") }
        try { g.connect(); fail() } catch (e: GlassesException) { assertTrue(e.messageHe.contains("Owner ID")) }
    }
}
