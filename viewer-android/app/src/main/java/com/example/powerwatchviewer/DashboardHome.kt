package com.example.powerwatchviewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs

@Composable
internal fun DashboardHome(
    state: ViewerState, model: ViewerModel?, current: String, now: Long,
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
    val summary = homeDaySummary(day, plans.first(), homeDayBaseline(state, date.toString()))
    LaunchedEffect(date) { model?.selectDate(date.toString()) }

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
            DashboardDial(day, current, forecast.target)
            if (current == "UNKNOWN") DashboardText("Стан не підтверджено", color = DashboardMuted)
            if (day.planned.none { it.state != "UNKNOWN" }) {
                DashboardText(if (plans.first().optString("day_status") == "EmergencyShutdowns")
                    "Екстрені відключення" else "Графік очікується", color = DashboardMuted)
            } else if (!plans.first().optBoolean("schedule_verified")) DashboardText("Збережений план", color = DashboardMuted)
        }
        DashboardEvents(forecast.events, day)
        DashboardTotals(day, summary)
        DashboardChanges(state, date)
        DashboardPalettePicker(onPalette)
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically) {
            DashboardText("Сенсор ${footerTime(device?.optString("last_observed_at"), day)}",
                Modifier.weight(1f), color = DashboardMuted, size = 10.sp, align = TextAlign.Center)
            DashboardText("Графік ${footerTime(state.schedule?.optString("fetched_at") ?: plans.first().optString("schedule_checked_at"), day)}",
                Modifier.weight(1f), color = DashboardMuted, size = 10.sp, align = TextAlign.Center)
        }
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
private fun DashboardTotals(day: DashboardDay, summary: HomeDaySummary) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        DashboardHeading("Підсумок дня") {
            DashboardText("До ${localTime(Instant.ofEpochMilli(day.now).toString())}", color = DashboardMuted, size = 10.sp)
        }
        DashboardSummaryLine("Заплановано відключень", summary.initialOutageMs,
            note = if (summary.firstPublicationFallback) "За першим графіком доби" else null)
        DashboardSummaryLine("Фактично без світла", summary.actualOutageMs)
        if (summary.unmeasuredMs >= 60_000) DashboardText("Без даних · ${dashboardDuration(summary.unmeasuredMs)}",
            size = 10.sp, color = DashboardMuted)
        DashboardText("До кінця дня за графіком", size = 11.sp, color = DashboardMuted)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
            DashboardTotal("Зі світлом", summary.remainingLightMs, "POWER_ON", Modifier.weight(1f))
            DashboardTotal("Без світла", summary.remainingOutageMs, "POWER_OFF", Modifier.weight(1f))
        }
        if (summary.remainingLightMs == null) DashboardText("Прогноз недоступний", size = 10.sp, color = DashboardMuted)
    }
}

@Composable
private fun DashboardSummaryLine(label: String, amount: Long?, note: String? = null) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            DashboardText(label, size = 11.sp)
            if (note != null) DashboardText(note, size = 10.sp, color = DashboardMuted)
        }
        DashboardTotalValue(amount, "POWER_OFF")
    }
}

@Composable
private fun DashboardTotal(label: String, amount: Long?, power: String, modifier: Modifier) {
    val shape = RoundedCornerShape(16.dp)
    Column(modifier.fillMaxHeight().clip(shape).background(DashboardPanel)
        .border(1.dp, DashboardLine, shape).padding(11.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DashboardText(label, size = 11.sp)
        DashboardTotalValue(amount, power)
    }
}

@Composable
private fun DashboardTotalValue(amount: Long?, power: String) {
    Text(amount?.let(::dashboardDuration) ?: "—",
        color = if (amount == null) DashboardMuted else dashboardColor(power),
        fontFamily = DashboardDisplay, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp)
}

@Composable
private fun DashboardChanges(state: ViewerState, date: LocalDate) {
    val days = listOf("Учора", "Сьогодні", "Завтра")
    var selected by rememberSaveable(state.group, date.toString()) { mutableIntStateOf(1) }
    val selectedDate = date.plusDays((selected - 1).toLong()).toString()
    val change = homeScheduleChange(state, selectedDate)
    val shape = RoundedCornerShape(16.dp)
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        DashboardHeading("Зміни графіка")
        Column(Modifier.fillMaxWidth().clip(shape).background(DashboardPanel).border(1.dp, DashboardLine, shape)) {
            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                days.forEachIndexed { index, title ->
                    val active = selected == index
                    Box(Modifier.weight(1f).heightIn(min = 48.dp).selectable(
                        selected = active, role = Role.Tab, onClick = { selected = index }
                    ).padding(horizontal = 2.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                        DashboardText(title, color = if (active) DashboardText else DashboardMuted,
                            size = 11.sp, align = TextAlign.Center, underline = active)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(DashboardLine))
            Column(Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (change == null) DashboardText("Немає підтверджених змін", size = 11.sp, color = DashboardMuted)
                else {
                    DashboardText("Новий графік · ${days[selected]}", size = 11.sp)
                    when (change.kind) {
                        HomeScheduleChangeKind.PUBLISHED -> DashboardText("Перша публікація", size = 10.sp, color = DashboardMuted)
                        HomeScheduleChangeKind.SHIFTED -> DashboardText("Змінено час відключень", size = 10.sp, color = DashboardMuted)
                        HomeScheduleChangeKind.DURATION_CHANGED -> {
                            val delta = change.deltaMillis
                            val sign = if (delta > 0) "+" else "−"
                            DashboardText(sign + dashboardDuration(abs(delta)) + " без світла",
                                color = dashboardColor(if (delta > 0) "POWER_OFF" else "POWER_ON"), size = 10.sp)
                        }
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
    size: TextUnit = 12.sp, align: TextAlign = TextAlign.Start, underline: Boolean = false
) {
    Text(text, modifier, color = color, fontFamily = DashboardMono, fontSize = size,
        lineHeight = size * 1.45f, textAlign = align,
        textDecoration = if (underline) TextDecoration.Underline else null)
}
