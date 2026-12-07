package com.example.powerwatchviewer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PlannerHome(s: ViewerState, model: ViewerModel?, onHistory: () -> Unit, onDay: () -> Unit) {
    val now = liveClock()
    val reference = Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate().toString()
    var date by rememberSaveable(reference) { mutableStateOf(reference) }
    var calendar by remember { mutableStateOf(false) }
    var sources by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<StoryPeriod?>(null) }
    val device = s.status?.optJSONArray("devices")?.objects()?.find { it.optString("device_id") == s.deviceId }
    val day = dayWithSchedule(s.timeline, s.schedule, date, now)
    val periods = remember(s.schedule?.toString(), day?.toString(), date, now / 60000) {
        if (date < reference && day != null) dayPlanPeriods(day) else plannerPeriods(s.schedule, date, now)
    }
    LaunchedEffect(date) { model?.selectDate(date) }

    if (date == reference) PlannerHero(s, device, now) { sources = true }

    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (date == reference) "Найближчі години" else dayLabel(date),
            Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        IconButton(onClick = { calendar = true }) { Icon(Icons.Default.CalendarToday, "Обрати день", tint = Muted) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CompactFilter(date == reference, "Сьогодні") { date = reference }
        val tomorrow = LocalDate.parse(reference).plusDays(1).toString()
        CompactFilter(date == tomorrow, "Завтра") { date = tomorrow }
        if (date !in listOf(reference, tomorrow)) {
            CompactFilter(true, dayLabel(date)) { calendar = true }
        }
    }

    val fresh = date >= reference && planIsFresh(s.schedule, now)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Schedule, null, Modifier.size(14.dp), tint = Quiet)
        Spacer(Modifier.width(6.dp))
        Text(if (fresh) "За графіком" else "Збережений план", color = Quiet, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { model?.selectDate(date); onDay() }) {
            Text("План і факт", style = MaterialTheme.typography.labelLarge)
            Icon(Icons.Default.ChevronRight, null, Modifier.size(16.dp))
        }
    }
    if (periods.isEmpty()) {
        Surface(color = SurfaceColor, shape = RoundedCornerShape(20.dp)) {
            Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Default.EventBusy, null, tint = Muted)
                Text(when {
                    s.loading -> "Завантажую графік…"
                    date < reference -> "За цей день графік не збережено"
                    else -> "План на цей день ще не з’явився"
                }, color = Muted)
            }
        }
    } else {
        Surface(color = SurfaceColor, shape = RoundedCornerShape(22.dp)) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 4.dp)) {
                periods.forEachIndexed { index, period ->
                    PlannerPeriod(period, reference, now, date == reference) { selected = period }
                    if (index < periods.lastIndex) HorizontalDivider(color = Hairline)
                }
            }
        }
    }
    if (date <= reference) {
        PlannerSummary(day, date) { model?.selectDate(date); onDay() }
    }
    TextButton(onClick = onHistory, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Icon(Icons.Default.History, null, Modifier.size(19.dp))
        Spacer(Modifier.width(8.dp))
        Text("Історія та статистика")
        Spacer(Modifier.weight(1f))
        Icon(Icons.Default.ChevronRight, null, Modifier.size(18.dp))
    }
    if (calendar) {
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        )
        DatePickerDialog(
            onDismissRequest = { calendar = false },
            confirmButton = { TextButton(onClick = {
                picker.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString() }
                calendar = false
            }) { Text("Обрати") } },
            dismissButton = { TextButton(onClick = { calendar = false }) { Text("Назад") } }
        ) { DatePicker(picker) }
    }
    if (sources) SourcesSheet(s) { sources = false }
    selected?.let { period ->
        val selectedDate = Instant.ofEpochMilli(period.start).atZone(Kyiv).toLocalDate().toString()
        // Details use the source day, with full multi-day bounds retained in the item.
        val detailDay = dayWithSchedule(s.timeline, s.schedule, selectedDate, now)
        if (detailDay != null) IntervalDetails(plannerDetailDay(detailDay, period), period.item, true) { selected = null }
    }
}

@Composable
private fun PlannerHero(s: ViewerState, device: JSONObject?, now: Long, onSources: () -> Unit) {
    val state = effectiveState(device, now)
    val sameGroup = if (s.status?.has("sensor_schedule_group") == true)
        s.status.optString("sensor_schedule_group") == s.group
    else s.group == BuildConfig.DEFAULT_GROUP && s.status?.optJSONArray("devices")?.length() == 1
    val target = if (sameGroup) daylightTarget(s.schedule, device, s.timeline, now) else null
    val accent = powerColor(state)
    val reference = Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate().toString()
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
            .background(Brush.linearGradient(listOf(accent.copy(alpha = .12f), SurfaceColor, SurfaceColor)))
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            EnergySymbol(state, 22.dp)
            Text(powerLabel(state), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold, color = accent)
            IconButton(onClick = onSources, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Outlined.Info, "Джерела та актуальність", tint = Quiet, modifier = Modifier.size(19.dp))
            }
        }
        if (target != null) {
            val label = when {
                target.late -> "Затримка за графіком"
                target.awaitingSensor -> "Чекаємо підтвердження"
                target.restoring -> "До повернення світла"
                else -> "До відключення"
            }
            Text(label, style = MaterialTheme.typography.bodyMedium, color = Muted)
            val compact = LocalDensity.current.fontScale > 1.2f
            Text(signedCountdown(target, now), style = MaterialTheme.typography.displaySmall.copy(
                fontSize = if (compact) 34.sp else 42.sp, lineHeight = if (compact) 42.sp else 50.sp),
                fontWeight = FontWeight.Bold, color = if (target.late) PowerOff else MaterialTheme.colorScheme.onSurface)
            val action = when {
                target.late || target.awaitingSensor -> if (target.restoring) "Мали увімкнути" else "Мали вимкнути"
                target.restoring -> "Увімкнуть"
                else -> "Вимкнуть"
            }
            Text(
                action + " " +
                    plannerTime(target.at, reference).let { if (it.startsWith("завтра")) it else "о $it" },
                color = Muted, style = MaterialTheme.typography.bodyMedium
            )
            target.fraction(now)?.let { fraction ->
                PlannedProgress(fraction, if (target.restoring && !target.late) PowerOn else PowerOff,
                    if (target.late) "Плановий час минув: затримка" else "Прогрес до планової зміни")
            }
            Text("За графіком", style = MaterialTheme.typography.labelSmall, color = Quiet)
        } else {
            Text(when (state) {
                "POWER_OFF" -> "Час повернення невідомий"
                "POWER_ON" -> if (s.schedule?.optJSONArray("days")?.objects()?.any {
                    it.optString("date_local") == reference && it.optString("status") == "NoOutages"
                } == true && planIsFresh(s.schedule, now)) "Сьогодні без планових відключень" else "Наступний час ще невідомий"
                else -> "Чекаємо свіжі дані Sensor"
            }, style = MaterialTheme.typography.headlineSmall)
        }
        Text("Дані сенсора · " + friendlyTime(device?.optString("last_observed_at").orEmpty(), now).replace("Сьогодні · ", ""),
            style = MaterialTheme.typography.labelMedium, color = Quiet)
    }
}

@Composable
private fun PlannerPeriod(period: StoryPeriod, reference: String, now: Long, upcoming: Boolean, onOpen: () -> Unit) {
    val current = upcoming && period.start <= now && period.end > now
    val color = powerColor(period.state)
    val startDate = Instant.ofEpochMilli(period.start).atZone(Kyiv).toLocalDate().toString()
    val endDate = Instant.ofEpochMilli(period.end).atZone(Kyiv).toLocalDate().toString()
    val range = if (startDate == endDate)
        "${plannerTime(period.start, startDate)} – ${plannerTime(period.end, startDate)}"
    else "${plannerTime(period.start, reference)} – ${plannerTime(period.end, reference)}"
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onOpen)
            .semantics { contentDescription = "План: ${powerLabel(period.state)}, ${plannerTime(period.start, reference)}–${plannerTime(period.end, reference)}" }
            .padding(vertical = 17.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(Modifier.size(36.dp).background(color.copy(alpha = .1f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            EnergySymbol(period.state, 18.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                if (current) "До ${plannerTime(period.end, reference)}"
                else range,
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold
            )
            val status = when (period.state) {
                "POWER_ON" -> "Зі світлом"
                "POWER_OFF" -> "Без світла"
                else -> "План ще очікуємо"
            }
            Text(if (!current && startDate > reference) dayLabel(startDate) + " · " + status else status,
                color = color, style = MaterialTheme.typography.bodySmall)
        }
        if (period.state != "UNKNOWN") Text(
            minutes(((period.end - if (current) now else period.start) / 60000.0).let { if (current) kotlin.math.ceil(it) else it }),
            color = Quiet, style = MaterialTheme.typography.labelMedium, modifier = Modifier.widthIn(max = 92.dp)
        )
        Icon(Icons.Default.ChevronRight, null, Modifier.size(14.dp), tint = Quiet)
    }
}

@Composable
private fun PlannerSummary(day: JSONObject?, date: String, onOpen: () -> Unit) {
    Surface(
        onClick = onOpen, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Факт за день" },
        color = Color.Transparent, shape = RoundedCornerShape(18.dp)
    ) {
        Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (date == today()) "Сьогодні фактично" else "Фактично за день",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Icon(Icons.Default.ChevronRight, null, tint = Muted, modifier = Modifier.size(17.dp))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                listOf("Без світла" to "actual_outage_minutes", "Зі світлом" to "actual_on_minutes").forEach { (label, key) ->
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        val value = day?.nullableNumber(key)
                        val minimum = value != null && (date == today() || (day?.nullableNumber("unknown_minutes") ?: 0.0) > .01)
                        Text((if (minimum) "≥" else "") + minutes(value), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
                        Text(label, style = MaterialTheme.typography.labelMedium, color = Quiet)
                    }
                }
            }
        }
    }
}
