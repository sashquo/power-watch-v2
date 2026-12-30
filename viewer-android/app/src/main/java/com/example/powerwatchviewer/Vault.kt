package com.example.powerwatchviewer

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-GCM key is non-exportable and backed by Android Keystore. */
class Vault(context: Context) {
    companion object { private val keyLock=Any() }
    private val contextPrefs = context.getSharedPreferences("viewer", Context.MODE_PRIVATE)
    private val prefs = context.getSharedPreferences("secure", Context.MODE_PRIVATE)
    private fun key(): SecretKey = synchronized(keyLock) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("power_watch", null) as? SecretKey)?.let { return@synchronized it }
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("power_watch", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun put(name: String, value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        check(prefs.edit().putString(name, Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)).commit())
    }
    private fun decrypt(encoded: String): String {
        return try {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12))) }
            String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
        } catch (_: Exception) { "" }
    }
    fun get(name: String): String = if (name == "session") session()?.token.orEmpty()
        else prefs.getString(name, null)?.let(::decrypt).orEmpty()

    // Live polling checks the current binding several times per sample. Reuse the
    // decrypted record only while its encrypted preference is unchanged.
    private var lastEncrypted: String? = null
    private var lastSession: ViewerSession? = null
    private var legacyServer: String? = null
    private var legacyExpiry: String? = null

    @Synchronized internal fun session(): ViewerSession? {
        val encoded = prefs.getString("session", null)
        val origin = contextPrefs.getString("server", null)
        val expires = contextPrefs.getString("expires", null)
        if (encoded == lastEncrypted && origin == legacyServer && expires == legacyExpiry) return lastSession
        val raw = encoded?.let(::decrypt).orEmpty()
        val value = ViewerSession.decode(raw, origin, expires)
        // Retry failed keystore reads. Include old preferences until the next pairing.
        lastEncrypted = encoded.takeIf { value != null }
        legacyServer = origin
        legacyExpiry = expires
        lastSession = value
        return value
    }

    internal fun saveSession(value: ViewerSession) = put("session", value.encode())
    fun remove(name: String) { check(prefs.edit().remove(name).commit()) }
}

/** Origin and expiry are part of the same encrypted record as the bearer.
 * The unique token identifies the pairing generation. Never render this record in logs. */
internal class ViewerSession(val origin: String, val token: String, val expires: String?, val revoked: Boolean = false) {
    fun valid(now: java.time.Instant = java.time.Instant.now()): Boolean =
        !revoked && (expires == null || runCatching { java.time.Instant.parse(expires) > now }.getOrDefault(false))

    fun matches(server: String, credential: String) = origin == server && token == credential
    fun encode(): String = org.json.JSONObject().put("origin", origin).put("token", token)
        .put("expires", expires ?: "").put("revoked", revoked).toString()

    companion object {
        fun decode(raw: String, legacyOrigin: String?, legacyExpires: String?): ViewerSession? {
            if (raw.isBlank()) return null
            if (!raw.startsWith("{")) {
                // Only pre-upgrade records have a plain token. Never fall back to a default server.
                if (legacyOrigin == null || !validServer(legacyOrigin)) return null
                return ViewerSession(legacyOrigin, raw, legacyExpires)
            }
            return runCatching {
                val json = org.json.JSONObject(raw)
                val origin = json.getString("origin")
                val token = json.getString("token")
                require(validServer(origin) && token.isNotBlank())
                ViewerSession(origin, token, json.getString("expires"), json.getBoolean("revoked"))
            }.getOrNull()
        }
    }
}
