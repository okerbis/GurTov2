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
}

/** Parsed PC → client message. Unknown types are kept as [Incoming.Other]. */
sealed class Incoming {
    abstract val inReplyTo: String?

    data class Welcome(val deviceId: String, val pcName: String, val serverVersion: String,
                       override val inReplyTo: String? = null) : Incoming()
    data class Reply(val speech: String, val data: JSONObject, val silent: Boolean,
                     override val inReplyTo: String?) : Incoming()
    data class CaptureRequest(val purpose: String, val question: String?, val label: String?, val screen: Int?,
                              val speech: String, override val inReplyTo: String?) : Incoming()
    data class ConfirmRequest(val confirmationId: String, val action: String, val risk: String,
                              val summaryHe: String, val expiresAt: Double,
                              override val inReplyTo: String? = null) : Incoming()
    data class Error(val code: String, val messageHe: String, val action: String, val retryable: Boolean,
                     val speech: String, override val inReplyTo: String?) : Incoming()
    data class Ack(override val inReplyTo: String?) : Incoming()
    data class Other(val type: String, val raw: JSONObject, override val inReplyTo: String?) : Incoming()

    companion object {
        private fun JSONObject.str(key: String): String? =
            if (has(key) && !isNull(key)) optString(key) else null

        fun parse(o: JSONObject): Incoming {
            val reply = o.str("in_reply_to")?.takeIf { it.isNotEmpty() }
            return when (val type = o.optString("type")) {
                "welcome" -> Welcome(o.optString("device_id"), o.optString("pc_name"), o.optString("server_version"))
                "reply" -> Reply(o.optString("speech"), o.optJSONObject("data") ?: JSONObject(),
                    o.optBoolean("silent", false), reply)
                "capture_request" -> CaptureRequest(o.optString("purpose", "identify"), o.str("question"),
                    o.str("label"), if (o.has("screen") && !o.isNull("screen")) o.optInt("screen") else null,
                    o.optString("speech"), reply)
                "confirm_request" -> ConfirmRequest(o.optString("confirmation_id"), o.optString("action"),
                    o.optString("risk"), o.optString("summary_he"), o.optDouble("expires_at", 0.0), reply)
                "error" -> {
                    val e = o.optJSONObject("error") ?: JSONObject()
                    Error(e.optString("code", "UNKNOWN"), e.optString("message_he", "שגיאה"),
                        e.optString("action"), e.optBoolean("retryable", false),
                        o.optString("speech", e.optString("message_he")), reply)
                }
                "ack", "pong" -> Ack(reply)
                else -> Other(type, o, reply)
            }
        }
    }
}
