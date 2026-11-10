package com.example.powerwatch

import android.content.Context
import java.util.UUID

internal object Settings {
    private const val NAME = "power_watch_private"
    fun prefs(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    fun url(ctx: Context): String = prefs(ctx).getString("url", "") ?: ""
    fun token(ctx: Context): String {
        val vault=Vault(ctx)
        val legacy=prefs(ctx).getString("token",null)
        if(legacy!=null) { vault.put("device",legacy);prefs(ctx).edit().remove("token").commit() }
        return vault.get("device")
    }
    fun configure(ctx: Context,url: String,token: String,enabled: Boolean=true) {
        Vault(ctx).put("device",token)
        check(Settings.token(ctx)==token) { "Keystore не підтвердив збереження ключа" }
        check(prefs(ctx).edit().putString("url",url).remove("token").putBoolean("enabled",enabled).commit())
    }
    fun enabled(ctx: Context): Boolean = prefs(ctx).getBoolean("enabled", false)
    fun id(ctx: Context): String {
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
}
