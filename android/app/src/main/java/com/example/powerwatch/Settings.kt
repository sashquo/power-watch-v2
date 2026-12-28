package com.example.powerwatch

import android.content.Context
import java.util.UUID

internal object Settings {
    private const val NAME = "power_watch_private"
    fun prefs(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    fun url(ctx: Context): String = prefs(ctx).getString("url", "") ?: ""
    @Synchronized fun token(ctx: Context): String {
        val vault=Vault(ctx)
        val legacy=prefs(ctx).getString("token",null)
        if(legacy!=null) { vault.put("device",legacy);prefs(ctx).edit().remove("token").commit() }
        return vault.get("device")
    }
    @Synchronized fun configure(ctx: Context,url: String,token: String,enabled: Boolean=true) {
        storeConnection(ctx, url, token, enabled)
    }
    @Synchronized fun saveConnection(ctx: Context, url: String, suppliedKey: String): SensorConfig {
        val key = if (suppliedKey.isBlank() && SensorConfig.sameOrigin(Settings.url(ctx), url)) token(ctx) else suppliedKey
        val config = SensorConfig.checked(url, key)
        storeConnection(ctx, config.url, config.token, null)
        return config
    }
    private fun storeConnection(ctx: Context, url: String, token: String, enabled: Boolean?) {
        val vault = Vault(ctx)
        vault.put("device", token)
        check(vault.get("device") == token) { "Keystore не підтвердив збереження ключа" }
        val edit = prefs(ctx).edit().putString("url",url).remove("token")
        if (enabled != null) edit.putBoolean("enabled", enabled)
        check(edit.commit())
    }
    @Synchronized fun connection(ctx: Context): SensorConfig? =
        runCatching { SensorConfig.checked(url(ctx),token(ctx)) }.getOrNull()
    fun enabled(ctx: Context): Boolean = prefs(ctx).getBoolean("enabled", false)
    fun gridSensing(ctx: Context): Boolean = prefs(ctx).getBoolean(GRID_SENSING, true)
    @Synchronized fun gridSensingState(ctx: Context): Pair<Boolean, Long> = prefs(ctx).let {
        it.getBoolean(GRID_SENSING, true) to it.getLong(GRID_SENSING_REVISION, 0)
    }
    @Synchronized fun setGridSensing(ctx: Context, enabled: Boolean): Boolean {
        val settings = prefs(ctx)
        if (settings.getBoolean(GRID_SENSING, true) == enabled) return true
        return settings.edit().putBoolean(GRID_SENSING, enabled)
            .putLong(GRID_SENSING_REVISION, settings.getLong(GRID_SENSING_REVISION, 0) + 1).commit()
    }
    @Synchronized fun captureIfGridSensing(ctx: Context, revision: Long, capture: () -> Unit): Boolean {
        if (gridSensingState(ctx) != (true to revision)) return false
        capture()
        return true
    }
    @Synchronized fun id(ctx: Context): String {
        val p = prefs(ctx)
        val previous = p.getString("device_id", null)
        if (previous != null) return previous
        val id = "pixel3-" + UUID.randomUUID().toString().substring(0, 8)
        p.edit().putString("device_id", id).apply()
        return id
    }
    fun report(ctx: Context): String = prefs(ctx).getString("report", "No events sent") ?: "No events sent"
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
