package com.example.powerwatchviewer

import org.json.JSONObject
import java.time.Instant

data class StoryPeriod(val start: Long,val end: Long,val state: String,val planned: Boolean,val item: JSONObject)
fun dayStory(day: JSONObject,now: Long): List<StoryPeriod> {
    val past=chartIntervals(day,day.optJSONArray("segments")?.objects().orEmpty(),false).mapNotNull {
        val end=minOf(it.end,now)
        if(end<=it.start)null else StoryPeriod(it.start,end,it.state,false,it.item)
    }
    val future=chartIntervals(day,day.optJSONArray("planned")?.objects().orEmpty(),true).mapNotNull {
        val start=maxOf(it.start,now)
        if(it.end<=start)null else StoryPeriod(start,it.end,it.state,true,it.item)
    }
    return past+future
}
fun dayPlanPeriods(day: JSONObject,after: Long?=null): List<StoryPeriod> =
    chartIntervals(day,day.optJSONArray("planned")?.objects().orEmpty(),true)
        .filter {it.state!="UNKNOWN"&&(after==null||it.end>after)}
        .map {StoryPeriod(it.start,it.end,it.state,true,it.item)}

/** The published plan can render while the device timeline is still loading. */
fun dayWithSchedule(timeline: JSONObject?,schedule: JSONObject?,date: String,now: Long): JSONObject? {
    val day=displayTimeline(timeline,now)?.takeIf {it.optString("date_local")==date}
    if(day!=null&&day.optString("day_status") in listOf("ScheduleApplies","NoOutages","WaitingForSchedule","EmergencyShutdowns"))return day
    val published=schedule?.optJSONArray("days")?.objects()?.find {it.optString("date_local")==date}?:return day
    val status=published.optString("status")
    val fresh=planIsFresh(schedule,now)
    val view=graphicDay(JSONObject(day?.toString()?:"{}").put("date_local",date))
    val start=timestamp(view.optString("start"))!!
    val end=timestamp(view.optString("end"))!!
    val slots=schedule.optJSONArray("slots")?.objects().orEmpty().filter {
        val a=timestamp(it.optString("start_utc"));val b=timestamp(it.optString("end_utc"))
        a!=null&&b!=null&&a<end&&b>start&&b>a
    }
    return view.put("day_status",status).put("schedule_state",if(fresh)status else "STALE")
        .put("schedule_verified",fresh).put("schedule_checked_at",schedule.optString("fetched_at"))
        .put("plan_basis",if(status in listOf("ScheduleApplies","NoOutages"))if(fresh)"current" else "saved" else "none")
        .put("planned",org.json.JSONArray(slots))
}
data class PeriodTrend(val current: Double,val previous: Double,val currentDays: Int,val previousDays: Int) {val delta get()=current-previous}
fun periodTrend(current: JSONObject?,previous: JSONObject?,reference: String=today()): PeriodTrend? {
    fun fullDays(data: JSONObject?)=data?.optJSONArray("days")?.objects().orEmpty().filter {d->
        val duration=runCatching {(Instant.parse(d.getString("end")).toEpochMilli()-Instant.parse(d.getString("start")).toEpochMilli())/60000.0}.getOrNull()
        d.optString("date_local")<reference&&duration!=null&&duration>0&&(d.nullableNumber("observed_minutes")?:0.0)>=duration-0.01&&d.nullableNumber("actual_outage_minutes")!=null
    }
    val a=fullDays(current);val b=fullDays(previous)
    if(a.isEmpty()||b.isEmpty())return null
    return PeriodTrend(a.map {it.getDouble("actual_outage_minutes")}.average(),b.map {it.getDouble("actual_outage_minutes")}.average(),a.size,b.size)
}
fun shortDuration(value: Double?): String=value?.toInt()?.let {if(it>=60)"${it/60}:${(it%60).toString().padStart(2,'0')}" else "${it}хв"}?:"—"

fun planIsFresh(schedule: JSONObject?, now: Long): Boolean {
    if (schedule?.optString("state") != "FRESH") return false
    if (!schedule.isNull("source_error") && schedule.optString("source_error").isNotBlank()) return false
    val fetched = timestamp(schedule.optString("fetched_at")) ?: return false
    return now - fetched in 0 until 30 * 60_000L
}
