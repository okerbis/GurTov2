package com.jarvis.glasses.store

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.jarvis.glasses.protocol.Endpoint
import org.json.JSONObject
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Settings and secrets on the phone. Secrets (device token, glasses owner ID) are encrypted with an
 * AES-GCM key that never leaves the Android Keystore. Backups are disabled in the manifest.
 */
class SecureStore(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    var endpoint: Endpoint?
        get() = prefs.getString("endpoint", null)?.let { runCatching { Endpoint.fromJson(JSONObject(it)) }.getOrNull() }
        set(v) { prefs.edit().putString("endpoint", v?.toJson()?.toString()).apply() }

    var token: String?
        get() = getSecret("token")
        set(v) = putSecret("token", v)

    var lensMooOwnerId: String?
        get() = getSecret("lensmoo_owner")
        set(v) = putSecret("lensmoo_owner", v)

    var wakeWords: List<String>
        get() = prefs.getString("wake_words", null)?.split('|')?.filter { it.isNotBlank() } ?: listOf("ג'רוויס", "jarvis")
        set(v) { prefs.edit().putString("wake_words", v.joinToString("|")).apply() }

    var preferOfflineSpeech: Boolean
        get() = prefs.getBoolean("prefer_offline_speech", false)
        set(v) { prefs.edit().putBoolean("prefer_offline_speech", v).apply() }

    var lastGlassesAddress: String?
        get() = prefs.getString("glasses_address", null)
        set(v) { prefs.edit().putString("glasses_address", v).apply() }

    fun forgetPairing() {
        prefs.edit().remove("endpoint").remove("secret_token").apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return gen.generateKey()
    }

    private fun putSecret(name: String, value: String?) {
        if (value == null) { prefs.edit().remove("secret_$name").apply(); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val blob = cipher.iv + cipher.doFinal(value.toByteArray())
        prefs.edit().putString("secret_$name", Base64.getEncoder().encodeToString(blob)).apply()
    }

    private fun getSecret(name: String): String? {
        val blob = prefs.getString("secret_$name", null)?.let { Base64.getDecoder().decode(it) } ?: return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, 12))
            String(cipher.doFinal(blob, 12, blob.size - 12))
        }.getOrNull()
    }

    companion object { private const val ALIAS = "jarvis_secrets_v1" }
}
