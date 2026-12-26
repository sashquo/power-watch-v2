package com.example.powerwatch

import java.net.URI
import java.security.MessageDigest

internal data class SensorConfig(val url: String,val token: String) {
    val keyId: String get() = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(12)
    companion object {
        const val DEFAULT_SERVER="https://power-watch.power-watch-worker.workers.dev"
        fun sameOrigin(previous: String, proposed: String): Boolean {
            fun origin(url: String): Pair<String, Int>? = runCatching {
                val uri = URI(url.trim())
                val host = uri.host ?: return@runCatching null
                if (uri.scheme != "https") null else host.lowercase() to if (uri.port == -1) 443 else uri.port
            }.getOrNull()
            return origin(previous)?.let { it == origin(proposed) } ?: false
        }
        fun checked(server: String,key: String): SensorConfig {
            val raw=server.trim().trimEnd('/')
            val uri=runCatching { URI(raw) }.getOrNull()
            require(uri!=null&&uri.scheme=="https"&&!uri.host.isNullOrBlank()&&uri.userInfo==null&&uri.query==null&&uri.fragment==null&&(uri.path.isNullOrBlank()||uri.path=="/")) { "Введіть HTTPS адресу сервера без додаткового шляху. Найпростіше — імпортувати файл налаштувань." }
            val token=key.trim().removePrefix("Bearer ").trim()
            require(token.matches(Regex("[a-fA-F0-9]{64}"))) { "Потрібен весь DEVICE_TOKEN: 64 символи. Імпортуйте SENSOR_PRIVATE.txt, щоб уникнути помилки копіювання." }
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
