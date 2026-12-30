package com.example.powerwatch

import android.content.Context
import java.util.UUID

internal object Settings {
    private const val NAME = "power_watch_private"
    fun prefs(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    private const val CONNECTION = "sensor_connection"
    private val connectionLock = Any()
    private val roleLock = Any()
    fun url(ctx: Context): String = ctx.getSharedPreferences("secure", Context.MODE_PRIVATE)
        .getString("sensor_url", null) ?: prefs(ctx).getString("url", "").orEmpty()

    fun token(ctx: Context): String = connection(ctx)?.token.orEmpty()

    fun connection(ctx: Context): SensorConfig? = synchronized(connectionLock) {
        runCatching {
            val vault = Vault(ctx)
            if (vault.contains(CONNECTION)) {
                val document = vault.get(CONNECTION)
                val config = SensorConfig.checked(document.substringBefore('\n'), document.substringAfter('\n', ""))
                check(config.url == url(ctx))
                config
            } else {
                val legacy = prefs(ctx).getString("token", null)
                val config = SensorConfig.checked(url(ctx), legacy ?: vault.get("device"))
                if (legacy != null) storeConnection(ctx, config)
                config
            }
        }.getOrNull()
    }

    data class Verification(val saved: Boolean, val message: String)

    fun verifyConnection(
        ctx: Context, url: String, suppliedKey: String,
        probe: (SensorConfig) -> SensorReply = SensorTransport::probe
    ): Verification {
        val previous = connection(ctx)
        val key = if (suppliedKey.isBlank() && SensorConfig.sameOrigin(previous?.url.orEmpty(), url))
            previous?.token.orEmpty() else suppliedKey
        val candidate = SensorConfig.checked(url, key)
        val reply = probe(candidate)
        if (reply.status != 422 || reply.error != "invalid_events") {
            return Verification(false, SensorTransport.httpMessage(reply.status))
        }
        return synchronized(connectionLock) {
            check(connection(ctx) == previous)
            storeConnection(ctx, candidate)
            Verification(true, "Ключ перевірено. Підключення збережено.")
        }
    }

    private fun storeConnection(ctx: Context, config: SensorConfig) {
        val oldOrigin = SensorConfig.originOf(url(ctx))
        if (oldOrigin != null && oldOrigin != config.origin) {
            // Bind pre-upgrade rows before switching. A crash at any point leaves their owner intact.
            Outbox(ctx).use { it.bindUnassigned(oldOrigin) }
        }
        val vault = Vault(ctx)
        val document = config.url + "\n" + config.token
        vault.put(CONNECTION, document, config.url)
        check(vault.get(CONNECTION) == document)
        vault.remove("device")
        val edit = prefs(ctx).edit().remove("token").remove("url")
        if (oldOrigin != config.origin) {
            if (oldOrigin != null && prefs(ctx).contains("server_retry_until")) {
                edit.putLong("server_retry_until_$oldOrigin", prefs(ctx).getLong("server_retry_until", 0L))
                    .remove("server_retry_until")
            }
            edit.remove("last_attempt").remove("last_sent").remove("report")
        }
        edit.apply()
    }

    fun enabled(ctx: Context): Boolean = prefs(ctx).getBoolean("enabled", false)
    fun gridSensing(ctx: Context): Boolean = prefs(ctx).getBoolean(GRID_SENSING, true)
    fun gridSensingState(ctx: Context): Pair<Boolean, Long> = prefs(ctx).all.let {
        (it[GRID_SENSING] as? Boolean ?: true) to (it[GRID_SENSING_REVISION] as? Long ?: 0L)
    }
    fun setGridSensing(ctx: Context, enabled: Boolean): Boolean = synchronized(roleLock) {
        val settings = prefs(ctx)
        // Commit and any rollback are serialized with capture, never on the main thread.
        val (before, revision) = gridSensingState(ctx)
        if (before == enabled) return true
        if (settings.edit().putBoolean(GRID_SENSING, enabled)
                .putLong(GRID_SENSING_REVISION, revision + 1).commit()) return true
        settings.edit().putBoolean(GRID_SENSING, before).putLong(GRID_SENSING_REVISION, revision).commit()
        false
    }
    fun captureIfGridSensing(ctx: Context, revision: Long, capture: () -> Unit): Boolean = synchronized(roleLock) {
        if (gridSensingState(ctx) != (true to revision)) return false
        capture()
        true
    }
    @Synchronized fun id(ctx: Context): String {
        val p = prefs(ctx)
        val previous = p.getString("device_id", null)
        if (previous != null) return previous
        val id = "pixel3-" + UUID.randomUUID().toString().substring(0, 8)
        if (!p.edit().putString("device_id", id).commit()) {
            p.edit().remove("device_id").commit()
            error("Не вдалося зберегти ID датчика")
        }
        return id
    }
    fun report(ctx: Context): String = prefs(ctx).getString("report", "Сервер ще не підтвердив записи.") ?: "Сервер ще не підтвердив записи."
    fun setReport(ctx: Context, report: String) = prefs(ctx).edit().putString("report", report.take(200)).apply()
    fun captured(ctx: Context,kind: String,time: String) = prefs(ctx).edit().putString("last_capture","$kind · $time").apply()
    fun capturedReading(ctx: Context, kind: String, time: String, reading: SensorReading) =
        prefs(ctx).edit().putString("last_capture", "$kind · $time")
            .putString("last_measured_at", time).putString("last_confirmed", reading.state)
            .putInt("last_battery_percent", reading.percent).putInt("last_plugged", reading.plugged)
            .remove("capture_issue").apply()

    const val GRID_SENSING = "grid_sensing"
    private const val GRID_SENSING_REVISION = "grid_sensing_revision"
}
