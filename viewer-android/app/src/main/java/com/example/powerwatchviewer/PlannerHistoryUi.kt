package com.example.powerwatchviewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun PlannerHistory(s: ViewerState, model: ViewerModel?, onDay: (String) -> Unit) {
    val reference = today()
    val days = remember(s.analytics?.toString(), s.days, reference) { datedAnalytics(s.analytics, s.days, reference) }
    var visible by rememberSaveable(s.days, s.group, s.deviceId) { mutableIntStateOf(3) }
    LaunchedEffect(s.days, s.deviceId, s.syncedAt, reference) { model?.refreshComparison() }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(7, 30).forEach { count ->
            CompactFilter(s.days == count, "$count днів") { model?.selectDays(count) }
        }
    }
    val amounts = days.mapNotNull(::measuredDuration)
    val total = if (amounts.isEmpty()) null else s.analytics?.optJSONObject("totals")?.nullableNumber("actual_outage_minutes") ?: amounts.sum()
    val incomplete = total != null && days.any { !measurementComplete(it, reference) }
    Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("Без світла", style = MaterialTheme.typography.bodyMedium, color = Muted)
        Text((if (incomplete) "≥" else "") + minutes(total),
            style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.SemiBold)
        periodTrend(s.analytics, s.previousAnalytics, reference)?.let { trend ->
            Text(signedMinutes(trend.delta) + " / день проти попередніх ${s.days}",
                style = MaterialTheme.typography.bodySmall,
                color = if (trend.delta > 0) PowerOff else if (trend.delta < 0) PowerOn else Muted)
        }
    }
    PairedWeekBars(days, onDay)
    Text("По днях", Modifier.padding(top = 14.dp), style = MaterialTheme.typography.titleMedium)
    days.asReversed().take(visible).forEach { day ->
        val actual = measuredDuration(day)
        val planned = day.nullableNumber("planned_outage_minutes")
        val partial = actual != null && !measurementComplete(day, reference)
        val scale = dailyScale(listOf(day))
        Column(
            Modifier.fillMaxWidth().clickable { onDay(day.getString("date_local")) }.padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(dayLabel(day.getString("date_local")), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Text((if (partial) "≥" else "") + durationClock(actual), color = if (actual == null) Muted else PowerOff,
                    style = MaterialTheme.typography.labelLarge)
                Text("/ " + durationClock(planned), color = Muted, style = MaterialTheme.typography.labelLarge)
            }
            DurationTrack(actual, scale, false)
            DurationTrack(planned, scale, true)
            completeDayDelta(day, reference)?.let { delta ->
                Text(signedMinutes(delta) + " до плану", color = if (delta > 0) PowerOff else if (delta < 0) PowerOn else Muted,
                    style = MaterialTheme.typography.labelSmall)
            }
        }
        HorizontalDivider(color = Hairline)
    }
    if (visible < days.size) TextButton(onClick = { visible = (visible + 7).coerceAtMost(days.size) }, modifier = Modifier.fillMaxWidth()) {
        Text("Показати більше")
    }
}
