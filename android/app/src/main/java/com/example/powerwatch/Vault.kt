package com.example.powerwatch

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
    private val prefs = context.getSharedPreferences("secure", Context.MODE_PRIVATE)
    private fun key(): SecretKey = synchronized(keyLock) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("power_watch", null) as? SecretKey)?.let { return@synchronized it }
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("power_watch", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun contains(name: String): Boolean = prefs.contains(name)

    fun put(name: String, value: String, origin: String? = null) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val previous = prefs.getString(name, null)
        val oldOrigin = prefs.getString("sensor_url", null)
        val change = prefs.edit().putString(name, Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP))
        if (origin != null) change.putString("sensor_url", origin)
        if (!change.commit()) {
            // A failed commit still affects SharedPreferences' in-memory map.
            val rollback = prefs.edit().putString(name, previous)
            if (origin != null) rollback.putString("sensor_url", oldOrigin)
            rollback.commit()
            error("Не вдалося записати налаштування")
        }
    }
    fun get(name: String): String {
        val encoded = prefs.getString(name, null) ?: return ""
        return try {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12))) }
            String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
        } catch (_: Exception) { "" }
    }
    fun remove(name: String) { prefs.edit().remove(name).commit() }
}
