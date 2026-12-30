package com.example.powerwatch

import java.net.URI
import java.security.MessageDigest

internal data class SensorConfig(val url: String,val token: String) {
    override fun toString() = "SensorConfig(redacted)"
    val origin: String get() = requireNotNull(originOf(url))
    val keyId: String get() = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(12)
    companion object {
        const val DEFAULT_SERVER="https://power-watch.power-watch-worker.workers.dev"
        fun originOf(server: String): String? = runCatching {
            val uri = URI(server.trim().trimEnd('/'))
            val host = uri.host?.lowercase() ?: return@runCatching null
            if (uri.scheme != "https" || uri.rawUserInfo != null || uri.rawQuery != null ||
                uri.rawFragment != null || !uri.rawPath.isNullOrEmpty() || uri.port !in -1..65535 ||
                uri.port == 0 || uri.rawAuthority.endsWith(':')) return@runCatching null
            "https://$host:${if (uri.port == -1) 443 else uri.port}"
        }.getOrNull()

        fun sameOrigin(previous: String, proposed: String): Boolean =
            originOf(previous)?.let { it == originOf(proposed) } ?: false

        fun checked(server: String,key: String): SensorConfig {
            val raw=server.trim().trimEnd('/')
            require(originOf(raw) != null) { "Введи HTTPS-адресу сервера без шляху та параметрів." }
            val token=key.trim().removePrefix("Bearer ").trim()
            require(token.matches(Regex("[a-fA-F0-9]{64}"))) { "Введи всі 64 символи ключа або імпортуй SENSOR_PRIVATE.txt." }
            return SensorConfig(raw,token)
        }
        fun fromFile(text: String): SensorConfig {
            require(text.toByteArray(Charsets.UTF_8).size<=8192) { "Файл налаштувань завеликий" }
            val lines=text.removePrefix("\uFEFF").lines().map { it.trim() }
            val url=lines.firstOrNull { it.startsWith("Server URL:") }?.substringAfter("Server URL:")?:error("У файлі немає Server URL")
            val index=lines.indexOf("DEVICE_TOKEN:")
            require(index>=0&&index+1<lines.size) { "Оберіть SENSOR_PRIVATE.txt для Sensor, а не код Viewer" }
            return checked(url,lines[index+1])
        }
    }
}
