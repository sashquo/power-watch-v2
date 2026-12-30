package com.example.powerwatchviewer

import org.json.JSONObject
import org.json.JSONArray
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

val Kyiv: ZoneId = ZoneId.of("Europe/Kyiv")
fun today(): String = LocalDate.now(Kyiv).toString()
fun JSONObject.nullableNumber(key: String): Double? = if (isNull(key) || !has(key)) null else getDouble(key)
fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
fun localTime(iso: String, date: Boolean = false): String = try {
    DateTimeFormatter.ofPattern(if (date) "dd.MM HH:mm" else "HH:mm").withZone(Kyiv).format(Instant.parse(iso))
} catch (_: Exception) { "—" }
fun dayLabel(date: String,reference: String=today()): String = runCatching {
    val d=LocalDate.parse(date);val r=LocalDate.parse(reference)
    when(d) {r->"Сьогодні";r.plusDays(1)->"Завтра";r.minusDays(1)->"Вчора";else->d.format(DateTimeFormatter.ofPattern(if(d.year==r.year)"dd.MM" else "dd.MM.yyyy"))}
}.getOrDefault("—")
fun friendlyTime(iso: String,now: Long=System.currentTimeMillis()): String = runCatching {
    val instant=Instant.parse(iso);val day=instant.atZone(Kyiv).toLocalDate().toString()
    "${dayLabel(day,Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate().toString())} · ${localTime(iso)}"
}.getOrDefault("—")
fun minutes(value: Double?): String = value?.let { val n = it.toInt(); if(n>=60) "${n/60} год ${n%60} хв" else "$n хв" } ?: "—"
fun powerLabel(state: String): String = when(state) { "POWER_ON" -> "Світло є"; "POWER_OFF" -> "Світла немає"; else -> "Поки невідомо" }
fun scheduleLabel(state: String): String = when(state) {
    "ScheduleApplies", "ACTIVE" -> "Графік діє"
    "WaitingForSchedule", "TENTATIVE" -> "Ще не опублікували"
    "EmergencyShutdowns", "SUSPENDED" -> "Екстрені відключення"
    "NoOutages" -> "Планових відключень немає"
    "STALE" -> "Збережений графік"; "HISTORICAL" -> "Архівний графік"; else -> "Графіка поки немає"
}
/** A declared primary is authoritative. An absent or ambiguous row must not promote a retired sensor. */
internal fun primaryGridDevice(status: JSONObject?): JSONObject? {
    val devices = status?.optJSONArray("devices") ?: return null
    if (status.isNull("primary_device_id")) return if (devices.length() == 1) devices.optJSONObject(0) else null
    val primary = (status.opt("primary_device_id") as? String)?.takeIf { it.isNotBlank() } ?: return null
    return (0 until devices.length()).asSequence().mapNotNull { devices.optJSONObject(it) }
        .singleOrNull { it.opt("device_id") == primary }
}

internal fun gridReadingTtlSeconds(device: JSONObject): Long {
    val limit = if (device.opt("device_id") == "ecoflow-usb") 150L else 900L
    if (!device.has("fresh_for_s")) return limit
    val seconds = (device.opt("fresh_for_s") as? Number)?.toLong() ?: return 0L
    return seconds.coerceIn(0L, limit)
}

fun effectiveState(device: JSONObject?, now: Long = System.currentTimeMillis()): String {
    if (device == null) return "UNKNOWN"
    val ttl = gridReadingTtlSeconds(device)
    val observed = runCatching { Instant.parse(device.getString("last_observed_at")).toEpochMilli() }.getOrNull()
        ?: return "UNKNOWN"
    return if (ttl > 0 && now - observed in 0..ttl * 1000L) device.optString("effective_state", "UNKNOWN") else "UNKNOWN"
}
fun displayTimeline(data: JSONObject?, now: Long=System.currentTimeMillis()): JSONObject? {
    if(data==null)return null
    val state=data.optString("schedule_state")
    val date=data.optString("date_local")
    val fetched=data.optString("schedule_checked_at",data.optString("schedule_fetched_at"))
    val stale=date>=today()&&state !in listOf("UNAVAILABLE","STALE")&&fetched.isNotBlank()&&fetched!="null"&&runCatching { now-Instant.parse(fetched).toEpochMilli()>=30*60_000 }.getOrDefault(true)
    return if(stale)JSONObject(data.toString()).put("schedule_state","STALE").put("schedule_verified",false).put("plan_basis","saved") else data
}
data class ViewerState(
    val connected: Boolean = false, val loading: Boolean = false, val error: String? = null,
    val status: JSONObject? = null, val schedule: JSONObject? = null, val timeline: JSONObject? = null,
    val previousAnalytics: JSONObject? = null, val analytics: JSONObject? = null, val events: List<JSONObject> = emptyList(), val cursor: String? = null,
    val eventsPaged: Boolean = false, val revisionsPaged: Boolean = false,
    val revisions: List<JSONObject> = emptyList(), val revisionCursor: String? = null, val preferences: Map<String, Boolean> = emptyMap(),
    val selectedDate: String = today(), val deviceId: String = "", val days: Int = 7,
    val syncedAt: String? = null, val offline: Boolean = false, val server: String = "",
    val pushStatus: String = "Push ще не під’єднані", val sessionExpires: String? = null,
    val pushTestStatus: String? = null, val pushBusy: Boolean = false,
    val group: String = BuildConfig.DEFAULT_GROUP,
    val location: String = "Київ", val locationBusy: Boolean = false, val locationMessage: String? = null,
    val addressItems: List<JSONObject> = emptyList(), val addressKind: String = "",
    val changes: List<JSONObject> = emptyList(),val changesFrom: String = LocalDate.parse(today()).minusDays(6).toString(),val changesTo: String = today(),
    val changesCursor: String? = null,val changesLoading: Boolean = false,val changesError: String? = null,val historyIndexPending: Boolean = false,
    val changeDetail: JSONObject? = null,val stability: JSONObject? = null,val stabilityError: String? = null,
    val energy: JSONObject? = null,val energyLoading: Boolean = false,val energyError: String? = null,val scheduleThreshold: Int = 10
)
