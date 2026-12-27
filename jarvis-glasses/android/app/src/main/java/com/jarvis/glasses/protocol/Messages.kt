package com.jarvis.glasses.protocol

import org.json.JSONObject
import java.util.Base64
import java.util.UUID

/** Builders for client → PC messages (WebSocket protocol v1, see jarvis/server/app.py). */
object Messages {
    fun newId(): String = UUID.randomUUID().toString()

    private fun base(type: String) = JSONObject().put("v", 1).put("type", type).put("id", newId())

    fun utterance(text: String): JSONObject = base("utterance").put("text", text)

    fun image(jpeg: ByteArray, purpose: String, question: String? = null, label: String? = null,
              screen: Int? = null): JSONObject = base("image")
        .put("purpose", purpose)
        .put("jpeg_b64", Base64.getEncoder().encodeToString(jpeg))
        .apply {
            if (question != null) put("question", question)
            if (label != null) put("label", label)
            if (screen != null) put("screen", screen)
        }

    fun command(name: String, args: JSONObject = JSONObject()): JSONObject =
        base("command").put("name", name).put("args", args)

    fun confirmResponse(confirmationId: String, approved: Boolean): JSONObject =
        base("confirm_response").put("confirmation_id", confirmationId).put("approved", approved)

    fun glassesStatus(family: String, name: String, connected: Boolean, battery: Int?,
                      capabilities: Map<String, String>): JSONObject = base("glasses_status")
        .put("family", family).put("name", name).put("connected", connected)
        .put("battery", battery ?: JSONObject.NULL)
        .put("capabilities", JSONObject(capabilities as Map<*, *>))

    fun glassesEvent(kind: String): JSONObject = base("glasses_event").put("kind", kind)

    fun ping(): JSONObject = base("ping")

    /** Ask the PC to speak [text] with its own voice (streamed back as `speech` frames). Never queued offline. */
    fun speak(text: String, personal: Boolean): JSONObject = base("speak").put("text", text).put("personal", personal)

    fun speakCancel(target: String): JSONObject = base("speak_cancel").put("target", target)
}

/** What the PC's `welcome` says about its reply voice (`features.speech`); absent on older PC agents. */
data class PcVoiceInfo(val available: Boolean = false, val engine: String = "", val voice: String = "",
                       val reason: String = "") {
    companion object {
        fun parse(o: JSONObject?): PcVoiceInfo = if (o == null) PcVoiceInfo(reason = "PC agent too old for its own voice")
            else PcVoiceInfo(o.optBoolean("available", false), o.optString("engine"), o.optString("voice"), o.optString("reason"))
    }
}

/** Album slideshow limits from `features.slideshow`; null on a PC agent that cannot present albums. */
data class SlideshowInfo(val maxImages: Int, val maxImageBytes: Int) {
    companion object {
        fun parse(o: JSONObject?): SlideshowInfo? = o?.takeIf { it.optBoolean("available", false) }
            ?.let { SlideshowInfo(it.optInt("max_images"), it.optInt("max_image_bytes")) }?.takeIf { it.maxImages > 0 && it.maxImageBytes > 0 }
    }
}

/** Parsed PC → client message. Unknown types are kept as [Incoming.Other]. */
sealed class Incoming {
    abstract val inReplyTo: String?

    data class Welcome(val deviceId: String, val pcName: String, val serverVersion: String,
                       override val inReplyTo: String? = null, val voice: PcVoiceInfo = PcVoiceInfo(),
                       val slideshow: SlideshowInfo? = null) : Incoming()
    data class Reply(val speech: String, val data: JSONObject, val silent: Boolean,
                     override val inReplyTo: String?) : Incoming()
    data class CaptureRequest(val purpose: String, val question: String?, val label: String?, val screen: Int?,
                              val speech: String, override val inReplyTo: String?) : Incoming()
    /** [summary] is in the reply language the phone asked for; [summaryHe] is kept for older PC agents. */
    data class ConfirmRequest(val confirmationId: String, val action: String, val risk: String,
                              val summaryHe: String, val expiresAt: Double,
                              override val inReplyTo: String? = null, val summary: String = summaryHe) : Incoming()
    data class Error(val code: String, val messageHe: String, val action: String, val retryable: Boolean,
                     val speech: String, override val inReplyTo: String?, val messageEn: String = "") : Incoming()
    /** One frame of the PC voice: 16-bit little-endian mono PCM. [text] is set on a sentence's first frame. */
    class Speech(override val inReplyTo: String?, val seq: Int, val sentence: Int, val text: String?, val rate: Int,
                 val pcm: ByteArray) : Incoming()
    data class SpeechEnd(override val inReplyTo: String?, val ok: Boolean, val code: String, val chunks: Int,
                         val firstMs: Long?, val totalMs: Long?) : Incoming()
    data class Ack(override val inReplyTo: String?) : Incoming()
    data class Other(val type: String, val raw: JSONObject, override val inReplyTo: String?) : Incoming()

    companion object {
        private fun JSONObject.str(key: String): String? =
            if (has(key) && !isNull(key)) optString(key) else null

        fun parse(o: JSONObject): Incoming {
            val reply = o.str("in_reply_to")?.takeIf { it.isNotEmpty() }
            return when (val type = o.optString("type")) {
                "welcome" -> Welcome(o.optString("device_id"), o.optString("pc_name"), o.optString("server_version"),
                    voice = PcVoiceInfo.parse(o.optJSONObject("features")?.optJSONObject("speech")),
                    slideshow = SlideshowInfo.parse(o.optJSONObject("features")?.optJSONObject("slideshow")))
                "reply" -> Reply(o.optString("speech"), o.optJSONObject("data") ?: JSONObject(),
                    o.optBoolean("silent", false), reply)
                "capture_request" -> CaptureRequest(o.optString("purpose", "identify"), o.str("question"),
                    o.str("label"), if (o.has("screen") && !o.isNull("screen")) o.optInt("screen") else null,
                    o.optString("speech"), reply)
                "confirm_request" -> ConfirmRequest(o.optString("confirmation_id"), o.optString("action"),
                    o.optString("risk"), o.optString("summary_he"), o.optDouble("expires_at", 0.0), reply,
                    o.str("summary") ?: o.optString("summary_he"))
                "error" -> {
                    val e = o.optJSONObject("error") ?: JSONObject()
                    Error(e.optString("code", "UNKNOWN"), e.optString("message_he", "שגיאה"),
                        e.optString("action"), e.optBoolean("retryable", false),
                        o.optString("speech", e.optString("message_he")), reply, e.optString("message_en"))
                }
                "speech" -> if (o.optString("format", "pcm_s16le") != "pcm_s16le") Other(type, o, reply) else
                    Speech(reply, o.optInt("seq"), o.optInt("sentence"), o.str("text"), o.optInt("rate", 24_000),
                        runCatching { java.util.Base64.getDecoder().decode(o.optString("data_b64")) }.getOrDefault(ByteArray(0)))
                "speech_end" -> SpeechEnd(reply, o.optBoolean("ok", false), o.optString("code"), o.optInt("chunks"),
                    if (o.has("first_ms") && !o.isNull("first_ms")) o.optLong("first_ms") else null,
                    if (o.has("total_ms") && !o.isNull("total_ms")) o.optLong("total_ms") else null)
                "ack", "pong" -> Ack(reply)
                else -> Other(type, o, reply)
            }
        }
    }
}
