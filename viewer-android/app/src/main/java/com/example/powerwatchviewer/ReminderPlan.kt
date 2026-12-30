package com.example.powerwatchviewer

import org.json.JSONObject
import java.time.Instant

data class CachedReminder(val id: String,val at: Long,val start: Long,val end: Long,val kind: String,val group: String) {
    fun json()=JSONObject().put("id",id).put("at",at).put("start",start).put("end",end).put("kind",kind).put("group",group)
    companion object {fun from(j: JSONObject)=CachedReminder(j.getString("id"),j.getLong("at"),j.getLong("start"),j.getLong("end"),j.getString("kind"),j.getString("group"))}
}
fun localReminderBody(r: CachedReminder,now: Long): String = "За графіком · "+friendlyTime(Instant.ofEpochMilli(if(r.kind=="hour-start")r.start else r.end).toString(),now).replace("Сьогодні · ","").replace("Завтра · ","завтра · ")
fun localReminderTitle(r: CachedReminder,now: Long=System.currentTimeMillis()): String = relativeReminderTitle(r,now)
fun freshSensor(status: JSONObject?,group: String,now: Long): String? {
    if(status?.optString("sensor_schedule_group")!=group)return null
    val device = primaryGridDevice(status) ?: return null
    val state = effectiveState(device, now)
    return state.takeIf { it in listOf("POWER_ON","POWER_OFF") && device.optString("last_known_state") == it }
}
fun reminderAllowed(r: CachedReminder,schedule: JSONObject?,status: JSONObject?,preferences: Map<String,Boolean>,now: Long): Boolean {
    val start=r.kind=="hour-start"
    if(r.kind !in listOf("hour-start","hour-end","soon-end")||(if(start)r.start else r.end)<=now)return false
    if (!start && now < r.start) return false
    if(preferences[if(start)"planned_start" else "planned_end"]==false)return false
    if(freshSensor(status,r.group,now)!=(if(start)"POWER_ON" else "POWER_OFF"))return false
    if (schedule?.optString("group") != r.group || suppressConflictingPlan(schedule, status, now) !== schedule) return false
    val meta = status?.optJSONObject("schedule")
    if (meta != null && (meta.opt("group") != r.group || meta.opt("fresh") != true ||
        meta.optString("state") !in listOf("ACTIVE", "NoOutages"))) return false
    if (!cachedWindows(schedule,now).any {it.first==r.start&&it.second==r.end}) return false
    return confirmedBoundary(schedule, if (start) r.start else r.end, now)
}
private fun confirmedBoundary(schedule: JSONObject, boundary: Long, now: Long): Boolean {
    fun date(ms: Long) = Instant.ofEpochMilli(ms).atZone(Kyiv).toLocalDate()
    val days = schedule.optJSONArray("days")?.objects() ?: return !schedule.has("days") && date(boundary-1) == date(boundary)
    var current = date(now)
    val end = date(boundary)
    if (end > current.plusDays(14)) return false
    while (current <= end) {
        val row = days.singleOrNull { it.optString("date_local") == current.toString() } ?: return false
        val slots = schedule.optJSONArray("slots")?.objects().orEmpty().filter {
            it.optString("status") == "ScheduleApplies" &&
                timestamp(it.optString("start_utc"))?.let(::date) == current
        }
        when (row.optString("status")) {
            "ScheduleApplies" -> if (slots.isEmpty()) return false
            "NoOutages" -> if (slots.isNotEmpty()) return false
            else -> return false
        }
        current = current.plusDays(1)
    }
    return true
}

private fun cachedWindows(schedule: JSONObject?,now: Long): List<Pair<Long,Long>> {
    if(schedule==null||schedule.optString("state") !in listOf("FRESH","STALE"))return emptyList()
    if (!schedule.isNull("source_error") && schedule.optString("source_error").isNotBlank()) return emptyList()
    val checked=runCatching {Instant.parse(schedule.getString("fetched_at")).toEpochMilli()}.getOrNull()?:return emptyList()
    if(now-checked !in 0..48*60*60_000L)return emptyList()
    val group=schedule.optString("group");if(!group.matches(Regex("[0-9]{1,2}\\.[0-9]")))return emptyList()
    return mergedOutageWindows(schedule)
}
fun cachedReminders(schedule: JSONObject?,status: JSONObject?,preferences: Map<String,Boolean>,now: Long): List<CachedReminder> {
    val group=schedule?.optString("group")?:return emptyList()
    val merged=cachedWindows(schedule,now)
    return merged.flatMap {(start,end)->
        listOf("hour-start" to start-60*60_000L, "hour-end" to end-60*60_000L, "soon-end" to end-10*60_000L)
            .filter { it.second > now }
            .map { (kind,at) -> CachedReminder("plan:$group:$start:$end:$kind", at, start, end, kind, group) }
            .filter { reminderAllowed(it, schedule, status, preferences, now) }
    }
}

internal val CachedReminder.expiresAt: Long get() = at + (if (kind == "soon-end") 5 else 15) * 60_000L

internal fun reconcileReminders(previous: List<CachedReminder>, schedule: JSONObject?, status: JSONObject?,
    preferences: Map<String, Boolean>, now: Long, seen: (String) -> Boolean): List<CachedReminder> {
    val due = previous.filter { now >= it.at && now < it.expiresAt &&
        reminderAllowed(it, schedule, status, preferences, now) }
    return (due + cachedReminders(schedule, status, preferences, now)).distinctBy { it.id }.filterNot { seen(it.id) }
}
