package com.example.powerwatchviewer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

@Composable
fun PlannerHome(s: ViewerState, model: ViewerModel?, onDay: () -> Unit) {
    val now = liveClock()
    val date = Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate()
    val today = date.toString()
    val tomorrow = date.plusDays(1).toString()
    val device = s.status?.optJSONArray("devices")?.objects()?.find { it.optString("device_id") == s.deviceId }
    val todayData = dayWithSchedule(s.timeline, s.schedule, today, now)
    val tomorrowData = dayWithSchedule(null, s.schedule, tomorrow, now)
    val fresh = planIsFresh(s.schedule, now)
    var selected by remember { mutableStateOf<Pair<JSONObject, StoryPeriod>?>(null) }

    LaunchedEffect(today) { model?.selectDate(today) }

    SensorCard(s, device, today, now)
    Panel {
        Text("Графік відключень", style = MaterialTheme.typography.titleMedium)
        val fetched = s.schedule?.optString("fetched_at").orEmpty()
        if (timestamp(fetched) != null) {
            val label = if (fresh) "Графік перевірено" else "Збережений графік"
            Text("$label · ${shortObservationTime(fetched, now)}",
                color = Muted, style = MaterialTheme.typography.labelMedium)
        }
        ScheduleDay(date, "Сьогодні", todayData) { selected = it }
        HorizontalDivider(color = Hairline)
        ScheduleDay(date.plusDays(1), "Завтра", tomorrowData) { selected = it }
    }
    DayComparisonCard(todayData ?: graphicDay(JSONObject().put("date_local", today)), now) {
        model?.selectDate(today)
        onDay()
    }
    selected?.let { (day, period) ->
        IntervalDetails(day, period.item, true) { selected = null }
    }
}

private fun shortObservationTime(at: String, now: Long): String =
    friendlyTime(at, now).removePrefix("Сьогодні · ")

@Composable
private fun SensorCard(s: ViewerState, device: JSONObject?, date: String, now: Long) {
    val state = effectiveState(device, now)
    val sameGroup = if (s.status?.has("sensor_schedule_group") == true)
        s.status.optString("sensor_schedule_group") == s.group
    else s.group == BuildConfig.DEFAULT_GROUP && s.status?.optJSONArray("devices")?.length() == 1
    val target = if (sameGroup) daylightTarget(s.schedule, device, s.timeline, now) else null
    val accent = powerColor(state)
    val shape = RoundedCornerShape(20.dp)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = SurfaceColor,
        shape = shape,
        border = BorderStroke(1.dp, Hairline)
    ) {
        Column(
            Modifier.background(Brush.linearGradient(listOf(accent.copy(alpha = .07f), SurfaceColor)))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EnergySymbol(state)
                Text(powerLabel(state), color = accent, style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Medium)
            }
            Text("Дані сенсора · ${shortObservationTime(device?.optString("last_observed_at").orEmpty(), now)}",
                color = Muted, style = MaterialTheme.typography.labelMedium)
            if (target != null) {
                HorizontalDivider(color = Hairline, modifier = Modifier.padding(vertical = 3.dp))
                val description = when {
                    target.late -> "Затримка за графіком"
                    target.awaitingSensor -> "Очікуємо дані сенсора"
                    target.restoring -> "До повернення за графіком"
                    else -> "До відключення за графіком"
                }
                Text(description, style = MaterialTheme.typography.labelMedium, color = Muted)
                if (!target.awaitingSensor) {
                    Text(signedCountdown(target, now), style = MaterialTheme.typography.headlineLarge,
                        color = if (target.late) PowerOff else MaterialTheme.colorScheme.onSurface)
                }
                val time = plannerTime(target.at, date)
                val whenText = if (time.startsWith("завтра")) time else "о $time"
                val action = when {
                    target.late || target.awaitingSensor -> if (target.restoring) "Мали увімкнути" else "Мали вимкнути"
                    target.restoring -> "Увімкнуть"
                    else -> "Вимкнуть"
                }
                Text("$action $whenText", color = Muted, style = MaterialTheme.typography.bodySmall)
                target.fraction(now)?.let {
                    PlannedProgress(it, if (target.restoring && !target.late) PowerOn else PowerOff,
                        if (target.late) "Плановий час минув: затримка" else "Прогрес до планової зміни")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduleDay(date: LocalDate, title: String, data: JSONObject?, onOpen: (Pair<JSONObject, StoryPeriod>) -> Unit) {
    val outages = data?.let { dayPlanPeriods(it).filter { period -> period.state == "POWER_OFF" } }.orEmpty()
    val state = data?.optString("day_status")
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        if (outages.isEmpty()) {
            val message = when (state) {
                "NoOutages" -> "Без планових відключень"
                "EmergencyShutdowns" -> "Екстрені відключення"
                else -> "Графіка поки немає"
            }
            Text(message, style = MaterialTheme.typography.bodySmall, color = Muted)
        } else {
            val day = data ?: return@Column
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                outages.forEach { period ->
                    val from = intervalClock(Instant.ofEpochMilli(period.start).toString(), date.toString())
                    val to = intervalClock(Instant.ofEpochMilli(period.end).toString(), date.toString())
                    val hours = "$from–$to"
                    val shape = RoundedCornerShape(9.dp)
                    Box(
                        Modifier.heightIn(min = 48.dp).clip(shape).clickable { onOpen(day to period) }
                            .semantics { contentDescription = "План: Світла немає, $hours" },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(hours, Modifier.background(PowerOff.copy(alpha = .12f), shape)
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelLarge, color = PowerOff)
                    }
                }
            }
        }
    }
}

@Composable
private fun DayComparisonCard(day: JSONObject, now: Long, onOpen: () -> Unit) {
    val view = graphicDay(day)
    val from = Instant.parse(view.getString("start")).toEpochMilli()
    val to = Instant.parse(view.getString("end")).toEpochMilli()
    val plan = chartIntervals(view, day.optJSONArray("planned")?.objects().orEmpty(), true)
    val measured = chartIntervals(view, day.optJSONArray("segments")?.objects().orEmpty(), false)
        .mapNotNull { slot -> minOf(slot.end, now).takeIf { it > slot.start }?.let { slot.copy(end = it) } }
    Surface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = SurfaceColor
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("План і факт", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Icon(Icons.Default.ChevronRight, null, tint = Muted, modifier = Modifier.size(17.dp))
            }
            TimelineStrip("Факт", measured, from, to, height = 10.dp)
            TimelineStrip("План", plan, from, to, height = 10.dp)
            GraphicAxis(from, to)
        }
    }
}
