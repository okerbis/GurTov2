package com.jarvis.glasses.net

import com.jarvis.glasses.protocol.Endpoint
import com.jarvis.glasses.protocol.Incoming
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

enum class LinkState { IDLE, CONNECTING, CONNECTED, WAITING_RETRY, AUTH_FAILED, REPLACED, STOPPED }

/**
 * Auto-reconnecting WebSocket link to the PC.
 *
 * * TLS is pinned to the PC certificate (see [PinnedHttp]); the bearer token authenticates the phone.
 * * Every message carries an `id`. Messages wait in the outbox until a reply with a matching
 *   `in_reply_to` arrives, and are resent after a reconnect. The PC de-duplicates by id, so a resent
 *   command is never executed twice.
 * * Hosts from the pairing code (LAN addresses, Tailscale address) are tried in rotation.
 * * Stops retrying on HTTP 401 (token revoked) and when another connection for this device replaced it.
 */
class JarvisConnection(
    private val endpoint: Endpoint,
    private val token: String,
    private val listener: Listener,
    private val clientFactory: (String) -> OkHttpClient = { PinnedHttp.client(it) },
    private val backoff: Backoff = Backoff(),
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor(),
) {
    interface Listener {
        fun onState(state: LinkState, detail: String) {}
        fun onMessage(message: Incoming) {}
    }

    private val lock = Any()
    private val client by lazy { clientFactory(endpoint.fingerprint) }
    private var ws: WebSocket? = null
    private var retry: ScheduledFuture<*>? = null
    private var hostIndex = 0
    private val outbox = LinkedHashMap<String, String>()
    private var outboxBytes = 0L

    @Volatile var state: LinkState = LinkState.IDLE
        private set
    @Volatile var activeHost: String? = null
        private set

    val pendingCount: Int get() = synchronized(lock) { outbox.size }

    fun start() = synchronized(lock) {
        if (state == LinkState.STOPPED) return@synchronized
        if (state == LinkState.IDLE || state == LinkState.WAITING_RETRY || state == LinkState.REPLACED) connectLocked()
    }

    /** Network came back or the user tapped "reconnect": try now instead of waiting for the backoff. */
    fun kick() = synchronized(lock) {
        if (state == LinkState.WAITING_RETRY || state == LinkState.IDLE || state == LinkState.REPLACED) {
            retry?.cancel(false)
            backoff.reset()
            connectLocked()
        }
    }

    fun stop() = synchronized(lock) {
        setState(LinkState.STOPPED, "")
        retry?.cancel(false)
        ws?.close(1000, "client stop")
        ws = null
        scheduler.shutdownNow()
    }

    /** Queue a message; it is (re)sent until the PC replies to its id. */
    fun send(msg: JSONObject, expectReply: Boolean = true): String {
        val id = msg.optString("id").ifEmpty { com.jarvis.glasses.protocol.Messages.newId().also { msg.put("id", it) } }
        val text = msg.toString()
        // OkHttp closes a WebSocket whose send queue exceeds 16 MiB; a message that large would loop
        // forever between "closed" and "resent from the outbox". Refuse it up front.
        require(text.length <= MAX_MESSAGE_CHARS) { "ההודעה גדולה מדי לשליחה (${text.length / 1_048_576}MB)" }
        synchronized(lock) {
            if (expectReply) {
                outbox[id] = text
                outboxBytes += text.length
                trimOutboxLocked()
            }
            if (state == LinkState.CONNECTED) ws?.send(text)
        }
        return id
    }

    /** Explicit external questions are never queued or retried after a disconnect. */
    fun sendOnce(msg: JSONObject): String? = synchronized(lock) {
        val id = msg.optString("id").ifEmpty { com.jarvis.glasses.protocol.Messages.newId().also { msg.put("id", it) } }
        val text = msg.toString()
        if (state == LinkState.CONNECTED && text.length <= MAX_MESSAGE_CHARS && ws?.send(text) == true) id else null
    }

    /** Drop the current socket as if the network failed (used by tests and the "reconnect" button). */
    fun dropConnection() = synchronized(lock) { ws?.cancel() }

    private fun trimOutboxLocked() {
        while (outbox.size > 100 || outboxBytes > MAX_OUTBOX_CHARS) {
            val first = outbox.entries.first()
            outboxBytes -= first.value.length
            outbox.remove(first.key)
        }
    }

    private fun setState(s: LinkState, detail: String) {
        state = s
        listener.onState(s, detail)
    }

    private fun connectLocked() {
        val host = endpoint.hosts[hostIndex % endpoint.hosts.size]
        setState(LinkState.CONNECTING, host)
        val request = Request.Builder().url(endpoint.wsUrl(host)).header("Authorization", "Bearer $token").build()
        lateinit var socket: WebSocket
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                synchronized(lock) {
                    if (ws !== webSocket) return
                    backoff.reset()
                    activeHost = host
                    setState(LinkState.CONNECTED, host)
                    for (text in outbox.values) webSocket.send(text)
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val parsed = try { Incoming.parse(JSONObject(text)) } catch (e: Exception) { return }
                synchronized(lock) {
                    if (ws !== webSocket) return
                    parsed.inReplyTo?.let { id -> outbox.remove(id)?.let { outboxBytes -= it.length } }
                }
                listener.onMessage(parsed)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                closed(webSocket, code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = closed(webSocket, code, reason)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                synchronized(lock) {
                    if (ws !== webSocket) return
                    ws = null
                    if (response?.code == 401) {
                        setState(LinkState.AUTH_FAILED, "המחשב דחה את ההרשאה של הטלפון. יש לצמד מחדש.")
                        return
                    }
                    hostIndex++
                    scheduleRetryLocked(describe(t))
                }
            }
        })
        ws = socket
    }

    private fun closed(webSocket: WebSocket, code: Int, reason: String) {
        synchronized(lock) {
            if (ws !== webSocket) return
            ws = null
            when (code) {
                4000 -> setState(LinkState.REPLACED, "חיבור אחר של הטלפון הזה החליף את החיבור.")
                else -> scheduleRetryLocked(if (code == 1012) "המחשב הופעל מחדש" else "החיבור נסגר ($code)")
            }
        }
    }

    private fun scheduleRetryLocked(why: String) {
        if (state == LinkState.STOPPED || scheduler.isShutdown) return
        val delay = backoff.next()
        setState(LinkState.WAITING_RETRY, "$why. מנסה שוב בעוד ${(delay + 999) / 1000} שניות.")
        retry = scheduler.schedule({ synchronized(lock) { if (state == LinkState.WAITING_RETRY) connectLocked() } },
            delay, TimeUnit.MILLISECONDS)
    }

    companion object {
        const val MAX_MESSAGE_CHARS = 12 * 1024 * 1024
        const val MAX_OUTBOX_CHARS = 14L * 1024 * 1024
    }

    private fun describe(t: Throwable): String = when {
        t is javax.net.ssl.SSLPeerUnverifiedException || t is javax.net.ssl.SSLHandshakeException ->
            "אישור האבטחה של המחשב לא תואם לצימוד (ייתכן שהתוכנה הותקנה מחדש). יש לצמד מחדש"
        t is java.net.ConnectException -> "המחשב לא זמין. ודא שג'רוויס פועל במחשב ושהטלפון באותה רשת"
        t is java.net.SocketTimeoutException -> "המחשב לא עונה"
        t is java.net.UnknownHostException -> "אין חיבור לרשת"
        else -> "החיבור נכשל (${t.javaClass.simpleName})"
    }
}
