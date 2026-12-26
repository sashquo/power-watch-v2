package com.example.powerwatchviewer

import org.json.JSONObject
import java.time.Instant

internal data class HomeDayBaseline(val plan: JSONObject, val firstPublicationFallback: Boolean)

internal data class HomeDaySummary(
    val initialOutageMs: Long?,
    val firstPublicationFallback: Boolean,
    val actualOutageMs: Long?,
    val unmeasuredMs: Long,
    val remainingLightMs: Long?,
    val remainingOutageMs: Long?
)

internal fun homeDaySummary(
    day: DashboardDay,
    currentPlan: JSONObject,
    baseline: HomeDayBaseline?
): HomeDaySummary {
    val initialOutage = baseline?.plan?.let { plan ->
        confirmedPlanIntervals(day, plan)?.duration("POWER_OFF", day.start, day.end)
    }
    val current = currentPlan.takeIf { plan ->
        val checked = timestamp(plan.optString("schedule_checked_at"))
        plan.optBoolean("schedule_verified") && checked != null && day.now - checked in 0 until 30 * 60_000L
    }?.let { confirmedPlanIntervals(day, it) }
    val observationCutoff = (timestamp(day.frame.optString("measured_until")) ?: day.now)
        .coerceIn(day.start, day.now)
    val actualOutage = day.actual.duration("POWER_OFF", day.start, observationCutoff)
    val measured = actualOutage + day.actual.duration("POWER_ON", day.start, observationCutoff)
    return HomeDaySummary(
        initialOutageMs = initialOutage,
        firstPublicationFallback = initialOutage != null && baseline?.firstPublicationFallback == true,
        actualOutageMs = actualOutage.takeIf { measured > 0 },
        unmeasuredMs = (day.elapsed - measured).coerceAtLeast(0),
        remainingLightMs = current?.duration("POWER_ON", day.now, day.end),
        remainingOutageMs = current?.duration("POWER_OFF", day.now, day.end)
    )
}

private fun confirmedPlanIntervals(day: DashboardDay, plan: JSONObject): List<ChartInterval>? {
    if (plan.optString("date_local") != day.date.toString()) return null
    val status = plan.optString("day_status")
    if (status !in listOf("ScheduleApplies", "NoOutages")) return null
    val slots = plan.optJSONArray("planned")
    if (plan.has("planned") && slots == null) return null
    if (status == "NoOutages" && (slots?.length() ?: 0) > 0) return null
    for (index in 0 until (slots?.length() ?: 0)) {
        val slot = slots?.optJSONObject(index) ?: return null
        val start = timestamp(slot.optString("start_utc")) ?: return null
        val end = timestamp(slot.optString("end_utc")) ?: return null
        if (slot.optString("status", status) != "ScheduleApplies" || end <= start) return null
    }
    val frame = JSONObject(plan.toString())
        .put("start", Instant.ofEpochMilli(day.start).toString())
        .put("end", Instant.ofEpochMilli(day.end).toString())
    return homePlanIntervals(frame).takeIf { intervals -> intervals.none { it.state == "UNKNOWN" } }
}

private fun List<ChartInterval>.duration(state: String, from: Long, to: Long): Long =
    filter { it.state == state }.sumOf { (minOf(it.end, to) - maxOf(it.start, from)).coerceAtLeast(0) }
