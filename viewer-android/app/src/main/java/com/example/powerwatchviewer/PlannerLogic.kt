package com.example.powerwatchviewer

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

/** The agenda contains published periods. Sensor evidence is shown separately. */
fun plannerPeriods(schedule: JSONObject?, date: String, now: Long): List<StoryPeriod> {
    val currentDate = Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate().toString()
    val upcoming = date == currentDate
    val dates = if (upcoming) listOf(date, LocalDate.parse(date).plusDays(1).toString()) else listOf(date)
    val periods = dates.flatMap { selected ->
        val day = dayWithSchedule(null, schedule, selected, now) ?: return@flatMap emptyList()
        chartIntervals(day, day.optJSONArray("planned")?.objects().orEmpty(), true)
            .map { StoryPeriod(it.start, it.end, it.state, true, it.item) }
    }
    val merged = mutableListOf<StoryPeriod>()
    periods.forEach { period ->
        val previous = merged.lastOrNull()
        if (previous != null && previous.end == period.start && previous.state == period.state) {
            merged[merged.lastIndex] = previous.copy(end = period.end)
        } else {
            merged += period
        }
    }
    return merged.filter { !upcoming || it.end > now && it.start < now + 24 * 3600000L }
        .map { period ->
            period.copy(item = JSONObject(period.item.toString())
                .put("start_utc", Instant.ofEpochMilli(period.start).toString())
                .put("end_utc", Instant.ofEpochMilli(period.end).toString())
                .put("state", period.state))
        }
}

fun plannerTime(at: Long, reference: String): String {
    val instant = Instant.ofEpochMilli(at).atZone(Kyiv)
    val date = instant.toLocalDate().toString()
    val clock = "%02d:%02d".format(instant.hour, instant.minute)
    return when (date) {
        reference -> clock
        LocalDate.parse(reference).plusDays(1).toString() -> "завтра $clock"
        else -> "${instant.dayOfMonth.toString().padStart(2, '0')}.${instant.monthValue.toString().padStart(2, '0')} $clock"
    }
}

/** Extend only the detail frame for a joined night. Missing Sensor evidence stays unknown. */
fun plannerDetailDay(day: JSONObject, period: StoryPeriod): JSONObject = JSONObject(day.toString())
    .put("start", Instant.ofEpochMilli(minOf(timestamp(day.optString("start")) ?: period.start, period.start)).toString())
    .put("end", Instant.ofEpochMilli(maxOf(timestamp(day.optString("end")) ?: period.end, period.end)).toString())
