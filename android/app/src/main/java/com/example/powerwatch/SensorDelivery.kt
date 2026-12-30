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
    val retryAtElapsed: Long? = null,
    val rejectedIds: Set<String> = emptySet()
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
    private var retryOrigin: String? = null
    private val serverRetryKey get() = "server_retry_until_${checkNotNull(retryOrigin)}"
    private var failures = 0
    private var nextRetryElapsed = 0L
    private var serverRetryElapsed = 0L
    private var storedServerRetryUntil = 0L

    // Serializes delivery across overlapping service instances during a stop/start.
    fun flush(force: Boolean = false): DeliveryResult = synchronized(deliveryLock) {
        val acknowledged = linkedSetOf<String>()
        val rejected = linkedSetOf<String>()
        var waiting = false
        fun result(outcome: DeliveryOutcome, message: String? = null, retry: Long? = null) =
            DeliveryResult(outcome, acknowledged, waiting, message, retry, rejected)

        try {
            val role = Settings.gridSensingState(context)
            if (!canContinue() || !role.first) return@synchronized result(DeliveryOutcome.EMPTY)
            waiting = outbox.hasPending()
            if (!waiting) return@synchronized result(DeliveryOutcome.EMPTY)
            val config = Settings.connection(context)
            if (config == null) {
                val message = "Налаштуй підключення до сервера. Записи залишаються в черзі."
                record("configuration", message)
                return@synchronized result(DeliveryOutcome.FAILED, message)
            }
            val origin = config.origin
            if (retryOrigin != origin) {
                retryOrigin = origin
                failures = 0
                nextRetryElapsed = 0
                serverRetryElapsed = 0
                storedServerRetryUntil = 0
            }
            outbox.bindUnassigned(origin)
            if (!outbox.hasPending(origin)) {
                val message = "У черзі залишилися записи іншого сервера."
                record("configuration", message)
                return@synchronized result(DeliveryOutcome.DEFERRED, message)
            }
            val elapsed = SystemClock.elapsedRealtime()
            val serverRetryUntil = preferences.getLong(serverRetryKey, preferences.getLong("server_retry_until", 0L))
            if (serverRetryUntil != storedServerRetryUntil) {
                val remaining = (serverRetryUntil - System.currentTimeMillis()).coerceIn(0L, MAX_SERVER_RETRY_MILLIS)
                serverRetryElapsed = elapsed + remaining
                storedServerRetryUntil = serverRetryUntil
            }
            val retry = maxOf(serverRetryElapsed, if (force) 0L else nextRetryElapsed)
            if (elapsed < retry) {
                return@synchronized result(
                    DeliveryOutcome.DEFERRED,
                    "Надсилання відкладено. Записи залишаються в черзі.",
                    retry
                )
            }
            val network = readNetwork()
            if (!network.canTryDelivery) {
                val message = "Немає мережі. Записи залишаються в черзі."
                record("offline", message)
                return@synchronized result(DeliveryOutcome.OFFLINE, message)
            }

            var attempts = 0
            repeat(MAX_BATCHES_PER_DRAIN) {
                val batch = outbox.read(BATCH_SIZE, origin)
                if (batch.isEmpty()) return@synchronized result(
                    if (acknowledged.isEmpty()) DeliveryOutcome.EMPTY else DeliveryOutcome.SENT
                )
                val parts = ArrayDeque<List<PendingEvent>>()
                parts.add(batch)
                while (parts.isNotEmpty()) {
                    val part = parts.removeFirst()
                    val events = JSONArray()
                    val valid = part.filter { event ->
                        val json = runCatching { JSONObject(event.payload) }.getOrNull()
                        if (json == null || json.opt("event_id") != event.id) {
                            outbox.quarantine(event, "invalid_local_payload")
                            rejected += event.id
                            false
                        } else {
                            events.put(json)
                            true
                        }
                    }
                    if (valid.isEmpty()) continue
                    if (++attempts > MAX_ATTEMPTS) {
                        return@synchronized result(DeliveryOutcome.DEFERRED, "Продовжимо надсилання за хвилину.",
                            SystemClock.elapsedRealtime() + 60_000L)
                    }
                    val payload = JSONObject().put("events", events).toString()
                    // Recheck after the database read and serialization, including pause → resume.
                    if (Settings.connection(context) != config || !canContinue() ||
                        Settings.gridSensingState(context) != role) {
                        return@synchronized result(DeliveryOutcome.DEFERRED, "Записи залишаються в черзі.")
                    }
                    preferences.edit().putString("last_attempt", Instant.now().toString()).apply()
                    val response = post(config, payload)
                    if (response.rejectsEvents()) {
                        if (valid.size == 1) {
                            val event = valid.single()
                            outbox.quarantine(event, checkNotNull(response.error))
                            rejected += event.id
                        } else {
                            val half = valid.size / 2
                            parts.addFirst(valid.subList(half, valid.size))
                            parts.addFirst(valid.subList(0, half))
                        }
                        continue
                    }
                    if (response.status !in 200..299 || response.accepted != valid.size) {
                        val message = if (response.status in 200..299) {
                            "Сервер не підтвердив увесь пакет. Записи залишаються в черзі."
                        } else SensorTransport.httpMessage(response.status)
                        val retryAt = backoff(response)
                        record("http", message, response.status)
                        return@synchronized result(DeliveryOutcome.FAILED, message, retryAt)
                    }
                    outbox.remove(valid)
                    acknowledged.addAll(valid.map(PendingEvent::id))
                    failures = 0
                    nextRetryElapsed = 0L
                    serverRetryElapsed = 0L
                    storedServerRetryUntil = 0L
                    record("sent", "Підтверджено записів: ${acknowledged.size}.",
                        response.status, Instant.now().toString())
                }
                waiting = outbox.hasPending(origin)
                if (!waiting) return@synchronized result(
                    if (acknowledged.isEmpty()) DeliveryOutcome.FAILED else DeliveryOutcome.SENT
                )
            }
            result(DeliveryOutcome.SENT)
        } catch (error: Exception) {
            val message = SensorTransport.failureMessage(error)
            record("error", message)
            result(DeliveryOutcome.FAILED, message, backoff(null))
        }
    }

    private fun record(code: String, message: String, status: Int? = null, sentAt: String? = null) {
        if (SensorConfig.originOf(Settings.url(context)) != retryOrigin) return
        val edit = preferences.edit()
            .putString("report", message)
            .putString("last_delivery_code", code)
        if (status == null) edit.remove("last_http_status") else edit.putInt("last_http_status", status)
        if (sentAt != null) edit.putString("last_sent", sentAt).remove(serverRetryKey)
            .remove("server_retry_until")
        edit.apply()
    }

    private fun backoff(reply: SensorReply?): Long {
        val elapsed = SystemClock.elapsedRealtime()
        failures = (failures + 1).coerceAtMost(6)
        val delay = minOf(900_000L, 15_000L * (1L shl (failures - 1))) + Random.nextLong(0L, 5_001L)
        nextRetryElapsed = elapsed + delay
        if (reply != null && (reply.status == 429 || reply.status == 410 && reply.error == "sensor_retired" ||
                    reply.status == 503 && reply.retryAfterMillis != null)) {
            val serverDelay = (reply.retryAfterMillis ?: if (reply.status == 410) MAX_SERVER_RETRY_MILLIS else 60_000L).coerceIn(1_000L, MAX_SERVER_RETRY_MILLIS)
            serverRetryElapsed = elapsed + serverDelay
            storedServerRetryUntil = System.currentTimeMillis() + serverDelay
            preferences.edit().putLong(serverRetryKey, storedServerRetryUntil).remove("server_retry_until").apply()
        }
        return maxOf(nextRetryElapsed, serverRetryElapsed)
    }

    private companion object {
        const val BATCH_SIZE = 50
        const val MAX_BATCHES_PER_DRAIN = 4
        const val MAX_ATTEMPTS = 16
        const val MAX_SERVER_RETRY_MILLIS = 86_400_000L
        val deliveryLock = Any()
    }
}

internal fun SensorReply.rejectsEvents(): Boolean =
    status == 422 && error == "invalid_events" || status == 409 && error == "event_id_conflict"
