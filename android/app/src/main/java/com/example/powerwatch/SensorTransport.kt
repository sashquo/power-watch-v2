package com.example.powerwatch

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

internal data class SensorReply(val status: Int,val accepted: Int?,val error: String?)
internal object SensorTransport {
    fun post(server: String,token: String,body: String): SensorReply {
        val conn=URL(server.trimEnd('/')+"/v1/events").openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects=false
            conn.requestMethod="POST";conn.connectTimeout=8000;conn.readTimeout=8000;conn.doOutput=true
            conn.setRequestProperty("Authorization","Bearer $token")
            conn.setRequestProperty("Content-Type","application/json; charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status=conn.responseCode
            val stream=if(status in 200..299)conn.inputStream else conn.errorStream
            val bytes=stream?.use { input -> val result=java.io.ByteArrayOutputStream();val buf=ByteArray(1024);while(result.size()<4096) { val n=input.read(buf,0,minOf(buf.size,4096-result.size()));if(n<0)break;result.write(buf,0,n) };result.toByteArray() }
            val json=runCatching { JSONObject(bytes?.toString(Charsets.UTF_8)?: "") }.getOrNull()
            return SensorReply(status,json?.takeIf { it.has("accepted") }?.optInt("accepted",-1),json?.optString("error"))
        } finally { conn.disconnect() }
    }
    // A deliberately empty batch validates the credential without creating sensor observations.
    fun probe(config: SensorConfig): String {
        val result=post(config.url,config.token,"{\"events\":[]}")
        return if(result.status==422&&result.error=="invalid_events")"З’єднання працює, ключ Sensor прийнято. Тестових подій не створено." else httpMessage(result.status)
    }
    fun httpMessage(status: Int): String = when(status) {
        401 -> "HTTP 401: сервер не прийняв збережений ключ Sensor. Імпортуйте SENSOR_PRIVATE.txt і перевірте ідентифікатор ключа."
        429 -> "HTTP 429: забагато спроб; зачекайте хвилину перед перевіркою."
        422 -> "HTTP 422: сервер відхилив формат подій; черга збережена."
        in 300..399 -> "HTTP $status: сервер перенаправляє запит; потрібна пряма HTTPS адреса Worker."
        else -> "HTTP $status: надсилання не підтверджено; черга збережена."
    }
    fun failureMessage(error: Exception): String = when(error) {
        is java.net.UnknownHostException -> "UnknownHost: не вдалося знайти сервер. Імпортуйте точну URL-адресу; перевірте інтернет та DNS на телефоні."
        is javax.net.ssl.SSLException -> "TLS/SSL: телефон не підтвердив захищене з’єднання. Перевірте автоматичні дату й час та сертифікати системи."
        is java.net.SocketTimeoutException -> "Timeout: сервер не відповів вчасно. Черга збережена для повтору."
        else -> "Помилка надсилання: ${error.javaClass.simpleName}. Черга збережена."
    }
}
