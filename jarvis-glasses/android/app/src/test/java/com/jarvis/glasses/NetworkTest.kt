package com.jarvis.glasses

import com.jarvis.glasses.net.Backoff
import com.jarvis.glasses.net.JarvisConnection
import com.jarvis.glasses.net.LinkState
import com.jarvis.glasses.net.PairingClient
import com.jarvis.glasses.net.PairingException
import com.jarvis.glasses.net.PinnedHttp
import com.jarvis.glasses.net.PinnedTrustManager
import com.jarvis.glasses.protocol.Endpoint
import com.jarvis.glasses.protocol.Incoming
import com.jarvis.glasses.protocol.Messages
import com.jarvis.glasses.protocol.PairingPayload
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * The phone ↔ PC link against a local TLS WebSocket server that behaves like jarvis/server/app.py:
 * bearer auth, `in_reply_to` replies, de-duplication by id.
 */
class NetworkTest {
    private lateinit var server: MockWebServer
    private val cert = HeldCertificate.Builder().commonName("jarvis-pc").addSubjectAlternativeName("localhost").build()
    private val fp = PinnedTrustManager.sha256Hex(cert.certificate.encoded)
    private val executed = Collections.synchronizedList(mutableListOf<String>())
    private val sockets = CopyOnWriteArrayList<WebSocket>()
    @Volatile private var requireToken = "good-token"

    @Before fun setUp() {
        server = MockWebServer()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(), false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/pair" -> {
                    val body = JSONObject(request.body.readUtf8())
                    if (body.getString("code") == "GOODCODE") MockResponse().setBody("""{"device_id":"d1","token":"${"t".repeat(43)}","pc_name":"HOME-PC"}""")
                    else MockResponse().setResponseCode(403).setBody("""{"error":{"code":"PAIRING_FAILED","message_he":"קוד שגוי"}}""")
                }
                "/ws" -> if (request.getHeader("Authorization") != "Bearer $requireToken") MockResponse().setResponseCode(401)
                else MockResponse().withWebSocketUpgrade(serverSide())
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    @After fun tearDown() {
        // Server-side sockets must be closed or MockWebServer waits for them on shutdown.
        sockets.forEach { runCatching { it.close(1001, "test over") } }
        Thread.sleep(100)
        runCatching { server.shutdown() }
    }

    private val seen = Collections.synchronizedSet(mutableSetOf<String>())

    private fun serverSide() = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            sockets += webSocket
            webSocket.send("""{"v":1,"type":"welcome","device_id":"d1","pc_name":"HOME-PC","server_version":"0.1.0"}""")
        }
        override fun onMessage(webSocket: WebSocket, text: String) {
            val m = JSONObject(text)
            val id = m.getString("id")
            if (seen.add(id)) executed += m.optString("text", m.getString("type"))
            if (m.optString("text") == "silent") return // simulate a reply lost to a network drop
            webSocket.send(JSONObject().put("v", 1).put("type", "reply").put("speech", "ok").put("in_reply_to", id).toString())
        }
    }

    private fun endpoint() = Endpoint(listOf("localhost"), server.port, fp, "HOME-PC", "d1")

    private class Collector : JarvisConnection.Listener {
        val states = LinkedBlockingQueue<LinkState>()
        val messages = LinkedBlockingQueue<Incoming>()
        override fun onState(state: LinkState, detail: String) { states += state }
        override fun onMessage(message: Incoming) { messages += message }
        fun awaitState(s: LinkState, timeoutS: Long = 10): Boolean {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutS)
            while (System.nanoTime() < end) { if (states.poll(100, TimeUnit.MILLISECONDS) == s) return true }
            return false
        }
        fun awaitReply(id: String): Boolean {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (System.nanoTime() < end) { val m = messages.poll(100, TimeUnit.MILLISECONDS) ?: continue; if (m.inReplyTo == id) return true }
            return false
        }
    }

    @Test fun pinnedClientAcceptsOnlyThePairedCertificate() {
        val ok = PinnedHttp.client(fp).newCall(Request.Builder().url(server.url("/nothing")).build()).execute()
        assertEquals(404, ok.code); ok.close()
        try {
            PinnedHttp.client("00".repeat(32)).newCall(Request.Builder().url(server.url("/nothing")).build()).execute()
            fail("a different certificate must be refused")
        } catch (e: javax.net.ssl.SSLException) { /* expected */ }
    }

    @Test fun pairingExchangesCodeForToken() {
        val payload = PairingPayload(listOf("localhost"), server.port, fp, "GOODCODE", "HOME-PC")
        val r = PairingClient().pair(payload, "Z Flip 5", "SM-F731B")
        assertEquals("t".repeat(43), r.token); assertEquals("d1", r.endpoint.deviceId); assertEquals("HOME-PC", r.endpoint.pcName)
        try { PairingClient().pair(payload.copy(code = "BADCODE1"), "x", "y"); fail() } catch (e: PairingException) { assertEquals("קוד שגוי", e.message) }
        try { PairingClient().pair(payload.copy(fingerprint = "11".repeat(32)), "x", "y"); fail() } catch (e: PairingException) { assertTrue(e.message!!.contains("אישור אבטחה")) }
    }

    @Test fun pairingTriesNextHostWhenOneIsUnreachable() {
        val payload = PairingPayload(listOf("127.0.0.1:1".substringBefore(':').let { "10.255.255.1" }, "localhost"), server.port, fp, "GOODCODE", "PC")
        val client = PairingClient { PinnedHttp.client(it).newBuilder().connectTimeout(300, TimeUnit.MILLISECONDS).build() }
        val r = client.pair(payload, "phone", "m")
        assertEquals("localhost", r.endpoint.hosts.first())
    }

    @Test fun connectsSendsAndClearsOutboxOnReply() {
        val c = Collector()
        val conn = JarvisConnection(endpoint(), "good-token", c)
        conn.start()
        assertTrue(c.awaitState(LinkState.CONNECTED))
        val id = conn.send(Messages.utterance("פתח כרום"))
        assertTrue(c.awaitReply(id))
        assertEquals(0, conn.pendingCount)
        conn.stop()
    }

    @Test fun resendsUnansweredMessagesAfterReconnectWithoutDoubleExecution() {
        val c = Collector()
        val conn = JarvisConnection(endpoint(), "good-token", c, backoff = Backoff(baseMs = 50, maxMs = 200, minMs = 10, random = Random(3)))
        conn.start()
        assertTrue(c.awaitState(LinkState.CONNECTED))
        conn.send(Messages.utterance("silent"))          // executed, but the reply never arrives
        Thread.sleep(300)
        assertEquals(1, conn.pendingCount)
        conn.dropConnection()                             // network drop (socket torn down without a close frame)
        assertTrue(c.awaitState(LinkState.WAITING_RETRY))
        val offlineId = conn.send(Messages.utterance("queued while offline"))
        assertTrue(c.awaitState(LinkState.CONNECTED))
        assertTrue(c.awaitReply(offlineId))
        Thread.sleep(300)
        assertEquals(1, executed.count { it == "silent" })              // resent, de-duplicated by id on the PC
        assertEquals(1, executed.count { it == "queued while offline" })
        conn.stop()
    }

    @Test fun oversizedMessageIsRefusedInsteadOfLooping() {
        val conn = JarvisConnection(endpoint(), "good-token", Collector())
        val big = Messages.command("transfer.receive", JSONObject().put("data_b64", "A".repeat(JarvisConnection.MAX_MESSAGE_CHARS)))
        try { conn.send(big); fail("must refuse") } catch (e: IllegalArgumentException) { /* expected */ }
        assertEquals(0, conn.pendingCount)
        conn.stop()
    }

    @Test fun stopsRetryingWhenTokenIsRevoked() {
        requireToken = "something-else"
        val c = Collector()
        val conn = JarvisConnection(endpoint(), "good-token", c)
        conn.start()
        assertTrue(c.awaitState(LinkState.AUTH_FAILED))
        Thread.sleep(500)
        assertEquals(LinkState.AUTH_FAILED, conn.state)
        conn.stop()
    }

    @Test fun wrongCertificateNeverConnects() {
        val c = Collector()
        val conn = JarvisConnection(endpoint().copy(fingerprint = "22".repeat(32)), "good-token", c,
            backoff = Backoff(baseMs = 50, maxMs = 100, minMs = 10))
        conn.start()
        assertTrue(c.awaitState(LinkState.WAITING_RETRY))
        assertTrue(sockets.isEmpty())
        conn.stop()
    }

    @Test fun serverRestartCloseCodeTriggersReconnect() {
        val c = Collector()
        val conn = JarvisConnection(endpoint(), "good-token", c, backoff = Backoff(baseMs = 50, maxMs = 100, minMs = 10))
        conn.start()
        assertTrue(c.awaitState(LinkState.CONNECTED))
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (sockets.isEmpty() && System.nanoTime() < end) Thread.sleep(20)  // server-side onOpen may lag the client's
        sockets.last().close(1012, "server restart")
        assertTrue(c.awaitState(LinkState.WAITING_RETRY))
        assertTrue(c.awaitState(LinkState.CONNECTED))
        conn.stop()
    }
}
