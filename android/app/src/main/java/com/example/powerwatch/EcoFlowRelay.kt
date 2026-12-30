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

internal data class RelayDrain(
    val message: String?,
    val acknowledgedIds: Set<String> = emptySet(),
    val morePending: Boolean = false,
    val retry: Boolean = false
)

/** Separate delivery for station measurements. This channel never writes grid events. */
internal class EcoFlowRelay(
    context: Context,
    private val send: (token: String, body: String) -> SensorReply = ::post
) : AutoCloseable {
    private val context = context.applicationContext
    private val queue = EcoFlowQueue(this.context)

    fun enqueue(percent: Int, observedAtMillis: Long): Boolean =
        enqueueFor(activeSource(context), percent, observedAtMillis) != null

    private fun enqueueFor(source: String?, percent: Int, observedAtMillis: Long): String? {
        require(percent in 0..100)
        source ?: return null
        val now = System.currentTimeMillis()
        require(observedAtMillis in (now - RETENTION_MS)..now)
        return queue.add(source, percent, observedAtMillis, now)
    }

    fun enqueueAndFlush(source: String?, percent: Int, observedAtMillis: Long): String {
        val id = enqueueFor(source, percent, observedAtMillis)
            ?: return "Підтвердь джерело і ключ EcoFlow."
        if (source != activeSource(context)) return "Замір збережено для попереднього джерела."
        val result = drain { EcoFlowUploadJob.allowed(context) }
        if (result.retry && !EcoFlowUploadJob.schedule(context)) {
            return "Замір збережено. Не вдалося запланувати повтор."
        }
        return when {
            id in result.acknowledgedIds -> "Сервер підтвердив новий замір EcoFlow."
            result.morePending -> result.message ?: QUEUED
            else -> "Немає підтвердження нового заміру EcoFlow."
        }
    }

    fun flush(): String? = drain { EcoFlowUploadJob.allowed(context) }.message

    fun drain(canContinue: () -> Boolean = { true }): RelayDrain = synchronized(deliveryLock) {
        val config = currentConfig(context) ?: return@synchronized RelayDrain(null)
        val acknowledged = linkedSetOf<String>()
        val key = "retry_${config.source}"
        val prefs = preferences(context)
        fun waiting(message: String, retry: Boolean = true) = RelayDrain(message, acknowledged, true, retry)
        repeat(3) {
            val now = System.currentTimeMillis()
            val rows = queue.pending(config.source, now)
            if (rows.isEmpty()) {
                val message = if (acknowledged.isEmpty()) null else "Сервер підтвердив заміри EcoFlow."
                return@synchronized RelayDrain(message, acknowledged)
            }
            if ((prefs.getLong(key, 0) - now) in 1L..MAX_RETRY_MS) return@synchronized waiting(QUEUED)
            if (!canContinue() || activeSource(context) != config.source) return@synchronized waiting(QUEUED, false)
            val reply = try {
                send(config.token, relayPayload(config.source, rows))
            } catch (_: IOException) {
                return@synchronized waiting("Сервер EcoFlow недоступний. Заміри в черзі.")
            }
            if (reply.status in 200..299 && reply.accepted == rows.size) {
                queue.remove(rows)
                acknowledged.addAll(rows.map { it.id })
                prefs.edit().remove(key).apply()
                if (rows.size < BATCH_SIZE) {
                    return@synchronized RelayDrain("Сервер підтвердив заміри EcoFlow.", acknowledged)
                }
            } else {
                if (reply.status == 429 || reply.status == 503) {
                    val delay = (reply.retryAfterMillis ?: 60_000L).coerceIn(1_000L, MAX_RETRY_MS)
                    prefs.edit().putLong(key, System.currentTimeMillis() + delay).apply()
                }
                return@synchronized when (reply.status) {
                    401, 403 -> waiting("Сервер не прийняв ключ EcoFlow. Перевір налаштування.", false)
                    429 -> waiting("Сервер обмежив частоту. Заміри EcoFlow в черзі.")
                    else -> waiting("Сервер не підтвердив заміри EcoFlow (HTTP ${reply.status}).")
                }
            }
        }
        if (queue.pending(config.source, System.currentTimeMillis()).isNotEmpty()) waiting(QUEUED)
        else RelayDrain("Сервер підтвердив заміри EcoFlow.", acknowledged)
    }

    override fun close() = queue.close()

    companion object {
        private const val QUEUED = "Замір EcoFlow у черзі. Очікуємо повторного надсилання."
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

        fun configure(context: Context, sourceId: String, token: String,
                      selection: Long = selectionRevision(context)) {
            synchronized(configLock) {
                check(selection == selectionRevision(context))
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
                    .putLong("selection", selection).commit()) { "Не вдалося зберегти джерело EcoFlow." }
            }
        }

        private fun preferences(context: Context) =
            context.getSharedPreferences("ecoflow_relay_private", Context.MODE_PRIVATE)

        fun selectionRevision(context: Context): Long =
            Settings.prefs(context).getLong(EcoFlowMonitorService.SELECTION, 0L)

        fun activeSource(context: Context): String? {
            val prefs = preferences(context)
            if (prefs.getLong("selection", 0L) != selectionRevision(context)) return null
            return prefs.getString("source_id", null)?.takeIf(sourcePattern::matches)
        }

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

    fun add(source: String, percent: Int, observedAt: Long, now: Long): String {
        val id = UUID.randomUUID().toString()
        val db = writableDatabase
        db.beginTransaction()
        try {
            prune(db, now)
            db.insertOrThrow("samples", null, ContentValues().apply {
                put("id", id)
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
            return id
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
