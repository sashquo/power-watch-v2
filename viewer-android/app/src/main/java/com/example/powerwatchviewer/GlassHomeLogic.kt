package com.example.powerwatchviewer

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

internal data class GlassEvent(val state: String, val at: Long?)
internal data class GlassForecast(val target: DaylightTarget?, val events: List<GlassEvent>) {
    fun pending(now: Long) = target?.let { now >= it.at } == true
    fun remainingFraction(now: Long) = target?.let { it.fraction(now)?.let { elapsed -> 1f - elapsed } }
}

internal fun glassPlanDay(schedule: JSONObject?, date: LocalDate, now: Long, cachedDay: JSONObject? = null): JSONObject =
    dayWithSchedule(null, schedule, date.toString(), now)
        ?: cachedDay?.takeIf { it.optString("date_local") == date.toString() }
            ?.let { graphicDay(it).put("schedule_verified", false) }
        ?: graphicDay(JSONObject().put("date_local", date.toString()))

internal fun glassPlanIntervals(day: JSONObject): List<ChartInterval> {
    val slots = day.optJSONArray("planned")?.objects().orEmpty().filter {
        it.optString("status", "ScheduleApplies") == "ScheduleApplies"
    }
    return when (day.optString("day_status")) {
        "NoOutages" -> chartIntervals(day, emptyList(), planned = true)
        "ScheduleApplies" -> {
            val intervals = chartIntervals(day, slots, planned = true)
            if (intervals.any { it.state == "POWER_OFF" }) intervals
            else chartIntervals(JSONObject(day.toString()).put("day_status", "UNKNOWN"), emptyList(), true)
        }
        else -> chartIntervals(day, emptyList(), planned = true)
    }
}

internal fun glassForecast(
    s: ViewerState, device: JSONObject?, now: Long, days: List<JSONObject>
): GlassForecast {
    val state = effectiveState(device, now)
    val nextState = if (state == "POWER_ON") "POWER_OFF" else "POWER_ON"
    val blank = GlassForecast(null, listOf(GlassEvent(nextState, null), GlassEvent(oppositePower(nextState), null)))
    if (!planIsFresh(s.schedule, now)) return blank
    val intervals = days.flatMap(::glassPlanIntervals)
    val transitions = intervals.zipWithNext().mapNotNull { (before, after) ->
        if (before.end == after.start && before.state != after.state &&
            before.state != "UNKNOWN" && after.state != "UNKNOWN"
        ) GlassEvent(after.state, after.start) else null
    }
    if (state == "UNKNOWN") {
        val first = transitions.firstOrNull { it.at!! > now } ?: return blank
        return GlassForecast(null, listOf(first, nextGlassEvent(first, intervals, transitions)))
    }
    val sameGroup = if (s.status?.has("sensor_schedule_group") == true) {
        s.status.optString("sensor_schedule_group") == s.group
    } else s.group == BuildConfig.DEFAULT_GROUP && s.status?.optJSONArray("devices")?.length() == 1
    if (!sameGroup) return blank
    val target = daylightTarget(s.schedule, device, s.timeline, now) ?: return blank
    if (target.at <= now) return blank.copy(target = target)
    val first = transitions.firstOrNull { it.at == target.at && it.state == nextState } ?: return blank
    return GlassForecast(target, listOf(first, nextGlassEvent(first, intervals, transitions)))
}

private fun nextGlassEvent(
    first: GlassEvent, intervals: List<ChartInterval>, transitions: List<GlassEvent>
): GlassEvent {
    val endOfKnownPlan = intervals.firstOrNull { it.start >= first.at!! && it.state == "UNKNOWN" }?.start
    val next = transitions.firstOrNull {
        it.at!! > first.at!! && (endOfKnownPlan == null || it.at < endOfKnownPlan)
    }
    return next ?: GlassEvent(oppositePower(first.state), null)
}

private fun oppositePower(state: String) = if (state == "POWER_ON") "POWER_OFF" else "POWER_ON"

internal data class GlassComparison(val extraLight: Double, val extraOutage: Double)

internal fun glassComparison(
    day: JSONObject?, plan: JSONObject, now: Long
): GlassComparison? {
    if (day?.optString("date_local") != plan.optString("date_local")) return null
    val planned = glassPlanIntervals(plan).filter { it.state != "UNKNOWN" }
    if (planned.isEmpty()) return null
    val actual = chartIntervals(graphicDay(day), day.optJSONArray("segments")?.objects().orEmpty(), planned = false)
        .filter { it.state in listOf("POWER_ON", "POWER_OFF") && it.start < now }
    if (actual.isEmpty()) return null
    fun overlap(measuredState: String, plannedState: String) = actual.filter { it.state == measuredState }.sumOf { sensor ->
        planned.filter { it.state == plannedState }.sumOf { slot ->
            (minOf(sensor.end, slot.end, now) - maxOf(sensor.start, slot.start)).coerceAtLeast(0)
        }
    } / 60000.0
    return GlassComparison(overlap("POWER_ON", "POWER_OFF"), overlap("POWER_OFF", "POWER_ON"))
}

internal fun glassBoundaryTicks(day: JSONObject, intervals: List<ChartInterval>): List<AxisTick> {
    val date = day.getString("date_local")
    val boundaries = intervals.zipWithNext().filter { (before, after) -> before.state != after.state }.map { it.first.end }
    return (boundaries + listOf(timestamp(day.getString("start"))!!, timestamp(day.getString("end"))!!))
        .distinct()
        .map { at -> AxisTick(at, intervalClock(Instant.ofEpochMilli(at).toString(), date)) }
        .groupBy { it.label }
        .flatMap { (_, ticks) ->
            if (ticks.size == 1) ticks else ticks.map {
                it.copy(label = it.label + " " + Instant.ofEpochMilli(it.at).atZone(Kyiv).offset)
            }
        }.sortedBy { it.at }
}
