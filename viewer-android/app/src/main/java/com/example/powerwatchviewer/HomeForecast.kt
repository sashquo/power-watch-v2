package com.example.powerwatchviewer

import org.json.JSONObject
import java.time.LocalDate

internal data class PlannedPowerEvent(val state: String, val at: Long?)
internal data class HomeForecast(val target: DaylightTarget?, val events: List<PlannedPowerEvent>)

internal fun homePlanDay(schedule: JSONObject?, date: LocalDate, now: Long, cachedDay: JSONObject? = null): JSONObject {
    val supplied = dayWithSchedule(null, schedule, date.toString(), now)
    if (supplied != null) return supplied
    return cachedDay?.takeIf {
        it.optString("date_local") == date.toString() &&
            it.optString("day_status") in listOf("ScheduleApplies", "NoOutages")
    }
        ?.let { graphicDay(it).put("schedule_verified", false) }
        ?: graphicDay(JSONObject().put("date_local", date.toString()))
}

internal fun homePlanIntervals(day: JSONObject): List<ChartInterval> {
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

internal fun homeForecast(
    s: ViewerState, device: JSONObject?, now: Long, days: List<JSONObject>
): HomeForecast {
    val state = effectiveState(device, now)
    val nextState = if (state == "POWER_ON") "POWER_OFF" else "POWER_ON"
    val blank = HomeForecast(null, listOf(PlannedPowerEvent(nextState, null), PlannedPowerEvent(oppositePower(nextState), null)))
    if (!planIsFresh(suppressConflictingPlan(s.schedule, s.status, now), now)) return blank
    val intervals = days.flatMap(::homePlanIntervals)
    val transitions = intervals.zipWithNext().mapNotNull { (before, after) ->
        if (before.end == after.start && before.state != after.state &&
            before.state != "UNKNOWN" && after.state != "UNKNOWN"
        ) PlannedPowerEvent(after.state, after.start) else null
    }
    if (state == "UNKNOWN") {
        val first = transitions.firstOrNull { it.at!! > now } ?: return blank
        return HomeForecast(null, listOf(first, nextPowerEvent(first, intervals, transitions)))
    }
    val sameGroup = if (s.status?.has("sensor_schedule_group") == true) {
        s.status.optString("sensor_schedule_group") == s.group
    } else s.group == BuildConfig.DEFAULT_GROUP && s.status?.optJSONArray("devices")?.length() == 1
    if (!sameGroup) return blank
    val target = daylightTarget(s.schedule, device, s.timeline, now) ?: return blank
    if (target.at <= now) {
        val first = transitions.firstOrNull { it.at!! > now } ?: return blank.copy(target = target)
        return HomeForecast(target, listOf(first, nextPowerEvent(first, intervals, transitions)))
    }
    val first = transitions.firstOrNull { it.at == target.at && it.state == nextState } ?: return blank
    return HomeForecast(target, listOf(first, nextPowerEvent(first, intervals, transitions)))
}

private fun nextPowerEvent(
    first: PlannedPowerEvent, intervals: List<ChartInterval>, transitions: List<PlannedPowerEvent>
): PlannedPowerEvent {
    val endOfKnownPlan = intervals.firstOrNull { it.start >= first.at!! && it.state == "UNKNOWN" }?.start
    val next = transitions.firstOrNull {
        it.at!! > first.at!! && (endOfKnownPlan == null || it.at < endOfKnownPlan)
    }
    return next ?: PlannedPowerEvent(oppositePower(first.state), null)
}

private fun oppositePower(state: String) = if (state == "POWER_ON") "POWER_OFF" else "POWER_ON"
