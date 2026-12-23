package com.jarvis.glasses.net

import com.jarvis.glasses.protocol.Endpoint
import com.jarvis.glasses.protocol.PairingPayload
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

class PairingException(message: String) : Exception(message)

/** Exchanges the one-time pairing code for a device token over the pinned TLS channel. Blocking. */
class PairingClient(private val clientFactory: (String) -> OkHttpClient = { PinnedHttp.client(it) }) {
    data class Result(val endpoint: Endpoint, val token: String)

    fun pair(payload: PairingPayload, deviceName: String, model: String): Result {
        val client = clientFactory(payload.fingerprint)
        val body = JSONObject().put("code", payload.code).put("device_name", deviceName.take(60)).put("model", model)
            .toString().toRequestBody("application/json".toMediaType())
        val errors = mutableListOf<String>()
        for (host in payload.hosts) {
            val tmp = Endpoint(payload.hosts, payload.port, payload.fingerprint, payload.pcName, "")
            val req = Request.Builder().url(tmp.httpsUrl(host, "/api/pair")).post(body).build()
            try {
                client.newCall(req).execute().use { resp ->
                    val json = runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrDefault(JSONObject())
                    if (resp.isSuccessful) {
                        val token = json.optString("token")
                        if (token.length < 20) throw PairingException("תשובה לא תקינה מהמחשב")
                        val ordered = listOf(host) + payload.hosts.filter { it != host }
                        return Result(Endpoint(ordered, payload.port, payload.fingerprint,
                            json.optString("pc_name", payload.pcName), json.optString("device_id")), token)
                    }
                    val err = json.optJSONObject("error")
                    // A rejected code is final: trying other hosts would only burn attempts.
                    throw PairingException(err?.optString("message_he")?.ifEmpty { null }
                        ?: "המחשב דחה את קוד הצימוד (${resp.code}). צור קוד חדש במחשב.")
                }
            } catch (e: PairingException) {
                throw e
            } catch (e: javax.net.ssl.SSLException) {
                errors += "$host: אישור אבטחה לא תואם"
            } catch (e: java.io.IOException) {
                errors += "$host: ${e.javaClass.simpleName}"
            }
        }
        throw PairingException("לא הצלחתי להגיע למחשב (${errors.joinToString("; ")}). " +
            "ודא שהטלפון והמחשב באותה רשת או ש-Tailscale מחובר, ושחומת האש מאפשרת את הפורט ${payload.port}.")
    }
}
