package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs

private const val MINUTE_MS = 60_000L
private val changeId = Regex("[a-zA-Z0-9-]{1,80}")
private fun studioPower(value: String) = when (value) {
    "POWER_ON" -> "on"
    "POWER_OFF" -> "off"
    else -> "unknown"
}

private fun civilMinute(time: Long) = Instant.ofEpochMilli(time).atZone(Kyiv).toLocalTime().toSecondOfDay() / 60

/** Project only display fields. Never pass a device, a location, raw API JSON or a session to the page. */
internal fun studioDay(state: ViewerState, now: Long): JSONObject {
    val date = Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate()
    val devices = state.status?.optJSONArray("devices")?.objects().orEmpty()
    val device = devices.firstOrNull { state.deviceId.isNotBlank() && it.optString("device_id") == state.deviceId }
    // A backup-powered Sensor suspends its observations. Neither a plan nor EcoFlow can fill that gap.
    val power = studioPower(effectiveState(device, now))
    val status = when (power) {
        "on" -> listOf("Світло", "є")
        "off" -> listOf("Світла", "немає")
        else -> listOf("Немає", "даних")
    }
    val sameGroup = if (state.status?.has("sensor_schedule_group") == true) {
        !state.status.isNull("sensor_schedule_group") && state.status.optString("sensor_schedule_group") == state.group
    } else state.group == BuildConfig.DEFAULT_GROUP && devices.size == 1
    val schedule = state.schedule?.takeIf { matchesViewerGroup(it, state.group) }
    val plans = listOf(date, date.plusDays(1)).map { homePlanDay(schedule, it, now) }
    val today = plans.first()
    val verified = today.optBoolean("schedule_verified") && homePlanIntervals(today).all { it.state != "UNKNOWN" }
    val timeline = state.timeline?.takeIf {
        it.optString("date_local") == date.toString() && state.deviceId.isNotBlank() &&
            (!it.has("device_id") || it.optString("device_id") == state.deviceId)
    }?.boundedTimeline(now)
    val day = dashboardDay(today, timeline, device, now)
    val forecast = if (verified) {
        val scoped = state.copy(schedule = schedule, timeline = timeline?.let { day.frame })
        homeForecast(scoped, device, now, plans)
    } else null
    val target = forecast?.target?.takeIf { sameGroup }
    val upcoming = target?.at?.takeIf { it > now }
    val events = forecast?.events.orEmpty().takeIf { rows -> rows.any { it.at != null } }.orEmpty()
    fun checkedAt(iso: String?) = timestamp(iso)?.takeIf { it <= now }?.let { plannerTime(it, date.toString()) }
    return JSONObject()
        .put("state", power).put("status", JSONArray(status)).put("now", civilMinute(now))
        .put("volts", JSONObject.NULL).put("hz", JSONObject.NULL)
        .put("actual", day.arcs(day.actual)).put("plan", if (verified) day.arcs(day.planned) else JSONArray())
        .put("history", day.history()).put("schedule", verified)
        .put("events", JSONArray(events.map { it.asStudioEvent(day) }))
        .put("eta", upcoming?.let { minutesUntil(it, now) } ?: JSONObject.NULL)
        .put("etaClock", upcoming?.let { localTime(Instant.ofEpochMilli(it).toString()) } ?: JSONObject.NULL)
        .put("delay", target?.takeIf { it.late }?.let { ((now - it.at) / MINUTE_MS).coerceAtLeast(1) } ?: JSONObject.NULL)
        .put("awaitingSensor", target?.awaitingSensor == true)
        .put("stats", day.elapsedStats(today, verified, sameGroup))
        .put("changes", studioChanges(state, date, now))
        .put("sensorTime", checkedAt(device?.optString("last_observed_at")) ?: JSONObject.NULL)
        .put("scheduleTime", checkedAt(schedule?.optString("fetched_at") ?: timeline?.optString("schedule_checked_at")) ?: JSONObject.NULL)
}

private fun minutesUntil(at: Long, now: Long) = (at - now + MINUTE_MS - 1) / MINUTE_MS

private fun PlannedPowerEvent.asStudioEvent(day: DashboardDay): JSONObject {
    val clock = at?.let { localTime(Instant.ofEpochMilli(it).toString()) } ?: "—"
    val sub = at?.let { "через " + dashboardDuration(minutesUntil(it, day.now) * MINUTE_MS) }.orEmpty()
    return JSONObject().put("kind", studioPower(state)).put("time", clock).put("sub", sub)
        .put("label", if (state == "POWER_ON") "Відновлення" else "Вимкнення")
        .put("tomorrow", at != null && at >= day.end)
}

// Do not allow stale cached segments to extend the last measurement, even if a timestamp is in the future.
private fun JSONObject.boundedTimeline(now: Long): JSONObject {
    val cutoff = minOf(timestamp(optString("measured_until")) ?: now, now)
    val rows = optJSONArray("segments")?.objects().orEmpty().mapNotNull { segment ->
        val start = timestamp(segment.optString("start")) ?: return@mapNotNull null
        val end = timestamp(segment.optString("end")) ?: return@mapNotNull null
        if (start >= minOf(cutoff, end)) return@mapNotNull null
        if (end <= cutoff) segment else JSONObject(segment.toString()).put("end", Instant.ofEpochMilli(cutoff).toString())
    }
    return JSONObject(toString()).put("segments", JSONArray(rows))
}

/**
 * v17 has a fixed 24-hour clock. Leave the skipped hour empty in spring. On the autumn fold use
 * the first 03:00 until the second starts, then the second. Totals and history always use UTC spans.
 */
private fun DashboardDay.arcs(intervals: List<ChartInterval>): JSONArray {
    val result = JSONArray()
    val transition = Kyiv.rules.nextTransition(Instant.ofEpochMilli(start))?.takeIf { it.instant.toEpochMilli() < end }

    fun arc(a: Int, b: Int, state: String) {
        if (b > a) result.put(JSONArray().put(a).put(b).put(studioPower(state)))
    }
    for (interval in intervals) {
        val a = civilMinute(interval.start)
        val b = if (interval.end == end) 1440 else civilMinute(interval.end)
        if (transition == null) {
            arc(a, b, interval.state)
            continue
        }
        val at = transition.instant.toEpochMilli()
        val before = transition.dateTimeBefore.toLocalTime().toSecondOfDay() / 60
        val after = transition.dateTimeAfter.toLocalTime().toSecondOfDay() / 60
        if (interval.start < at) {
            val limit = if (transition.isOverlap && now >= at) after else before
            arc(a, if (interval.end >= at) limit else minOf(limit, b), interval.state)
        }
        if (interval.end > at) {
            val floor = if (transition.isOverlap && now < at) before else after
            arc(if (interval.start <= at) floor else maxOf(a, floor), b, interval.state)
        }
    }
    return result
}

private fun DashboardDay.history(): JSONArray {
    if (!hasMeasurements) return JSONArray()
    fun clock(at: Long) = intervalClock(Instant.ofEpochMilli(at).toString(), date.toString())
    val rows = actual.asReversed().filterNot { run != null && it.state == "UNKNOWN" && it.start >= run.end }
    return JSONArray(rows.map { period ->
        val duration = period.end - period.start
        val active = active(period)
        JSONObject().put("start", period.start).put("from", clock(period.start))
            .put("to", if (active) "зараз" else clock(period.end)).put("active", active)
            .put("dur", dashboardDuration(duration)).put("min", duration / MINUTE_MS.toDouble())
            .put("s", studioPower(period.state))
    })
}

private fun DashboardDay.elapsedStats(plan: JSONObject, verified: Boolean, sameGroup: Boolean): JSONObject {
    val slots = homePlanIntervals(plan)
    // A heartbeat can lag the wall clock. Compare only when every completed minute is covered.
    val comparable = sameGroup && hasMeasurements && actual.none {
        studioPower(it.state) == "unknown" && it.start < now - now % MINUTE_MS
    }
    fun row(state: String, duration: Long): JSONObject {
        val actualMinutes = (duration / MINUTE_MS).takeIf { hasMeasurements }
        val planned = slots.filter { it.state == state }.sumOf { (minOf(it.end, now) - it.start).coerceAtLeast(0) }
        val plannedMinutes = (planned / MINUTE_MS).takeIf { verified }
        val diff = if (comparable && actualMinutes != null && plannedMinutes != null) actualMinutes - plannedMinutes else null
        return JSONObject().put("actual", actualMinutes ?: JSONObject.NULL)
            .put("planned", plannedMinutes ?: JSONObject.NULL).put("diff", diff ?: JSONObject.NULL)
    }
    return JSONObject().put("on", row("POWER_ON", light)).put("off", row("POWER_OFF", outage))
}

private fun studioChanges(state: ViewerState, date: LocalDate, now: Long): JSONArray {
    val changes = state.changes.filter { change ->
        !change.isNull("id") && change.optString("id").matches(changeId) &&
            (timestamp(change.optString("detected_at")) ?: Long.MAX_VALUE) <= now
    }
    val selected = dashboardScheduleUpdates(changes, state.group, state.scheduleThreshold, date)
    return JSONArray(selected.flatMap { revision ->
        val change = changes.first { it.optString("id") == revision.id }
        val day = change.getJSONArray("days").objects().first { it.optString("date_local") == revision.date.toString() }
        day.getJSONArray("changes").objects().mapNotNull { edit ->
            val single = JSONObject().put("changes", JSONArray().put(edit))
            if (!changeSubstantive(JSONObject().put("days", JSONArray().put(single)), state.scheduleThreshold)) null
            else changeRow(edit, revision, date)
        }
    })
}

private fun changeRow(edit: JSONObject, revision: DashboardScheduleUpdate, today: LocalDate): JSONObject? {
    fun bounds(key: String): List<Pair<Long, Long>> = edit.optJSONArray(key)?.objects().orEmpty().mapNotNull {
        val start = timestamp(it.optString("start_utc")) ?: return@mapNotNull null
        val end = timestamp(it.optString("end_utc")) ?: return@mapNotNull null
        (start to end).takeIf { start < end }
    }
    fun label(slots: List<Pair<Long, Long>>) = scheduleWindowLabels(revision.date, slots)
        .joinToString("\n") { it.full }.ifBlank { "—" }
    fun duration(slots: List<Pair<Long, Long>>) = slots.sumOf { it.second - it.first }
    val before = bounds("before")
    val after = bounds("after")
    if (before == after || edit.optString("type") in listOf("published", "status")) return null
    val delta = duration(after) - duration(before)
    val shift = delta == 0L && before.size == 1 && after.size == 1
    val amount = if (shift) after.single().first - before.single().first else delta
    val diff = if (amount == 0L) "зміна" else (if (shift) "зсув " else "") +
        (if (amount < 0) "−" else "+") + dashboardDuration(abs(amount))
    val kind = when {
        delta < 0 -> "good"
        delta > 0 -> "bad"
        else -> "shift"
    }
    return JSONObject().put("id", revision.id).put("tomorrow", revision.date != today)
        .put("was", label(before)).put("now", label(after)).put("kind", kind).put("diff", diff)
}
