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
    val devices=status.optJSONArray("devices")?.objects()?:return null
    if(devices.size!=1)return null
    val d=devices.single();val state=d.optString("last_known_state")
    if(state !in listOf("POWER_ON","POWER_OFF")||d.optString("effective_state",state)!=state)return null
    val observed=runCatching {Instant.parse(d.getString("last_observed_at")).toEpochMilli()}.getOrNull()?:return null
    return state.takeIf {now-observed in 0..15*60_000L}
}
fun reminderAllowed(r: CachedReminder,schedule: JSONObject?,status: JSONObject?,preferences: Map<String,Boolean>,now: Long): Boolean {
    val start=r.kind=="hour-start"
    if(r.kind !in listOf("hour-start","hour-end","soon-end")||(if(start)r.start else r.end)<=now)return false
    if(preferences[if(start)"planned_start" else "planned_end"]==false)return false
    if(freshSensor(status,r.group,now)!=(if(start)"POWER_ON" else "POWER_OFF"))return false
    return cachedWindows(schedule,now).any {it.first==r.start&&it.second==r.end}&&schedule?.optString("group")==r.group
}
fun restoredDuring(status: JSONObject?,group: String,start: Long,end: Long): Boolean {
    if(group!=BuildConfig.DEFAULT_GROUP)return false
    val devices=status?.optJSONArray("devices")?.objects()?:return false
    if(devices.size!=1)return false
    val d=devices.single()
    val at=runCatching {Instant.parse(d.getString("last_confirmed_restoration_at")).toEpochMilli()}.getOrNull()?:return false
    return d.optString("last_known_state",d.optString("effective_state"))=="POWER_ON"&&at in start until end
}
private fun cachedWindows(schedule: JSONObject?,now: Long): List<Pair<Long,Long>> {
    if(schedule==null||schedule.optString("state") !in listOf("FRESH","STALE"))return emptyList()
    val checked=runCatching {Instant.parse(schedule.getString("fetched_at")).toEpochMilli()}.getOrNull()?:return emptyList()
    if(now-checked !in 0..48*60*60_000L)return emptyList()
    val group=schedule.optString("group");if(!group.matches(Regex("[0-9]{1,2}\\.[0-9]")))return emptyList()
    val windows=(schedule.optJSONArray("slots")?.objects()?:emptyList()).filter {it.optString("status")=="ScheduleApplies"}.mapNotNull {s->
        runCatching {Instant.parse(s.getString("start_utc")).toEpochMilli() to Instant.parse(s.getString("end_utc")).toEpochMilli()}.getOrNull()?.takeIf {it.second>it.first}
    }.sortedBy {it.first}
    val merged=mutableListOf<Pair<Long,Long>>()
    windows.forEach {w->val p=merged.lastOrNull();if(p!=null&&w.first<=p.second)merged[merged.lastIndex]=p.first to maxOf(p.second,w.second) else merged.add(w)}
    return merged
}
fun cachedReminders(schedule: JSONObject?,status: JSONObject?,preferences: Map<String,Boolean>,now: Long): List<CachedReminder> {
    val group=schedule?.optString("group")?:return emptyList()
    val merged=cachedWindows(schedule,now)
    return merged.flatMap {(start,end)->
        listOf(Triple("hour-start",start-60*60_000L,true),Triple("hour-end",end-60*60_000L,true),Triple("soon-end",end-10*60_000L,true)).filter {it.second>now}.map {(kind,at,_)->CachedReminder("plan:$group:$start:$end:$kind",at,start,end,kind,group)}.filter {reminderAllowed(it,schedule,status,preferences,now)}
    }
}
