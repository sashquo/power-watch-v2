package com.example.powerwatchviewer

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs

data class HomeTimelinePiece(val start: Long,val end: Long,val state: String,val planned: Boolean)

/** Past is measured telemetry; future is a separate, explicitly patterned plan. */
fun homeTimeline(day: JSONObject,now: Long): List<HomeTimelinePiece> {
    val view=graphicDay(day)
    return dayStory(view,now).map {HomeTimelinePiece(it.start,it.end,it.state,it.planned)}
}

fun measuredDuration(day: JSONObject): Double? {
    val value=day.nullableNumber("actual_outage_minutes")?.takeIf {it.isFinite()&&it>=0}?:return null
    if(day.has("observed_minutes")&&(day.nullableNumber("observed_minutes")?:0.0)<=0)return null
    return value
}

fun measurementComplete(day: JSONObject,reference: String=today()): Boolean {
    if(day.optString("date_local")>=reference||measuredDuration(day)==null)return false
    val view=runCatching {graphicDay(day)}.getOrNull()?:return false
    val length=(timestamp(view.optString("end"))!!-timestamp(view.optString("start"))!!)/60000.0
    return length>0&&(day.nullableNumber("observed_minutes")?:0.0)>=length-.01&&(day.nullableNumber("unknown_minutes")?:0.0)<=.01
}

fun durationClock(value: Double?): String=value?.takeIf {it.isFinite()&&it>=0}?.toInt()?.let {"${it/60}:${(it%60).toString().padStart(2,'0')}"}?:"—"
fun signedMinutes(value: Double): String=(if(value>0)"+" else if(value<0)"−" else "")+minutes(abs(value))

fun matchesViewerGroup(change: JSONObject,group: String): Boolean =
    change.optString("group").let {it.isBlank()||it=="null"||it==group}

fun plannedOutageEvidence(plan: List<ChartInterval>,actual: List<ChartInterval>,now: Long): List<ChartInterval> =
    agendaPeriods(plan,actual).filter {it.left.state=="POWER_OFF"}.flatMap {p->
        val observedEnd=minOf(p.end,now)
        val measured=if(p.start<observedEnd)listOf(p.right.copy(start=p.start,end=observedEnd)) else emptyList()
        if(observedEnd<p.end)measured+p.right.copy(start=maxOf(p.start,now),end=p.end,state="UNKNOWN") else measured
    }

fun changedSchedulePeriods(before: List<ChartInterval>,after: List<ChartInterval>): List<AgendaPeriod> =
    agendaPeriods(before,after).filter {it.left.state!=it.right.state&&it.left.state!="UNKNOWN"&&it.right.state!="UNKNOWN"}

/** A partial day cannot be reported as an improvement over a complete planned day. */
fun completeDayDelta(day: JSONObject,reference: String=today()): Double? {
    if(!measurementComplete(day,reference))return null
    val plan=day.nullableNumber("planned_outage_minutes")?.takeIf {it.isFinite()&&it>=0}?:return null
    return measuredDuration(day)!!-plan
}

data class ChangeDateGroup(val date: String,val changes: List<JSONObject>,val delta: Double?)
fun changeDateGroups(changes: List<JSONObject>): List<ChangeDateGroup> = changes
    .distinctBy {it.optString("id").ifBlank {it.toString()}}
    .sortedByDescending {timestamp(it.optString("detected_at"))?:Long.MIN_VALUE}
    .groupBy {runCatching {Instant.parse(it.getString("detected_at")).atZone(Kyiv).toLocalDate().toString()}.getOrDefault("")}
    .map {(date,items)->ChangeDateGroup(date,items,changeGroupDelta(items))}

/** Net change is shown only for a continuous chain of versions of a single day. */
fun changeGroupDelta(changes: List<JSONObject>): Double? {
    val ordered=changes.sortedBy {timestamp(it.optString("detected_at"))?:Long.MIN_VALUE}
    val days=ordered.flatMap {it.optJSONArray("days")?.objects().orEmpty()}
    if(days.isEmpty()||days.map {it.optString("date_local")}.distinct().size!=1)return null
    fun snapshot(value: JSONObject?): List<Pair<Long,Long>>? {
        if(value?.optString("status") !in listOf("ScheduleApplies","NoOutages"))return null
        val date=runCatching {LocalDate.parse(days.first().getString("date_local"))}.getOrNull()?:return null
        val start=date.atStartOfDay(Kyiv).toInstant().toEpochMilli();val end=date.plusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()
        val slots=value!!.optJSONArray("slots")?.objects().orEmpty()
        val parsed=slots.map {slot->
            val a=timestamp(slot.optString("start_utc"))?:return null
            val b=timestamp(slot.optString("end_utc"))?:return null
            if(b<=a)return null
            maxOf(a,start) to minOf(b,end)
        }.filter {it.second>it.first}.sortedBy {it.first}
        val merged=mutableListOf<Pair<Long,Long>>()
        parsed.forEach {p->val last=merged.lastOrNull();if(last!=null&&p.first<=last.second)merged[merged.lastIndex]=last.first to maxOf(last.second,p.second) else merged+=p}
        return merged
    }
    var first: List<Pair<Long,Long>>?=null;var last: List<Pair<Long,Long>>?=null;var compared=false
    for(day in days) {
        val before=snapshot(day.optJSONObject("before"));val after=snapshot(day.optJSONObject("after"))?:return null
        if(last==null){first=before?:after;last=after;if(before!=null)compared=true}
        else {if(before==null||before!=last)return null;last=after;compared=true}
    }
    if(!compared)return null
    fun total(items: List<Pair<Long,Long>>)=items.sumOf {(it.second-it.first)/60000.0}
    return total(last!!)-total(first!!)
}
