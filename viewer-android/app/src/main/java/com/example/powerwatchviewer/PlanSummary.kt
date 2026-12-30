package com.example.powerwatchviewer

import org.json.JSONObject

data class PlanChange(val at: Long,val restoring: Boolean,val end: Long?=null,val verified: Boolean=true,val start: Long?=null)
/** Half-open UTC windows. Adjacent or overlapping outages have no switch between them. */
internal fun mergedOutageWindows(schedule: JSONObject): List<Pair<Long, Long>> {
    val intervals = schedule.optJSONArray("slots")?.objects().orEmpty().mapNotNull { row ->
        if (row.optString("status") != "ScheduleApplies") return@mapNotNull null
        val start = timestamp(row.optString("start_utc")) ?: return@mapNotNull null
        val end = timestamp(row.optString("end_utc")) ?: return@mapNotNull null
        if (end <= start) null else start to end
    }.sortedBy { it.first }
    val merged = mutableListOf<Pair<Long, Long>>()
    for ((start, end) in intervals) {
        val previous = merged.lastOrNull()
        if (previous != null && start <= previous.second)
            merged[merged.lastIndex] = previous.first to maxOf(previous.second, end)
        else merged += start to end
    }
    return merged
}

fun nextPlanChange(schedule: JSONObject?,now: Long,allowSaved: Boolean=false): PlanChange? {
    if(schedule==null)return null
    if(schedule.optString("state") !in (if(allowSaved)listOf("FRESH","STALE") else listOf("FRESH")))return null
    if (timestamp(schedule.optString("fetched_at")) == null) return null
    val verified = planIsFresh(schedule, now)
    if (!verified && !allowSaved) return null
    val next=mergedOutageWindows(schedule).firstOrNull { it.second>now }?:return null
    return if(next.first<=now)PlanChange(next.second,true,verified=verified,start=next.first) else PlanChange(next.first,false,next.second,verified,start=next.first)
}
fun countdown(at: Long,now: Long): String {
    val m=((at-now).coerceAtLeast(0)+59_999)/60_000
    return if(m>=60)"${m/60} год ${m%60} хв" else "$m хв"
}
