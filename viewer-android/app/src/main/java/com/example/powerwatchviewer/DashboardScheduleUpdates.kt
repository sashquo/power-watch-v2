package com.example.powerwatchviewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

internal data class DashboardScheduleUpdate(
    val id: String,
    val date: LocalDate,
    val detectedAt: Long,
    val delta: Double,
    val graphic: ScheduleChangeGraphic
)

internal data class DashboardPublishedDay(
    val date: LocalDate,
    val intervals: List<ChartInterval>,
    val saved: Boolean,
    val status: String
)

internal fun dashboardPublishedDays(plans: List<JSONObject>, today: LocalDate): List<DashboardPublishedDay> =
    listOf(today, today.plusDays(1)).mapNotNull { date ->
        val plan = plans.firstOrNull { it.optString("date_local") == date.toString() }
        val intervals = plan?.let(::homePlanIntervals).orEmpty().filter { it.state != "UNKNOWN" }
        val status = plan?.optString("day_status").orEmpty()
        if (intervals.isEmpty() && date != today && status != "EmergencyShutdowns") {
            return@mapNotNull null
        }
        DashboardPublishedDay(date, intervals, intervals.isNotEmpty() && plan?.optBoolean("schedule_verified") != true, status)
    }

internal data class ScheduleWindowLabel(val compact: String, val full: String)

internal fun scheduleWindowLabels(date: LocalDate, bounds: List<Pair<Long, Long>>): List<ScheduleWindowLabel> {
    val merged = mutableListOf<Pair<Long, Long>>()
    for ((start, end) in bounds.sortedBy { it.first }) {
        val last = merged.lastOrNull()
        if (last != null && start <= last.second) {
            merged[merged.lastIndex] = last.first to maxOf(last.second, end)
        } else merged.add(start to end)
    }
    return merged.map { (start, end) ->
        val from = intervalClock(Instant.ofEpochMilli(start).toString(), date.toString())
        val to = intervalClock(Instant.ofEpochMilli(end).toString(), date.toString())
        ScheduleWindowLabel("${compactScheduleHour(from)}–${compactScheduleHour(to)}", "$from–$to")
    }
}

internal fun compactScheduleHour(clock: String): String =
    if (clock.length == 5 && clock[2] == ':') clock.removeSuffix(":00").removePrefix("0") else clock

internal fun dashboardScheduleUpdates(
    changes: List<JSONObject>, group: String, threshold: Int, today: LocalDate
): List<DashboardScheduleUpdate> {
    val dates = listOf(today, today.plusDays(1))
    val updates = mutableMapOf<LocalDate, DashboardScheduleUpdate>()
    for (change in changes) {
        if (!matchesViewerGroup(change, group)) continue
        val detectedAt = timestamp(change.optString("detected_at")) ?: continue
        val id = change.optString("id").takeIf(String::isNotBlank) ?: continue
        for (day in change.optJSONArray("days")?.objects().orEmpty()) {
            val date = dates.firstOrNull { it.toString() == day.optString("date_local") } ?: continue
            val selected = updates[date]
            if (selected != null && (detectedAt < selected.detectedAt ||
                    (detectedAt == selected.detectedAt && id <= selected.id))) continue
            val dayChange = JSONObject().put("days", JSONArray().put(day))
            if (!changeSubstantive(dayChange, threshold)) continue
            val graphic = scheduleChangeGraphic(day) ?: continue
            if (graphic.changed.isEmpty()) continue
            fun outageMinutes(intervals: List<ChartInterval>): Double = intervals.filter { it.state == "POWER_OFF" }
                .sumOf { it.end - it.start } / 60_000.0
            val delta = outageMinutes(graphic.after) - outageMinutes(graphic.before)
            updates[date] = DashboardScheduleUpdate(id, date, detectedAt, delta, graphic)
        }
    }
    return dates.mapNotNull(updates::get)
}

@Composable
internal fun DashboardScheduleUpdates(
    plans: List<JSONObject>, changes: List<JSONObject>, group: String, threshold: Int, today: LocalDate
) {
    val published = remember(plans, today) { dashboardPublishedDays(plans, today) }
    val updates = remember(changes, group, threshold, today) { dashboardScheduleUpdates(changes, group, threshold, today) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            ScheduleHeading("Графік")
            for (day in published) DashboardPublishedSchedule(day, today)
        }
        if (updates.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                ScheduleHeading("Зміни графіка")
                for (update in updates) DashboardScheduleRevision(update, today)
            }
        }
    }
}

@Composable
internal fun DashboardPublishedSchedule(day: DashboardPublishedDay, today: LocalDate) {
    val dateLabel = dayLabel(day.date.toString(), today.toString())
    ScheduleCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(dateLabel, Modifier.weight(1f), color = DashboardText, fontFamily = DashboardMono, fontSize = 11.sp)
            if (day.saved) {
                Text(if (day.status == "EmergencyShutdowns") "Орієнтовно · екстрені" else "Збережений графік", color = DashboardMuted, fontFamily = DashboardMono, fontSize = 10.sp)
            }
        }
        val outages = day.intervals.filter { it.state == "POWER_OFF" }.map { it.start to it.end }
        if (outages.isNotEmpty()) {
            val start = day.date.atStartOfDay(Kyiv).toInstant().toEpochMilli()
            val end = day.date.plusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()
            ScheduleExactWindows(scheduleWindowLabels(day.date, outages), "Планові відключення", showOutageIcon = true)
            TimelineStrip(dateLabel, day.intervals, start, end, height = 12.dp, dashboard = true, showLabel = false,
                highlightOutagesOnly = true)
            GraphicAxis(start, end, dashboard = true, showTrackLabel = false, compactDay = true)
        } else {
            val message = when {
                day.intervals.isNotEmpty() -> "Без відключень"
                day.status == "EmergencyShutdowns" -> "Екстрені відключення"
                day.status == "WaitingForSchedule" -> "Ще не опублікували"
                else -> "Графіка поки немає"
            }
            Text(message, color = DashboardMuted, fontFamily = DashboardMono, fontSize = 11.sp)
        }
    }
}

@Composable
private fun DashboardScheduleRevision(update: DashboardScheduleUpdate, today: LocalDate) {
    val delta = update.delta
    val (icon, description, color) = when {
        delta > 0 -> Triple(Icons.AutoMirrored.Filled.TrendingUp, "Більше без світла", dashboardColor("POWER_OFF"))
        delta < 0 -> Triple(Icons.AutoMirrored.Filled.TrendingDown, "Менше без світла", dashboardColor("POWER_ON"))
        else -> Triple(Icons.Filled.AccessTime, "Змінено час відключень", DashboardMuted)
    }
    ScheduleCard {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(32.dp).background(color.copy(alpha = .12f), RoundedCornerShape(9.dp)),
                contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = description, tint = color, modifier = Modifier.size(16.dp))
            }
            Text(dayLabel(update.date.toString(), today.toString()), Modifier.weight(1f),
                color = DashboardText, fontFamily = DashboardMono, fontSize = 11.sp)
            if (delta != 0.0) {
                Text(signedMinutes(delta), color = color, fontFamily = DashboardMono, fontSize = 11.sp)
            }
        }
        val affected = update.graphic.changed.map { it.start to it.end }
        ScheduleExactWindows(scheduleWindowLabels(update.date, affected), "Змінені години")
        ScheduleChangeTracks(update.graphic, fullDay = false, firstPublication = false, dashboard = true)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduleExactWindows(windows: List<ScheduleWindowLabel>, label: String, showOutageIcon: Boolean = false) {
    if (windows.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(bottom = 3.dp).semantics { contentDescription = label }) {
        if (showOutageIcon) DashboardPowerIcon("POWER_OFF", dashboardColor("POWER_OFF"), Modifier.size(13.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            for (window in windows) {
                Text(window.compact, Modifier.semantics { contentDescription = window.full },
                    color = DashboardText, fontFamily = DashboardMono, fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ScheduleHeading(text: String) {
    Text(text, color = DashboardText, fontFamily = DashboardDisplay, fontSize = 13.sp)
}

@Composable
private fun ScheduleCard(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(DashboardPanel).border(1.dp, DashboardLine, shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = content
    )
}
