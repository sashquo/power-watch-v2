package com.example.powerwatchviewer

import org.json.JSONObject
import java.time.Instant

data class PlanChange(val at: Long,val restoring: Boolean,val end: Long?=null,val verified: Boolean=true,val start: Long?=null)
fun nextPlanChange(schedule: JSONObject?,now: Long,allowSaved: Boolean=false): PlanChange? {
    if(schedule==null)return null
    if(schedule?.optString("state") !in (if(allowSaved)listOf("FRESH","STALE") else listOf("FRESH")))return null
    val fetched=runCatching { Instant.parse(schedule.getString("fetched_at")).toEpochMilli() }.getOrNull()?:return null
    val verified=schedule?.optString("state")=="FRESH"&&now-fetched in 0 until 30*60_000
    if(!verified&&!allowSaved)return null
    val intervals=(schedule.optJSONArray("slots")?.objects()?:emptyList()).filter { it.optString("status")=="ScheduleApplies" }.mapNotNull {
        runCatching { Instant.parse(it.getString("start_utc")).toEpochMilli() to Instant.parse(it.getString("end_utc")).toEpochMilli() }.getOrNull()?.takeIf { p->p.second>p.first }
    }.sortedBy { it.first }
    val merged=mutableListOf<Pair<Long,Long>>()
    intervals.forEach { p->val last=merged.lastOrNull();if(last!=null&&p.first<=last.second)merged[merged.lastIndex]=last.first to maxOf(last.second,p.second) else merged.add(p) }
    val next=merged.firstOrNull { it.second>now }?:return null
    return if(next.first<=now)PlanChange(next.second,true,verified=verified,start=next.first) else PlanChange(next.first,false,next.second,verified,start=next.first)
}
fun countdown(at: Long,now: Long): String {
    val m=((at-now).coerceAtLeast(0)+59_999)/60_000
    return if(m>=60)"${m/60} год ${m%60} хв" else "$m хв"
}
