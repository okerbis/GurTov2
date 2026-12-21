package com.jarvis.glasses.protocol

import org.json.JSONObject

/**
 * Contents of the pairing QR code shown by the PC (`jarvis pair`).
 * Format v1: {"v":1,"h":[hosts],"p":port,"fp":sha256-hex,"c":one-time-code,"n":pc-name}.
 * The code is single use and expires after a few minutes; the fingerprint pins the PC's TLS certificate.
 */
data class PairingPayload(
    val hosts: List<String>,
    val port: Int,
    val fingerprint: String,
    val code: String,
    val pcName: String,
) {
    companion object {
        private val HEX64 = Regex("^[0-9a-f]{64}$")
        private val HOST = Regex("^[A-Za-z0-9.:\\-\\[\\]]{1,253}$")

        fun parse(raw: String): PairingPayload {
            val o = try { JSONObject(raw.trim()) } catch (e: Exception) {
                throw IllegalArgumentException("הקוד שנסרק אינו קוד צימוד של ג'רוויס")
            }
            require(o.optInt("v", 0) == 1) { "גרסת קוד צימוד לא נתמכת. עדכן את האפליקציה או את תוכנת המחשב." }
            val arr = o.optJSONArray("h") ?: throw IllegalArgumentException("חסרות כתובות מחשב בקוד הצימוד")
            val hosts = (0 until arr.length()).map { arr.getString(it).trim() }.filter { it.isNotEmpty() }
            require(hosts.isNotEmpty() && hosts.all { HOST.matches(it) }) { "כתובות המחשב בקוד הצימוד אינן תקינות" }
            val port = o.optInt("p", -1)
            require(port in 1..65535) { "פורט לא תקין בקוד הצימוד" }
            val fp = o.optString("fp").lowercase().replace(":", "")
            require(HEX64.matches(fp)) { "טביעת האצבע של המחשב חסרה או אינה תקינה" }
            val code = o.optString("c").trim()
            require(code.length in 6..32) { "קוד הצימוד חסר" }
            return PairingPayload(hosts, port, fp, code, o.optString("n", "PC").take(60))
        }
    }
}

/** Saved after a successful pairing. The token itself is stored encrypted, separately. */
data class Endpoint(
    val hosts: List<String>,
    val port: Int,
    val fingerprint: String,
    val pcName: String,
    val deviceId: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("hosts", org.json.JSONArray(hosts)).put("port", port).put("fp", fingerprint)
        .put("pc_name", pcName).put("device_id", deviceId)

    fun wsUrl(host: String) = "wss://${bracket(host)}:$port/ws"
    fun httpsUrl(host: String, path: String) = "https://${bracket(host)}:$port$path"

    companion object {
        fun bracket(host: String) = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host

        fun fromJson(o: JSONObject): Endpoint {
            val arr = o.getJSONArray("hosts")
            return Endpoint((0 until arr.length()).map { arr.getString(it) }, o.getInt("port"), o.getString("fp"),
                o.optString("pc_name", "PC"), o.optString("device_id"))
        }
    }
}
