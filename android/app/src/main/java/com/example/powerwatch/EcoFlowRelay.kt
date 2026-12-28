package com.example.powerwatch

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.time.Instant
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/** Separate delivery for station measurements. This channel never writes grid events. */
internal class EcoFlowRelay(
    context: Context,
    private val send: (token: String, body: String) -> SensorReply = ::post
) : AutoCloseable {
    private val context = context.applicationContext
    private val queue = EcoFlowQueue(this.context)

    fun enqueue(percent: Int, observedAtMillis: Long): Boolean {
        require(percent in 0..100) { "Некоректний заряд EcoFlow." }
        val activeSource = activeSource(context) ?: return false
        val now = System.currentTimeMillis()
        require(observedAtMillis in (now - RETENTION_MS)..now) { "Некоректний час вимірювання EcoFlow." }
        queue.add(activeSource, percent, observedAtMillis, now)
        return true
    }

    fun enqueueAndFlush(percent: Int, observedAtMillis: Long): String {
        if (!enqueue(percent, observedAtMillis)) return "Додай ключ надсилання EcoFlow."
        return flush() ?: "Замір EcoFlow збережено в черзі."
    }

    fun flush(): String? = synchronized(deliveryLock) {
        val config = currentConfig(context) ?: return@synchronized null
        val now = System.currentTimeMillis()
        val rows = queue.pending(config.source, now)
        if (rows.isEmpty()) return@synchronized null
        val retryAt = preferences(context).getLong("retry_${config.source}", 0)
        if (retryAt > now && retryAt - now <= MAX_RETRY_MS) {
            return@synchronized "Замір EcoFlow в черзі. Очікуємо повторного надсилання."
        }
        val reply = try {
            send(config.token, relayPayload(config.source, rows))
        } catch (_: IOException) {
            return@synchronized "EcoFlow: сервер недоступний, записи лишаються в черзі."
        }
        if (reply.status in 200..299 && reply.accepted == rows.size) {
            queue.remove(rows)
            preferences(context).edit().remove("retry_${config.source}").apply()
            return@synchronized "Сервер підтвердив заміри EcoFlow."
        }
        if (reply.status == 429 || reply.status == 503) {
            val delay = reply.retryAfterMillis ?: 60_000L
            preferences(context).edit().putLong("retry_${config.source}", System.currentTimeMillis() + delay).apply()
        }
        when (reply.status) {
            401, 403 -> "Сервер не прийняв ключ EcoFlow. Перевір налаштування."
            429 -> "Сервер обмежив частоту. Заміри EcoFlow в черзі."
            else -> "Сервер не підтвердив заміри EcoFlow (HTTP ${reply.status})."
        }
    }

    override fun close() = queue.close()

    companion object {
        private const val DEFAULT_SOURCE = "home-ups"
        private const val ENDPOINT =
            "https://power-watch-ecoflow-relay.power-watch-worker.workers.dev/internal/ecoflow/relay"
        private const val MAX_RETRY_MS = 24 * 60 * 60 * 1_000L
        private val sourcePattern = Regex("^[a-z][a-z0-9-]{2,47}$")
        private val tokenPattern = Regex("^[a-zA-Z0-9_-]{32,128}$")
        private val configLock = Any()
        private val deliveryLock = Any()

        fun source(context: Context): String = activeSource(context) ?: DEFAULT_SOURCE

        fun configured(context: Context): Boolean = activeSource(context) != null

        fun configure(context: Context, sourceId: String, token: String) {
            synchronized(configLock) {
                val source = sourceId.trim()
                require(sourcePattern.matches(source)) { "Вкажи коректне джерело EcoFlow, наприклад home-ups." }
                val vault = Vault(context)
                val key = token.trim().ifEmpty {
                    if (activeSource(context) == source) vault.get(vaultKey(source)) else ""
                }
                require(tokenPattern.matches(key)) { "Введи окремий ключ надсилання EcoFlow." }
                require(key != Settings.token(context)) { "Для EcoFlow потрібен окремий ключ." }
                vault.put(vaultKey(source), key)
                check(vault.get(vaultKey(source)) == key) { "Не вдалося зберегти ключ EcoFlow." }
                check(preferences(context).edit().putString("source_id", source)
                    .remove("retry_$source").commit()) { "Не вдалося зберегти джерело EcoFlow." }
            }
        }

        private fun preferences(context: Context) =
            context.getSharedPreferences("ecoflow_relay_private", Context.MODE_PRIVATE)

        private fun activeSource(context: Context): String? =
            preferences(context).getString("source_id", null)?.takeIf(sourcePattern::matches)

        private fun vaultKey(source: String) = "ecoflow_relay_$source"

        private fun currentConfig(context: Context): EcoFlowRelayConfig? = synchronized(configLock) {
            val source = activeSource(context) ?: return@synchronized null
            val token = Vault(context).get(vaultKey(source))
            if (tokenPattern.matches(token) && token != Settings.token(context)) {
                EcoFlowRelayConfig(source, token)
            } else null
        }

        private fun relayPayload(source: String, rows: List<EcoFlowQueueRow>): String {
            val samples = JSONArray()
            rows.forEach { sample ->
                samples.put(JSONObject()
                    .put("id", sample.id)
                    .put("observed_at", Instant.ofEpochMilli(sample.observedAt).toString())
                    .put("metrics", JSONObject().put("battery_soc_pct", sample.percent))
                    .put("extra", JSONObject().put("collector", "android_ble_battery")))
            }
            return JSONObject().put("source_id", source).put("samples", samples).toString()
        }

        private fun post(token: String, body: String): SensorReply {
            val payload = body.toByteArray(Charsets.UTF_8)
            val connection = URL(ENDPOINT).openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.requestMethod = "POST"
                connection.connectTimeout = 8_000
                connection.readTimeout = 8_000
                connection.doOutput = true
                connection.useCaches = false
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setRequestProperty("Accept", "application/json")
                connection.setFixedLengthStreamingMode(payload.size)
                connection.outputStream.use { it.write(payload) }
                val status = connection.responseCode
                val retry = retryAfterMillis(connection.getHeaderField("Retry-After"), System.currentTimeMillis())
                if (status !in 200..299) return SensorReply(status, null, null, retry)
                val accepted = connection.inputStream.use { input ->
                    val buffer = ByteArray(4097)
                    var size = 0
                    while (size < buffer.size) {
                        val read = input.read(buffer, size, buffer.size - size)
                        if (read <= 0) break
                        size += read
                    }
                    if (size == buffer.size) null else runCatching {
                        JSONObject(String(buffer, 0, size, Charsets.UTF_8)).opt("accepted") as? Int
                    }.getOrNull()
                }
                return SensorReply(status, accepted, null, retry)
            } finally {
                connection.disconnect()
            }
        }
    }
}

private const val RETENTION_MS = (7 * 24 * 60 - 1) * 60_000L
private const val MAX_PENDING = 10_000
private const val BATCH_SIZE = 24
private data class EcoFlowRelayConfig(val source: String, val token: String)
private data class EcoFlowQueueRow(val id: String, val percent: Int, val observedAt: Long)

private class EcoFlowQueue(context: Context) : SQLiteOpenHelper(context, "ecoflow_relay_outbox.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE samples (
                id TEXT PRIMARY KEY,
                source TEXT NOT NULL,
                percent INTEGER NOT NULL CHECK(percent BETWEEN 0 AND 100),
                observed_at INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX idx_samples_source_time ON samples(source, observed_at)")
        db.execSQL("CREATE INDEX idx_samples_time ON samples(observed_at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun add(source: String, percent: Int, observedAt: Long, now: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            prune(db, now)
            db.insertOrThrow("samples", null, ContentValues().apply {
                put("id", UUID.randomUUID().toString())
                put("source", source)
                put("percent", percent)
                put("observed_at", observedAt)
            })
            db.execSQL("""
                DELETE FROM samples WHERE rowid IN (
                    SELECT rowid FROM samples ORDER BY rowid DESC LIMIT -1 OFFSET $MAX_PENDING
                )
            """.trimIndent())
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun pending(source: String, now: Long): List<EcoFlowQueueRow> {
        prune(writableDatabase, now)
        return readableDatabase.rawQuery(
            "SELECT id, percent, observed_at FROM samples WHERE source = ? AND observed_at <= ? ORDER BY observed_at, rowid LIMIT $BATCH_SIZE",
            arrayOf(source, now.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(EcoFlowQueueRow(cursor.getString(0), cursor.getInt(1), cursor.getLong(2)))
            }
        }
    }

    fun remove(rows: List<EcoFlowQueueRow>) {
        if (rows.isEmpty()) return
        val placeholders = rows.joinToString(",") { "?" }
        writableDatabase.delete("samples", "id IN ($placeholders)", rows.map { it.id }.toTypedArray())
    }

    private fun prune(db: SQLiteDatabase, now: Long) {
        db.delete("samples", "observed_at < ?", arrayOf((now - RETENTION_MS).toString()))
    }
}
