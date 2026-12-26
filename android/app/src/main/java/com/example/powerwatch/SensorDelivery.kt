package com.example.powerwatch

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import kotlin.random.Random

internal enum class DeliveryOutcome {
    EMPTY, SENT, DEFERRED, OFFLINE, FAILED
}

internal data class DeliveryResult(
    val outcome: DeliveryOutcome,
    val acknowledgedIds: Set<String>,
    val morePending: Boolean,
    val message: String? = null,
    val retryAtElapsed: Long? = null
)

/**
 * Only this component removes acknowledged events. A repeated attempt reuses the exact
 * SQLite payload and original event IDs, so losing an HTTP response is safe to retry.
 */
internal class SensorDelivery(
    context: Context,
    private val outbox: Outbox,
    private val canContinue: () -> Boolean = { true },
    private val readNetwork: () -> SensorNetworkSnapshot = SensorNetwork(context)::snapshot,
    private val post: (SensorConfig, String) -> SensorReply = { config, payload ->
        SensorTransport.post(config.url, config.token, payload)
    }
) {
    private val context = context.applicationContext
    private val preferences = Settings.prefs(this.context)
    private var failures = 0
    private var nextRetryElapsed = 0L
    private var serverRetryElapsed = 0L
    private var storedServerRetryUntil = 0L

    // Serializes delivery across overlapping service instances during a stop/start.
    fun flush(force: Boolean = false): DeliveryResult = synchronized(deliveryLock) {
        val acknowledged = linkedSetOf<String>()
        var waiting = false
        fun result(outcome: DeliveryOutcome, message: String? = null, retry: Long? = null) =
            DeliveryResult(outcome, acknowledged, waiting, message, retry)

        try {
            if (!canContinue()) return@synchronized result(DeliveryOutcome.EMPTY)
            waiting = outbox.hasPending()
            if (!waiting) return@synchronized result(DeliveryOutcome.EMPTY)
            val elapsed = SystemClock.elapsedRealtime()
            val serverRetryUntil = preferences.getLong(SERVER_RETRY_UNTIL, 0L)
            if (serverRetryUntil != storedServerRetryUntil) {
                val remaining = (serverRetryUntil - System.currentTimeMillis()).coerceIn(0L, MAX_SERVER_RETRY_MILLIS)
                serverRetryElapsed = elapsed + remaining
                storedServerRetryUntil = serverRetryUntil
            }
            val retry = maxOf(serverRetryElapsed, if (force) 0L else nextRetryElapsed)
            if (elapsed < retry) {
                return@synchronized result(
                    DeliveryOutcome.DEFERRED,
                    "Відправка відкладена. Записи залишаються в черзі.",
                    retry
                )
            }
            val network = readNetwork()
            if (!network.canTryDelivery) {
                val message = "Немає мережі. Записи залишаються в черзі."
                record("offline", message)
                return@synchronized result(DeliveryOutcome.OFFLINE, message)
            }

            val config = Settings.connection(context)
            if (config == null) {
                val message = "Потрібно налаштувати підключення до сервера. Записи залишаються в черзі."
                record("configuration", message)
                return@synchronized result(DeliveryOutcome.FAILED, message)
            }

            repeat(MAX_BATCHES_PER_DRAIN) { batchIndex ->
                if (!canContinue() || Settings.connection(context) != config) {
                    return@synchronized result(DeliveryOutcome.DEFERRED, "Записи залишаються в черзі.")
                }
                val batch = outbox.read(BATCH_SIZE)
                waiting = batch.isNotEmpty()
                if (!waiting) return@synchronized result(
                    if (acknowledged.isEmpty()) DeliveryOutcome.EMPTY else DeliveryOutcome.SENT
                )
                val events = JSONArray()
                for (item in batch) events.put(JSONObject(item.payload))
                val payload = JSONObject().put("events", events).toString()
                preferences.edit().putString("last_attempt", Instant.now().toString()).apply()
                val response = post(config, payload)
                if (response.status !in 200..299 || response.accepted != batch.size) {
                    val message = if (response.status in 200..299) {
                        "Сервер не підтвердив весь пакет. Записи залишаються в черзі."
                    } else {
                        SensorTransport.httpMessage(response.status)
                    }
                    val retryAt = backoff(response)
                    record("http", message, response.status)
                    return@synchronized result(DeliveryOutcome.FAILED, message, retryAt)
                }
                outbox.remove(batch)
                acknowledged.addAll(batch.map { event -> event.id })
                failures = 0
                nextRetryElapsed = 0L
                serverRetryElapsed = 0L
                storedServerRetryUntil = 0L
                val message = "Сервер підтвердив записи: ${acknowledged.size}."
                record("sent", message, response.status, Instant.now().toString())
                waiting = outbox.hasPending()
                if (!waiting || batchIndex == MAX_BATCHES_PER_DRAIN - 1) {
                    return@synchronized result(DeliveryOutcome.SENT, message)
                }
            }
            result(DeliveryOutcome.SENT)
        } catch (error: Exception) {
            val message = SensorTransport.failureMessage(error)
            record("error", message)
            result(DeliveryOutcome.FAILED, message, backoff(null))
        }
    }

    private fun record(code: String, message: String, status: Int? = null, sentAt: String? = null) {
        val edit = preferences.edit()
            .putString("report", message)
            .putString("last_delivery_code", code)
        if (status == null) edit.remove("last_http_status") else edit.putInt("last_http_status", status)
        if (sentAt != null) edit.putString("last_sent", sentAt).remove(SERVER_RETRY_UNTIL)
        edit.apply()
    }

    private fun backoff(reply: SensorReply?): Long {
        val elapsed = SystemClock.elapsedRealtime()
        failures = (failures + 1).coerceAtMost(6)
        val delay = minOf(900_000L, 15_000L * (1L shl (failures - 1))) + Random.nextLong(0L, 5_001L)
        nextRetryElapsed = elapsed + delay
        if (reply != null && (reply.status == 429 || reply.status == 503 && reply.retryAfterMillis != null)) {
            val serverDelay = (reply.retryAfterMillis ?: 60_000L).coerceIn(1_000L, MAX_SERVER_RETRY_MILLIS)
            serverRetryElapsed = elapsed + serverDelay
            storedServerRetryUntil = System.currentTimeMillis() + serverDelay
            preferences.edit().putLong(SERVER_RETRY_UNTIL, storedServerRetryUntil).apply()
        }
        return maxOf(nextRetryElapsed, serverRetryElapsed)
    }

    private companion object {
        const val BATCH_SIZE = 50
        const val MAX_BATCHES_PER_DRAIN = 4
        const val SERVER_RETRY_UNTIL = "server_retry_until"
        const val MAX_SERVER_RETRY_MILLIS = 86_400_000L
        val deliveryLock = Any()
    }
}
