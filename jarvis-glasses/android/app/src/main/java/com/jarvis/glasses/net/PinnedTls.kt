package com.jarvis.glasses.net

import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Trusts exactly one certificate: the PC's self-signed certificate whose SHA-256 (DER) fingerprint
 * was delivered out of band in the pairing QR code. No CA, no hostname, no user override.
 */
class PinnedTrustManager(fingerprintHex: String) : X509TrustManager {
    private val expected = fingerprintHex.lowercase().replace(":", "")

    init {
        require(expected.length == 64 && expected.all { it in "0123456789abcdef" }) { "Invalid fingerprint" }
    }

    fun matches(cert: X509Certificate): Boolean =
        MessageDigest.isEqual(sha256Hex(cert.encoded).toByteArray(), expected.toByteArray())

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("Empty certificate chain")
        if (!matches(leaf)) throw CertificateException("PC certificate fingerprint mismatch")
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("Client certificates are not accepted")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    companion object {
        fun sha256Hex(data: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    }
}

object PinnedHttp {
    fun client(fingerprintHex: String, base: OkHttpClient? = null): OkHttpClient {
        val tm = PinnedTrustManager(fingerprintHex)
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), SecureRandom()) }
        return (base?.newBuilder() ?: OkHttpClient.Builder())
            .sslSocketFactory(ctx.socketFactory, tm)
            // The certificate is pinned by fingerprint, so the host name (often a LAN IP) is not what
            // establishes trust. Re-check the pin here as defence in depth.
            .hostnameVerifier { _, session ->
                val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()
                leaf != null && tm.matches(leaf)
            }
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
