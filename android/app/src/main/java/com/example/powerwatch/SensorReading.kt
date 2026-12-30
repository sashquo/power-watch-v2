package com.example.powerwatch

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

internal data class SensorReading(val plugged: Int, val percent: Int) {
    val on: Boolean get() = plugged != 0
    val state: String get() = if (on) "POWER_ON" else "POWER_OFF"

    val source: String get() {
        if (!on) return "Батарея"
        val sources = listOf(
            BatteryManager.BATTERY_PLUGGED_AC to "Мережевий адаптер",
            BatteryManager.BATTERY_PLUGGED_USB to "USB",
            BatteryManager.BATTERY_PLUGGED_WIRELESS to "Бездротова зарядка",
            BatteryManager.BATTERY_PLUGGED_DOCK to "Док-станція"
        ).filter { (flag, _) -> plugged and flag != 0 }
        return sources.joinToString(" / ") { it.second }.ifEmpty { "Зовнішнє джерело" }
    }
}

internal fun sensorReading(context: Context): SensorReading? {
    val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
    val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
    val plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
    if (plugged < 0 || scale <= 0 || level !in 0..scale) return null
    return SensorReading(plugged, (level.toLong() * 100 / scale).toInt())
}

internal fun newSensorEvent(deviceId: String, kind: String, reading: SensorReading, wallTime: Long,
                            id: String = UUID.randomUUID().toString()): PendingEvent {
    val body = JSONObject()
        .put("event_id", id)
        .put("device_id", deviceId)
        .put("kind", kind)
        .put("state", reading.state)
        .put("observed_at", Instant.ofEpochMilli(wallTime).toString())
        .put("battery_percent", reading.percent)
        .put("plugged", reading.plugged)
    return PendingEvent(id, body.toString())
}
