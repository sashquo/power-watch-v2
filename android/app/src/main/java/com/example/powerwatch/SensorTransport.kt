package com.example.powerwatch

import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLException

internal data class SensorReply(
    val status: Int,
    val accepted: Int?,
    val error: String?,
    val retryAfterMillis: Long? = null
)

internal object SensorTransport {
    fun post(server: String, token: String, body: String): SensorReply {
        val url = URL(server.trimEnd('/') + "/v1/events")
        require(url.protocol == "https") { "Потрібне HTTPS з’єднання" }
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.requestMethod = "POST"
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            val payload = body.toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { it.write(payload) }

            val status = connection.responseCode
            val retryAfter = retryAfterMillis(connection.getHeaderField("Retry-After"), System.currentTimeMillis())
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val json = stream?.use {
                val buffer = ByteArray(4097)
                var length = 0
                while (length < buffer.size) {
                    val received = it.read(buffer, length, buffer.size - length)
                    if (received < 0) break
                    length += received
                }
                if (length == buffer.size) null
                else runCatching { JSONObject(String(buffer, 0, length, Charsets.UTF_8)) }.getOrNull()
            }
            // The ingest response promises a JSON integer, not a numeric-looking string.
            val accepted = when (val value = json?.opt("accepted")) {
                is Int -> value
                is Long -> value.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
                else -> null
            }
            return SensorReply(status, accepted, (json?.opt("error") as? String), retryAfter)
        } finally {
            connection.disconnect()
        }
    }

    // An empty batch validates the credential without creating sensor observations.
    fun probe(config: SensorConfig): String {
        val result = post(config.url, config.token, "{\"events\":[]}")
        return if (result.status == 422 && result.error == "invalid_events") {
            "З’єднання працює, ключ Sensor прийнято. Тестових подій не створено."
        } else httpMessage(result.status)
    }

    fun httpMessage(status: Int): String = when (status) {
        401, 403 -> "HTTP $status: сервер не прийняв ключ Sensor. Перевірте налаштування підключення."
        429 -> "HTTP 429: сервер обмежив частоту. Черга збережена до наступної спроби."
        422 -> "HTTP 422: сервер відхилив пакет. Перший пакет лишився в черзі. Перевірте дату й час телефона."
        in 300..399 -> "HTTP $status: сервер перенаправляє запит. Потрібна пряма HTTPS-адреса Worker."
        else -> "HTTP $status: сервер не підтвердив надсилання. Черга збережена."
    }

    fun failureMessage(error: Exception): String = when (error) {
        is UnknownHostException -> "UnknownHost: сервер не знайдено через DNS. Перевірте адресу й доступ до інтернету."
        is SSLException -> "TLS: телефон не підтвердив захищене з’єднання. Перевірте автоматичні дату й час."
        is SocketTimeoutException -> "Timeout: сервер не відповів вчасно. Черга збережена."
        is NoRouteToHostException, is ConnectException -> "Сервер недоступний через поточну мережу. Черга збережена."
        is IOException -> "З’єднання із сервером перервалося. Черга збережена."
        else -> "Не вдалося надіслати записи. Черга збережена."
    }
}

private const val MAX_RETRY_AFTER_MILLIS = 24L * 60 * 60 * 1000

internal fun retryAfterMillis(value: String?, nowMillis: Long): Long? {
    val header = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val seconds = header.toLongOrNull()
    if (seconds != null) return if (seconds < 0) null else minOf(seconds, MAX_RETRY_AFTER_MILLIS / 1000) * 1000
    return runCatching {
        val target = ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        (target - nowMillis).coerceIn(0L, MAX_RETRY_AFTER_MILLIS)
    }.getOrNull()
}
