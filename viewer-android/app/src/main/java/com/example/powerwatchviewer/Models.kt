package com.example.powerwatchviewer

import org.json.JSONObject
import org.json.JSONArray
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun kyivZone(resolve: (String) -> ZoneId = { ZoneId.of(it) }): ZoneId {
    for (id in listOf("Europe/Kyiv", "Europe/Kiev")) {
        try { return resolve(id) } catch (_: java.time.zone.ZoneRulesException) { /* older Android tzdb */ }
    }
    return java.time.ZoneOffset.UTC
}
val Kyiv: ZoneId = kyivZone()
private val shortClock = DateTimeFormatter.ofPattern("HH:mm")
private val datedClock = DateTimeFormatter.ofPattern("dd.MM HH:mm")
fun today(): String = LocalDate.now(Kyiv).toString()
fun JSONObject.nullableNumber(key: String): Double? = (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() }
fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
fun localTime(iso: String, date: Boolean = false): String = try {
    val local = Instant.parse(iso).atZone(Kyiv)
    val suffix = when {
        Kyiv == java.time.ZoneOffset.UTC -> " UTC"
        Kyiv.rules.getValidOffsets(local.toLocalDateTime()).size > 1 -> " UTC" + local.offset.id.removeSuffix(":00")
        else -> ""
    }
    (if (date) datedClock else shortClock).format(local) + suffix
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
    val seconds = (device.opt("fresh_for_s") as? Number)?.toDouble() ?: return 0L
    if (!seconds.isFinite() || seconds % 1 != 0.0) return 0L
    return seconds.toLong().coerceIn(0L, limit)
}

fun effectiveState(device: JSONObject?, now: Long = System.currentTimeMillis()): String {
    if (device == null) return "UNKNOWN"
    val ttl = gridReadingTtlSeconds(device)
    val observed = runCatching { Instant.parse(device.getString("last_observed_at")).toEpochMilli() }.getOrNull()
        ?: return "UNKNOWN"
    val state = device.optString("effective_state")
    if (device.has("last_known_state") && device.optString("last_known_state") != state) return "UNKNOWN"
    return if (ttl > 0 && now - observed in 0..ttl * 1000L && state in listOf("POWER_ON", "POWER_OFF")) state else "UNKNOWN"
}
fun displayTimeline(data: JSONObject?, now: Long=System.currentTimeMillis()): JSONObject? {
    if(data==null)return null
    val state=data.optString("schedule_state")
    val date=data.optString("date_local")
    val fetched=data.optString("schedule_checked_at",data.optString("schedule_fetched_at"))
    val stale=date>=Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate().toString()&&state !in listOf("UNAVAILABLE","STALE")&&fetched.isNotBlank()&&fetched!="null"&&runCatching { now-Instant.parse(fetched).toEpochMilli() !in 0 until 30*60_000L }.getOrDefault(true)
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
    val changeDetail: JSONObject? = null,val missingChangeId: String? = null,val stability: JSONObject? = null,val stabilityError: String? = null,
    val energy: JSONObject? = null,val energyLoading: Boolean = false,val energyError: String? = null,val scheduleThreshold: Int = 10,
    val overnightGrid: GridStart? = null,
    val scheduleChecking: Boolean = false, val scheduleFeedback: String? = null
)

// A successful HTTP response can contain a stale fallback, or a recent
// attempt still in flight. Only an explicit source receipt confirms a check.
internal fun scheduleCheckFeedback(plan: JSONObject?, now: Long = System.currentTimeMillis()): String {
    val receipt = plan?.optJSONObject("refresh")
    val fresh = planIsFresh(plan, now)
    val retry = (receipt?.optInt("retry_after_s", 0) ?: 0).coerceIn(0, 300)
    val later = if (retry > 0) " · повтор через ${(retry + 59) / 60} хв" else ""
    return when (receipt?.optString("outcome")) {
        "checked" -> if (fresh) "Графік перевірено" else "Не вдалося підтвердити графік"
        "recent" -> if (fresh) "Нещодавно перевірено$later" else "Запит уже надіслано$later"
        "disabled" -> "Перевірка недоступна"
        "failed" -> "Джерело недоступне$later"
        else -> if (fresh) "Отримано збережений графік" else "Не вдалося перевірити графік"
    }
}

internal fun scheduleAdvanced(schedule: JSONObject, status: JSONObject?): Boolean {
    val next = timestamp(schedule.optString("fetched_at")) ?: return false
    val previous = timestamp(status?.optJSONObject("schedule")?.optString("last_fetched_at"))
    return schedule.optString("state") == "FRESH" && (previous == null || next > previous)
}

/** Keep superseded hours as history. A status response may have revoked their validity. */
internal fun suppressConflictingPlan(schedule: JSONObject?, status: JSONObject?, now: Long = System.currentTimeMillis()): JSONObject? {
    if (schedule == null || schedule.optString("state") != "FRESH") return schedule
    val meta = status?.optJSONObject("schedule") ?: return schedule
    val checked = timestamp(schedule.optString("fetched_at"))
    val date = Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate().toString()
    val day = schedule.optJSONArray("days")?.objects()?.singleOrNull { it.optString("date_local") == date }
    val expected = when (day?.optString("status")) {
        "NoOutages" -> "NoOutages"
        "ScheduleApplies" -> "ACTIVE"
        "WaitingForSchedule" -> "TENTATIVE"
        "EmergencyShutdowns" -> "SUSPENDED"
        else -> null
    }
    val matches = (expected == null || meta.opt("state") == expected) && checked != null && checked == timestamp(meta.optString("last_fetched_at")) &&
        meta.opt("fresh") == true && meta.optString("state") !in listOf("STALE", "UNAVAILABLE") &&
        meta.opt("group") == schedule.opt("group")
    return if (matches) schedule else JSONObject(schedule.toString()).put("state", "STALE")
}

fun intervalClock(at: String,date: String): String = runCatching {
    val time=Instant.parse(at);val next=LocalDate.parse(date).plusDays(1).atStartOfDay(Kyiv).toInstant()
    val actual=time.atZone(Kyiv).toLocalDate();val day=LocalDate.parse(date)
    if(time==next)"24:00" else if(actual==day.plusDays(1))"завтра ${localTime(at)}" else if(actual>day)actual.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM"))+" "+localTime(at) else if(actual<day)"вчора ${localTime(at)}" else localTime(at)
}.getOrDefault("—")
