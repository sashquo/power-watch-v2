package com.example.powerwatchviewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.time.Instant
import kotlin.math.abs

@Composable
internal fun DashboardHome(
    state: ViewerState, model: ViewerModel?, current: String, now: Long,
    onDay: (String) -> Unit, onHistory: () -> Unit, onChanges: (String?) -> Unit,
    onPalette: (DashboardPalette) -> Unit
) {
    val date = Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate()
    val device = state.status?.optJSONArray("devices")?.objects()?.find { it.optString("device_id") == state.deviceId }
    val plans = remember(state.schedule, state.timeline, date, now) {
        listOf(homePlanDay(state.schedule, date, now, state.timeline), homePlanDay(state.schedule, date.plusDays(1), now))
    }
    val day = remember(plans.first(), state.timeline, device, now) {
        dashboardDay(plans.first(), state.timeline, device, now)
    }
    val forecast = homeForecast(state, device, now, plans)
    val recent = remember(state.changes, state.group, state.scheduleThreshold) {
        state.changes.filter { matchesViewerGroup(it, state.group) && changeSubstantive(it, state.scheduleThreshold) }
            .sortedByDescending { timestamp(it.optString("detected_at")) ?: Long.MIN_VALUE }.take(2)
    }
    var showSources by rememberSaveable { mutableStateOf(false) }
    var selected by remember(date, state.deviceId) { mutableStateOf<ChartInterval?>(null) }
    LaunchedEffect(date) { model?.selectDate(date.toString()) }
    val openDay = { onDay(date.toString()) }

    Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().padding(top = 24.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            val color = dashboardColor(current)
            val label = buildAnnotatedString {
                append(when (current) { "POWER_ON" -> "Світло "; "POWER_OFF" -> "Світла "; else -> "Немає " })
                withStyle(SpanStyle(color = color)) {
                    append(when (current) { "POWER_ON" -> "є"; "POWER_OFF" -> "немає"; else -> "даних" })
                }
            }
            Text(label, color = DashboardText, fontFamily = DashboardDisplay, fontWeight = FontWeight.ExtraBold,
                fontSize = 31.sp, lineHeight = 34.sp)
            DashboardDial(day, current, forecast.target, openDay) { showSources = true }
            if (current == "UNKNOWN") DashboardText("Стан не підтверджено", color = DashboardMuted)
            if (day.planned.none { it.state != "UNKNOWN" }) {
                DashboardText(if (plans.first().optString("day_status") == "EmergencyShutdowns")
                    "Екстрені відключення" else "Графік очікується", color = DashboardMuted)
            } else if (!plans.first().optBoolean("schedule_verified")) DashboardText("Збережений план", color = DashboardMuted)
        }
        DashboardEvents(forecast.events, day)
        DashboardHistory(day, onHistory) { selected = it }
        DashboardTotals(day, homePlanIntervals(plans.first()), openDay)
        if (recent.isNotEmpty()) DashboardChanges(recent, day, onChanges)
        DashboardPalettePicker(onPalette)
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Джерела та актуальність") {
            showSources = true
        }.heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically) {
            DashboardText("Сенсор ${footerTime(device?.optString("last_observed_at"), day)}",
                Modifier.weight(1f), color = DashboardMuted, size = 10.sp, align = TextAlign.Center)
            DashboardText("Графік ${footerTime(state.schedule?.optString("fetched_at") ?: plans.first().optString("schedule_checked_at"), day)}",
                Modifier.weight(1f), color = DashboardMuted, size = 10.sp, align = TextAlign.Center)
        }
    }
    if (showSources) SourcesSheet(state) { showSources = false }
    selected?.let { item ->
        val interval = JSONObject(item.item.toString())
            .put("start", Instant.ofEpochMilli(item.start).toString())
            .put("end", Instant.ofEpochMilli(item.end).toString())
            .put("state", item.state).put("ongoing", day.active(item))
        IntervalDetails(day.frame, interval, planned = false) { selected = null }
    }
}

private fun footerTime(value: String?, day: DashboardDay): String {
    val at = timestamp(value) ?: return "—"
    return plannerTime(at, day.date.toString())
}

@Composable
private fun DashboardEvents(events: List<PlannedPowerEvent>, day: DashboardDay) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        events.forEachIndexed { index, event ->
            if (index == 1) Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(16.dp), tint = DashboardMuted)
            val color = if (event.at != null) dashboardColor(event.state) else DashboardMuted
            val shape = RoundedCornerShape(18.dp)
            val scale = LocalDensity.current.fontScale
            Column(Modifier.weight(1f).fillMaxHeight().clip(shape).background(DashboardPanel)
                .background(Brush.linearGradient(listOf(color.copy(alpha = .13f), Color.Transparent)))
                .border(1.dp, DashboardLine, shape).padding(horizontal = 11.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    DashboardPowerIcon(event.state, color, Modifier.size(12.dp))
                    DashboardText(if (event.state == "POWER_ON") "Відновлення" else "Вимкнення",
                        color = color, size = (10f / (scale / 1.18f).coerceAtLeast(1f)).sp)
                }
                val eventTime = event.at?.let { Instant.ofEpochMilli(it).atZone(Kyiv) }
                Text(event.at?.let { localTime(Instant.ofEpochMilli(it).toString()) } ?: "—",
                    color = DashboardText, fontFamily = DashboardDisplay, fontWeight = FontWeight.SemiBold,
                    fontSize = (27f / (scale / 1.1f).coerceAtLeast(1f)).sp, maxLines = 1)
                eventTime?.toLocalDate()?.takeIf { it != day.date }?.let {
                    DashboardText(dayLabel(it.toString(), day.date.toString()), color = DashboardMuted, size = 10.sp)
                }
            }
        }
    }
}

@Composable
private fun DashboardHistory(day: DashboardDay, onHistory: () -> Unit, onInterval: (ChartInterval) -> Unit) {
    val intervals = day.actual.asReversed().filterNot {
        day.run != null && it.state == "UNKNOWN" && it.start >= day.run.end
    }
    val longest = intervals.maxOfOrNull { it.end - it.start }?.coerceAtLeast(1L) ?: 1L
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        DashboardHeading("Дані сенсора") {
            DashboardText("Історія", Modifier.clickable(role = Role.Button, onClick = onHistory)
                .heightIn(min = 48.dp).wrapContentHeight().padding(start = 12.dp), color = DashboardMuted, size = 11.sp)
        }
        if (!day.hasMeasurements) DashboardText("Сьогодні ще немає вимірювань", color = DashboardMuted)
        else intervals.take(4).forEach { interval ->
            val active = day.active(interval)
            val color = dashboardColor(interval.state)
            val shape = RoundedCornerShape(14.dp)
            val from = intervalClock(Instant.ofEpochMilli(interval.start).toString(), day.date.toString())
            val to = if (active) "зараз" else intervalClock(Instant.ofEpochMilli(interval.end).toString(), day.date.toString())
            val duration = dashboardDuration(interval.end - interval.start)
            Row(Modifier.fillMaxWidth().clip(shape).background(DashboardPanel)
                .background(Brush.horizontalGradient(listOf(color.copy(alpha = if (active) .20f else .025f), Color.Transparent)))
                .border(1.dp, if (active) color.copy(alpha = .5f) else DashboardLine, shape)
                .clickable(role = Role.Button, onClickLabel = "Деталі інтервалу") { onInterval(interval) }
                .semantics { contentDescription = "Факт: ${powerLabel(interval.state)}, $from — $to, $duration" }
                .heightIn(min = 52.dp).padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(32.dp).background(color.copy(alpha = if (active) 1f else .12f), RoundedCornerShape(9.dp)),
                    contentAlignment = Alignment.Center) {
                    DashboardPowerIcon(interval.state, if (active) DashboardBackground else color, Modifier.size(16.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    DashboardText("$from — $to")
                    Box(Modifier.fillMaxWidth(((interval.end - interval.start).toFloat() / longest).coerceIn(0f, 1f))
                        .height(3.dp).background(color.copy(alpha = .74f), RoundedCornerShape(2.dp)))
                }
                Column(Modifier.width(94.dp), horizontalAlignment = Alignment.End) {
                    val measured = if (active && interval.end < day.now) "Виміряно $duration" else duration
                    DashboardText(measured, size = 11.sp, align = TextAlign.End)
                    DashboardText(when (interval.state) { "POWER_ON" -> "ON"; "POWER_OFF" -> "OFF"; else -> "БЕЗ ДАНИХ" },
                        color = color, size = 9.sp, align = TextAlign.End)
                }
            }
        }
    }
}

@Composable
private fun DashboardTotals(day: DashboardDay, plan: List<ChartInterval>, onDay: () -> Unit) {
    val hasPlan = plan.any { it.state != "UNKNOWN" }
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Відкрити план і факт", onClick = onDay)
        .semantics { contentDescription = "План і факт" }, verticalArrangement = Arrangement.spacedBy(9.dp)) {
        DashboardHeading("Підсумок дня") {
            DashboardText("До ${localTime(Instant.ofEpochMilli(day.now).toString())}", color = DashboardMuted, size = 10.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
            for ((power, amount) in listOf("POWER_ON" to day.light, "POWER_OFF" to day.outage)) {
                val planned = plan.filter { it.state == power }.sumOf { (minOf(day.now, it.end) - it.start).coerceAtLeast(0) }
                val color = dashboardColor(power)
                val shape = RoundedCornerShape(16.dp)
                Column(Modifier.weight(1f).fillMaxHeight().clip(shape).background(DashboardPanel)
                    .border(1.dp, DashboardLine, shape).padding(11.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DashboardText(if (power == "POWER_ON") "Зі світлом" else "Без світла", size = 11.sp)
                    Text(if (day.hasMeasurements) dashboardDuration(amount) else "—",
                        color = color, fontFamily = DashboardDisplay, fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp, lineHeight = 20.sp)
                    DashboardText("За графіком: ${if (hasPlan) dashboardDuration(planned) else "—"}",
                        size = 10.sp, color = DashboardMuted)
                    if (hasPlan && day.hasMeasurements && day.unmeasured < 60_000) {
                        val delta = amount - planned
                        val label = if (abs(delta) < 60_000) "За графіком" else
                            (if (delta > 0) "+" else "−") + dashboardDuration(abs(delta))
                        DashboardText(label, size = 10.sp, color = color)
                    }
                }
            }
        }
        if (day.unmeasured >= 60_000) DashboardText("Без даних · ${dashboardDuration(day.unmeasured)}",
            size = 10.sp, color = DashboardMuted)
    }
}

@Composable
private fun DashboardChanges(changes: List<JSONObject>, day: DashboardDay, open: (String?) -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        DashboardHeading("Зміни графіка") {
            DashboardText("Усі", Modifier.clickable(role = Role.Button) { open(null) }.heightIn(min = 48.dp)
                .wrapContentHeight().padding(start = 12.dp), color = DashboardMuted, size = 11.sp)
        }
        Column(Modifier.fillMaxWidth().clip(shape).background(DashboardPanel).border(1.dp, DashboardLine, shape)) {
            changes.forEachIndexed { index, change ->
                if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(DashboardLine))
                val dates = change.optJSONArray("days")?.objects().orEmpty()
                val date = day.date.toString()
                val relevant = dates.firstOrNull { it.optString("date_local") == date }
                    ?: dates.firstOrNull { it.optString("date_local") > date } ?: dates.firstOrNull()
                val changeTime = relevant?.let(::changeTimes)?.firstOrNull()
                val impact = changeImpact(change, date)
                val planDate = relevant?.optString("date_local")?.takeIf(String::isNotBlank)
                val updated = timestamp(change.optString("published_at")) ?: timestamp(change.optString("detected_at"))
                val metadata = listOfNotNull(
                    planDate?.let { dayLabel(it, date) },
                    updated?.let { localTime(Instant.ofEpochMilli(it).toString(), date = true) }
                ).joinToString(" · ")
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Деталі зміни") {
                    open(change.optString("id"))
                }.heightIn(min = 48.dp).padding(horizontal = 11.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(buildAnnotatedString {
                            changeTime?.before?.let {
                                withStyle(SpanStyle(color = DashboardMuted, textDecoration = TextDecoration.LineThrough)) { append(it) }
                                append(" → ")
                            }
                            append(changeTime?.after ?: if (changeTime?.before != null) "Скасовано" else "Графік змінено")
                        }, color = DashboardText, fontFamily = DashboardMono, fontSize = 11.sp)
                        if (metadata.isNotEmpty()) DashboardText(metadata, color = DashboardMuted, size = 10.sp)
                    }
                    val delta = impact.delta
                    if (delta != null && delta != 0.0) {
                        val color = dashboardColor(if (delta < 0) "POWER_ON" else "POWER_OFF")
                        DashboardText((if (delta > 0) "+" else "−") + minutes(abs(delta)),
                            Modifier.background(color.copy(alpha = .15f), RoundedCornerShape(6.dp)).padding(5.dp),
                            color = color, size = 10.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun DashboardHeading(title: String, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), color = DashboardText, fontFamily = DashboardDisplay, fontSize = 13.sp)
        action()
    }
}

@Composable
private fun DashboardText(
    text: String, modifier: Modifier = Modifier, color: Color = DashboardText,
    size: TextUnit = 12.sp, align: TextAlign = TextAlign.Start
) {
    Text(text, modifier, color = color, fontFamily = DashboardMono, fontSize = size,
        lineHeight = size * 1.45f, textAlign = align)
}
