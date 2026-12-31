package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToLong

private const val MINUTE_MS = 60_000L
private val changeId = Regex("[a-zA-Z0-9-]{1,80}")
private fun studioPower(value: String) = when (value) {
    "POWER_ON" -> "on"
    "POWER_OFF" -> "off"
    else -> "unknown"
}

private fun civilMinute(time: Long) = Instant.ofEpochMilli(time).atZone(Kyiv).toLocalTime().toSecondOfDay() / 60

// An accessory can draw power from the battery even on mains. Only use
// the AC bit from this fresh HID sample, independently of battery direction.
internal fun studioAcInput(energy: JSONObject, now: Long): Boolean? {
    if (energy.opt("fresh") != true) return null
    val current = energy.optJSONObject("current") ?: return null
    if (current.opt("online") != true || current.opt("hid_ok") != true) return null
    val observed = timestamp(current.optString("observed_at")) ?: return null
    val ttl = energy.optLong("fresh_for_s")
    val sampleClock = now + energy.optLong("clockOffsetMs").coerceIn(-3_000, 3_000)
    if (ttl !in 1L..150L || sampleClock - observed !in 0L..(ttl * 1000L)) return null
    return current.opt("ac_present") as? Boolean
}

private fun ViewerState.todayTimeline(date: LocalDate) = timeline?.takeIf {
    it.optString("date_local") == date.toString() && deviceId.isNotBlank() &&
        (!it.has("device_id") || it.optString("device_id") == deviceId)
}

// Only the display adapter can use archived hours during an emergency.
// Never mutate the cached plan, timeline, reminders or Sensor facts.
private fun emergencyReference(schedule: JSONObject, group: String, date: LocalDate, now: Long): JSONArray? {
    if (group.isBlank() || schedule.optString("group") != group) return null
    val reference = schedule.optJSONArray("reference_days")?.objects()?.singleOrNull {
        it.optString("date_local") == date.toString() && it.optString("status") == "ScheduleApplies"
    } ?: return null
    val checked = timestamp(reference.optString("fetched_at")) ?: return null
    if (checked !in date.minusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()..now) return null
    val slots = reference.optJSONArray("slots") ?: return null
    if (slots.length() !in 1..48) return null
    var previous = date.atStartOfDay(Kyiv).toInstant().toEpochMilli()
    val end = date.plusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()
    for (i in 0 until slots.length()) {
        val slot = slots.optJSONObject(i) ?: return null
        val a = timestamp(slot.optString("start_utc")) ?: return null
        val b = timestamp(slot.optString("end_utc")) ?: return null
        if (a < previous || b <= a || b > end || slot.optString("status") != "ScheduleApplies" ||
            !slot.optString("id").startsWith("$group:$date:") || slot.optString("date_local") != date.toString()) return null
        previous = b
    }
    return slots
}

// The clock and the upcoming event cards must use the same two civil days.
// A timeline can supply saved hours, but never supersede a newer explicit bulletin.
internal fun studioPlans(state: ViewerState, date: LocalDate, now: Long): List<JSONObject> {
    val schedule = suppressConflictingPlan(state.schedule, state.status, now)?.takeIf { matchesViewerGroup(it, state.group) }
    val cached = state.todayTimeline(date)?.takeIf {
        (state.schedule == null || schedule != null) && matchesViewerGroup(it, state.group)
    }
    return listOf(date, date.plusDays(1)).map { day ->
        val frame = homePlanDay(schedule, day, now, cached)
        val checked = timestamp(frame.optString("schedule_fetched_at"))
            ?: timestamp(frame.optString("schedule_checked_at"))
        val earliest = day.minusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()
        val status = frame.optString("day_status")
        val known = when (status) {
            "ScheduleApplies" -> homePlanIntervals(frame).any { it.state == "POWER_OFF" }
            "NoOutages" -> frame.optJSONArray("planned")?.length() == 0
            "WaitingForSchedule", "EmergencyShutdowns" -> true
            else -> false
        }
        if (checked == null || checked !in earliest..now || !known) {
            homePlanDay(null, day, now)
        } else {
            if (schedule?.isNull("source_error") == false && schedule.optString("source_error").isNotBlank()) {
                frame.put("schedule_verified", false)
            }
            val emergency = status == "EmergencyShutdowns" ||
                (day == date && schedule?.optString("source_error") == "yasno_emergency")
            if (emergency && schedule != null) {
                val slots = emergencyReference(schedule, state.group, day, now)
                    ?: frame.optJSONArray("planned")?.takeIf { status == "ScheduleApplies" }
                if (slots != null && slots.length() > 0) {
                    frame.put("day_status", "ScheduleApplies").put("planned", slots)
                        .put("schedule_verified", false).put("studio_reference", true)
                }
            }
            frame
        }
    }
}

private fun JSONObject.knownHours() = optString("day_status") in listOf("ScheduleApplies", "NoOutages")

internal fun studioPublishedDay(frame: JSONObject): DashboardPublishedDay {
    val date = LocalDate.parse(frame.getString("date_local"))
    val intervals = homePlanIntervals(frame).filter { it.state != "UNKNOWN" }
    val saved = frame.has("day_status") && !frame.optBoolean("schedule_verified")
    val bulletin = if (frame.optBoolean("studio_reference")) "EmergencyShutdowns" else frame.optString("day_status", "UNKNOWN")
    return DashboardPublishedDay(date, intervals, saved, bulletin)
}

private fun DashboardPublishedDay.toStudioRow(today: LocalDate): JSONObject {
    val bounds = intervals.filter { it.state == "POWER_OFF" }.map { it.start to it.end }
    val windows = scheduleWindowLabels(date, bounds).map { it.full }
    return JSONObject().put("label", if (date == today) "Сьогодні" else "Завтра")
        .put("status", status).put("saved", saved).put("windows", JSONArray(windows))
}

/** Project only display fields. Never pass a device, a location, raw API JSON or a session to the page. */
internal fun studioDay(
    state: ViewerState, now: Long, acPresent: Boolean? = null, acDay: JSONObject? = null,
    hasUsbObservation: Boolean = false, usbObservedAtMs: Long? = null
): JSONObject {
    val date = Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate()
    val devices = state.status?.optJSONArray("devices")?.objects().orEmpty()
    val primary = state.status?.optString("primary_device_id") == "ecoflow-usb"
    val device = if (primary) primaryGridDevice(state.status) else
        devices.firstOrNull { state.deviceId.isNotBlank() && it.optString("device_id") == state.deviceId }
    // The minute feed and /status describe the same station. Newer evidence
    // wins even if it is UNKNOWN. Never resurrect an older state after loss.
    val statusTime = timestamp(device?.optString("last_observed_at"))
    val statusPower = studioPower(effectiveState(device, now))
    val hasUsb = hasUsbObservation || acPresent != null || usbObservedAtMs != null
    val preferStatus = primary && statusTime != null && statusTime <= now &&
        (!hasUsb || usbObservedAtMs != null && statusTime > usbObservedAtMs)
    val sensor = if (primary && !preferStatus) "unknown" else statusPower
    val direct = when {
        !primary -> acPresent
        preferStatus -> null
        usbObservedAtMs != null && statusTime == usbObservedAtMs &&
            statusPower != (if (acPresent == true) "on" else "off") -> null
        else -> acPresent
    }
    val stationDay = acDay?.takeIf { primary && it.optString("date") == date.toString() && (it.optJSONArray("rows")?.length() ?: 0) > 0 }
    val source = when {
        primary && sensor != "unknown" -> "grid"
        sensor != "unknown" -> "sensor"
        direct != null -> "ac"
        else -> "unknown"
    }
    val power = when {
        source != "ac" -> sensor
        direct == true -> "on"
        else -> "off"
    }
    val status = when {
        primary && power == "on" -> listOf("Світло", "є")
        primary && power == "off" -> listOf("Світла", "немає")
        sensor == "on" -> listOf("Світло", "є")
        sensor == "off" -> listOf("Світла", "немає")
        direct == true -> listOf("Мережа", "є")
        direct == false -> listOf("Мережі", "немає")
        else -> listOf("Немає", "даних")
    }
    val sameGroup = if (state.status?.has("sensor_schedule_group") == true) {
        !state.status.isNull("sensor_schedule_group") && state.status.optString("sensor_schedule_group") == state.group
    } else state.group == BuildConfig.DEFAULT_GROUP && devices.size == 1
    val schedule = suppressConflictingPlan(state.schedule, state.status, now)?.takeIf { matchesViewerGroup(it, state.group) }
    val plans = studioPlans(state, date, now)
    val today = plans.first()
    val verified = today.optBoolean("schedule_verified") && today.knownHours()
    val published = plans.map(::studioPublishedDay)
    val notice = schedule?.optString("source_error")?.takeIf { today.has("day_status") }
    val emergency = published.first().status == "EmergencyShutdowns" || notice == "yasno_emergency"
    val waiting = today.optString("day_status") == "WaitingForSchedule" || notice == "yasno_waiting"
    val suspended = waiting || (emergency && !today.optBoolean("studio_reference"))
    val timeline = state.todayTimeline(date)?.takeIf { !primary || state.deviceId == "ecoflow-usb" }?.boundedTimeline(now)
    val day = dashboardDay(today, timeline, device, now)
    val forecast = if (verified && source == "sensor" && sameGroup) {
        val scoped = state.copy(schedule = schedule, timeline = timeline?.let { day.frame })
        homeForecast(scoped, device, now, plans.mapIndexed { i, frame ->
            if (frame.optBoolean("studio_reference")) homePlanDay(null, published[i].date, now) else frame
        })
    } else null
    val target = forecast?.target
    val plannedNow = day.planned.firstOrNull { now >= it.start && now < it.end }?.let { studioPower(it.state) }
    val matches = if (verified && sameGroup && power != "unknown" && plannedNow != null && plannedNow != "unknown") {
        plannedNow == power
    } else null
    // If mains is already back, its next scheduled return is not a new
    // restoration. Retain all plan arcs, but skip a redundant card.
    val events = if (matches == false) {
        plannedCards(published, now, power, suspended, skipCurrent = true)
    } else {
        forecast?.events?.takeIf { rows -> rows.any { it.at != null } }
            ?: plannedCards(published, now, power, suspended)
    }
    val acEstimate = source in listOf("ac","grid") && matches == true
    val upcoming = (if (acEstimate) events.first().at else target?.at?.takeIf { it > now && matches == true })
        ?.takeUnless { published[if (it < day.end) 0 else 1].saved }
    fun checkedAt(iso: String?) = timestamp(iso)?.takeIf { it <= now }?.let { plannerTime(it, date.toString()) }
    return JSONObject()
        .put("state", power).put("status", JSONArray(status)).put("now", civilMinute(now))
        .put("source", source).put("sensorState", sensor).put("acPresent", acPresent ?: JSONObject.NULL)
        .put("volts", JSONObject.NULL).put("hz", JSONObject.NULL)
        .put("primaryEcoFlow",primary).put("syncError", state.error != null || state.offline)
        .put("actual", stationDay?.optJSONArray("arcs") ?: civilArcs(date, now, day.actual))
        .put("plan", if (today.knownHours() && !suspended) civilArcs(date, now, day.planned) else JSONArray())
        .put("days", JSONArray(published.map { it.toStudioRow(date) }))
        .put("emergency", emergency).put("waiting", waiting).put("saved", published.first().saved)
        .put("history", if (primary) {
            // Use the same transition rule while /ac is loading or offline.
            val runs = stationDay?.getJSONArray("rows") ?: gridHistory(day.actual)
            newestGridRows(runs, now, power, day.start, state.gridStartFor(date, now))
        } else day.history())
        .put("schedule", verified).put("planMatches", matches ?: JSONObject.NULL)
        .put("events", JSONArray(events.map { event ->
            val from = event.at?.let { published[if (it < day.end) 0 else 1] }
            val left = published.first().takeIf { event.at == day.end }
            event.asStudioEvent(day, from?.saved == true || left?.saved == true)
                .put("approximate", from?.status == "EmergencyShutdowns" || left?.status == "EmergencyShutdowns")
        }))
        .put("eta", upcoming?.let { minutesUntil(it, now) } ?: JSONObject.NULL)
        .put("etaAtMs", upcoming ?: JSONObject.NULL)
        .put("etaClock", upcoming?.let { localTime(Instant.ofEpochMilli(it).toString()) } ?: JSONObject.NULL)
        .put("delay", target?.takeIf { it.late }?.let { ((now - it.at) / MINUTE_MS).coerceAtLeast(1) } ?: JSONObject.NULL)
        .put("awaitingSensor", target?.awaitingSensor == true)
        .put("stats", day.elapsedStats(today, verified, sameGroup).apply {
            if (stationDay != null) for (side in listOf("on","off")) {
                getJSONObject(side).put("actual",stationDay.opt(side)).put("diff",JSONObject.NULL)
            }
        })
        .put("changes", studioChanges(state, date, now))
        .put("sensorTime", checkedAt(device?.optString("last_observed_at")) ?: JSONObject.NULL)
        .put("scheduleTime", checkedAt(today.optString("schedule_checked_at"))
            ?: checkedAt(today.optString("schedule_fetched_at")) ?: JSONObject.NULL)
}

// Only an edge between two known intervals is a planned change. A gap at
// midnight cannot promise restoration, but a later published day can stand alone.
private fun plannedCards(
    published: List<DashboardPublishedDay>, now: Long, power: String, suspended: Boolean, skipCurrent: Boolean = false
): List<PlannedPowerEvent> {
    val periods = (if (suspended) published.drop(1) else published).flatMap { it.intervals }
    val upcoming = periods.zipWithNext().mapNotNull { (left, right) ->
        if (left.end == right.start && right.start > now && left.state != right.state)
            PlannedPowerEvent(right.state, right.start)
        else null
    }.dropWhile { skipCurrent && studioPower(it.state) == power }
    val first = upcoming.firstOrNull() ?: PlannedPowerEvent(if (power == "on") "POWER_OFF" else "POWER_ON", null)
    val opposite = if (first.state == "POWER_ON") "POWER_OFF" else "POWER_ON"
    return listOf(first, upcoming.getOrNull(1) ?: PlannedPowerEvent(opposite, null))
}

private fun minutesUntil(at: Long, now: Long) = (at - now + MINUTE_MS - 1) / MINUTE_MS

private fun PlannedPowerEvent.asStudioEvent(day: DashboardDay, saved: Boolean): JSONObject {
    val clock = at?.let { localTime(Instant.ofEpochMilli(it).toString()) } ?: "—"
    val sub = if (saved) "Збережений графік" else at?.let {
        "через " + dashboardDuration(minutesUntil(it, day.now) * MINUTE_MS)
    }.orEmpty()
    return JSONObject().put("kind", studioPower(state)).put("time", clock).put("sub", sub)
        .put("saved", saved)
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
internal fun civilArcs(date: LocalDate, now: Long, intervals: List<ChartInterval>): JSONArray {
    val result = JSONArray()
    val start = date.atStartOfDay(Kyiv).toInstant().toEpochMilli()
    val end = date.plusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()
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

// One row per observed state change. Unmeasured time is neither a switch nor
// a measurement. The original ranges still drive the dial and daily totals.
internal fun gridHistory(intervals: List<ChartInterval>): JSONArray {
    val rows = JSONArray()
    var state = ""
    var start = 0L
    var end = 0L
    var measured = 0L
    val gaps = mutableListOf<Pair<Long, Long>>()
    fun clock(ms: Long) = localTime(Instant.ofEpochMilli(ms).toString())
    fun finish() {
        if (measured == 0L) return
        val row = JSONObject().put("from", clock(start)).put("to", clock(end))
            .put("s", state).put("active", false).put("startMs", start).put("endMs", end)
            .put("min", measured / MINUTE_MS.toDouble()).put("dur", dashboardDuration(measured))
        if (gaps.isNotEmpty()) {
            val span = (end - start).toDouble()
            row.put("gapDuration", dashboardDuration(end - start - measured))
                .put("gaps", JSONArray(gaps.map { (a, b) ->
                    JSONArray().put((a - start) / span).put((b - a) / span)
                }))
        }
        rows.put(row)
    }
    for (period in intervals) {
        val next = studioPower(period.state)
        if (next == "unknown" || period.end <= period.start) continue
        if (next != state) {
            finish()
            state = next
            start = period.start
            measured = 0L
            gaps.clear()
        } else if (period.start > end) {
            gaps.add(end to period.start)
        }
        end = period.end
        measured += end - period.start
    }
    finish()
    return rows
}

private fun JSONObject.fullGridRow(midnight: Long, edge: GridStart?): JSONObject {
    if (optLong("startMs") != midnight) return this
    if (edge == null || edge.since > midnight || studioPower(edge.state) != optString("s")) {
        // The beginning of the reporting window is not a switch.
        return JSONObject(this, keys().asSequence().toList().toTypedArray()).put("clipped", true)
    }
    if (edge.since == midnight) return this
    val extra = midnight - edge.since
    val oldSpan = getLong("endMs") - midnight
    val span = (oldSpan + extra).toDouble()
    val measured = (getDouble("min") * MINUTE_MS).roundToLong() + extra
    val instant = Instant.ofEpochMilli(edge.since)
    val label = dayLabel(instant.atZone(Kyiv).toLocalDate().toString(), edge.date.toString())
    val extended = JSONObject(this, keys().asSequence().toList().toTypedArray())
        .put("startMs", edge.since).put("fromDay", label).put("from", localTime(instant.toString()))
        .put("min", measured / MINUTE_MS.toDouble()).put("dur", dashboardDuration(measured))
    optJSONArray("gaps")?.let { gaps ->
        extended.put("gaps", JSONArray((0 until gaps.length()).map { index ->
            val gap = gaps.getJSONArray(index)
            JSONArray().put((extra + oldSpan * gap.getDouble(0)) / span).put(oldSpan * gap.getDouble(1) / span)
        }))
    }
    return extended
}

private fun newestGridRows(runs: JSONArray, now: Long, power: String, midnight: Long, edge: GridStart?): JSONArray {
    val newest = runs.objects().asReversed().toMutableList()
    if (newest.isNotEmpty()) newest[newest.lastIndex] = newest.last().fullGridRow(midnight, edge)
    val last = newest.firstOrNull()
    // /ac can arrive between 15 s clock ticks. Never mutate the cached reading
    // or carry a live highlight across a disconnect or a switch.
    if (last != null && last.optString("s") == power && now - last.getLong("endMs") in -15_000L..90_000L) {
        newest[0] = JSONObject(last, last.keys().asSequence().toList().toTypedArray())
            .put("to", "зараз").put("active", true)
    }
    return JSONArray(newest)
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
        val plannedMinutes = (planned / MINUTE_MS).takeIf { verified && sameGroup }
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
