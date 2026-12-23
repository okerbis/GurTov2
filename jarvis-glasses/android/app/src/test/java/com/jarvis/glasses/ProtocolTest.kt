package com.jarvis.glasses

import com.jarvis.glasses.net.Backoff
import com.jarvis.glasses.protocol.Endpoint
import com.jarvis.glasses.protocol.Incoming
import com.jarvis.glasses.protocol.Messages
import com.jarvis.glasses.protocol.PairingPayload
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64
import kotlin.random.Random

class ProtocolTest {
    private val fp = "ab".repeat(32)

    @Test fun parsesPairingPayloadFromPc() {
        // Same shape as jarvis.security.pairing.qr_payload
        val raw = """{"v":1,"h":["192.168.1.20","100.101.102.103"],"p":8765,"fp":"$fp","c":"K7PX2M9Q","n":"HOME-PC"}"""
        val p = PairingPayload.parse(raw)
        assertEquals(listOf("192.168.1.20", "100.101.102.103"), p.hosts)
        assertEquals(8765, p.port); assertEquals(fp, p.fingerprint); assertEquals("K7PX2M9Q", p.code); assertEquals("HOME-PC", p.pcName)
    }

    @Test fun rejectsBadPairingPayloads() {
        val bad = listOf(
            "not json", """{"v":2,"h":["a"],"p":1,"fp":"$fp","c":"ABCDEFGH"}""",
            """{"v":1,"h":[],"p":8765,"fp":"$fp","c":"ABCDEFGH"}""",
            """{"v":1,"h":["a b"],"p":8765,"fp":"$fp","c":"ABCDEFGH"}""",
            """{"v":1,"h":["pc"],"p":0,"fp":"$fp","c":"ABCDEFGH"}""",
            """{"v":1,"h":["pc"],"p":8765,"fp":"1234","c":"ABCDEFGH"}""",
            """{"v":1,"h":["pc"],"p":8765,"fp":"$fp","c":""}""",
        )
        for (b in bad) try { PairingPayload.parse(b); fail(b) } catch (e: IllegalArgumentException) { assertTrue(e.message!!.isNotEmpty()) }
    }

    @Test fun endpointUrlsAndRoundTrip() {
        val e = Endpoint(listOf("192.168.1.20", "fe80::1"), 8765, fp, "PC", "dev1")
        assertEquals("wss://192.168.1.20:8765/ws", e.wsUrl("192.168.1.20"))
        assertEquals("wss://[fe80::1]:8765/ws", e.wsUrl("fe80::1"))
        assertEquals(e, Endpoint.fromJson(JSONObject(e.toJson().toString())))
    }

    @Test fun outgoingMessagesMatchServerSchema() {
        val u = Messages.utterance("מה הצבע")
        assertEquals("utterance", u.getString("type")); assertEquals(1, u.getInt("v")); assertTrue(u.getString("id").length >= 32)
        assertNotEquals(u.getString("id"), Messages.utterance("x").getString("id"))
        val img = Messages.image(byteArrayOf(1, 2, 3), "color.identify", label = "חולצה", screen = 2)
        assertEquals("AQID", img.getString("jpeg_b64")); assertEquals("color.identify", img.getString("purpose"))
        assertEquals(2, img.getInt("screen")); assertTrue(!img.has("question"))
        assertTrue(Base64.getDecoder().decode(img.getString("jpeg_b64")).contentEquals(byteArrayOf(1, 2, 3)))
        val c = Messages.confirmResponse("abc", true)
        assertEquals("confirm_response", c.getString("type")); assertEquals("abc", c.getString("confirmation_id")); assertTrue(c.getBoolean("approved"))
        val s = Messages.glassesStatus("LENSMOO", "XKOENPRO-12", true, null, mapOf("display" to "UNTESTED"))
        assertTrue(s.isNull("battery")); assertEquals("UNTESTED", s.getJSONObject("capabilities").getString("display"))
    }

    @Test fun parsesIncomingMessages() {
        val reply = Incoming.parse(JSONObject("""{"v":1,"type":"reply","speech":"הצבע: כחול","data":{"x":1},"in_reply_to":"m1"}"""))
        assertEquals(Incoming.Reply("הצבע: כחול", (reply as Incoming.Reply).data, false, "m1"), reply)
        val cap = Incoming.parse(JSONObject("""{"type":"capture_request","purpose":"color.match","question":null,"label":"חולצה","speech":"מצלם.","in_reply_to":"m2"}""")) as Incoming.CaptureRequest
        assertEquals("color.match", cap.purpose); assertEquals(null, cap.question); assertEquals("חולצה", cap.label); assertEquals(null, cap.screen)
        val conf = Incoming.parse(JSONObject("""{"type":"confirm_request","confirmation_id":"c1","action":"desktop.open_app","risk":"SENSITIVE","summary_he":"לפתוח כרום?","expires_at":1.5}""")) as Incoming.ConfirmRequest
        assertEquals("c1", conf.confirmationId); assertEquals(null, conf.inReplyTo)
        val err = Incoming.parse(JSONObject("""{"type":"error","error":{"code":"AI_NO_PROVIDER","message_he":"אין ספק","action":"ollama pull","retryable":true},"speech":"אין ספק","in_reply_to":"m3"}""")) as Incoming.Error
        assertEquals("AI_NO_PROVIDER", err.code); assertTrue(err.retryable)
        assertTrue(Incoming.parse(JSONObject("""{"type":"pong","in_reply_to":"p"}""")) is Incoming.Ack)
        assertTrue(Incoming.parse(JSONObject("""{"type":"future"}""")) is Incoming.Other)
    }

    @Test fun backoffIsJitteredAndCapped() {
        val b = Backoff(baseMs = 1000, maxMs = 8000, minMs = 100, random = Random(1))
        val delays = (0 until 12).map { b.next() }
        assertTrue(delays.all { it in 100..8000 })
        b.reset(); assertEquals(0, b.attempt)
        val firsts = (0 until 50).map { Backoff(random = Random(it)).next() }
        assertTrue(firsts.all { it <= 1000 })
    }
}
