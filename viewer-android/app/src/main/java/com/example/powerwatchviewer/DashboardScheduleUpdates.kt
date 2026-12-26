package com.example.powerwatchviewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal data class DashboardScheduleUpdate(
    val id: String,
    val date: LocalDate,
    val detectedAt: Long,
    val published: Boolean,
    val delta: Double?,
    val graphic: ScheduleChangeGraphic
)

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
            val published = graphic.before.isEmpty() && graphic.after.isNotEmpty() &&
                day.optJSONArray("changes")?.objects().orEmpty().any { it.optString("type") == "published" }
            if (!published && graphic.changed.isEmpty()) continue
            val delta = if (published) null else {
                fun outageMinutes(intervals: List<ChartInterval>): Double = intervals.filter { it.state == "POWER_OFF" }
                    .sumOf { it.end - it.start } / 60_000.0
                outageMinutes(graphic.after) - outageMinutes(graphic.before)
            }
            updates[date] = DashboardScheduleUpdate(id, date, detectedAt, published, delta, graphic)
        }
    }
    return dates.mapNotNull(updates::get)
}

@Composable
internal fun DashboardScheduleUpdates(
    changes: List<JSONObject>, group: String, threshold: Int, today: LocalDate, onOpen: (String?) -> Unit
) {
    val updates = remember(changes, group, threshold, today) { dashboardScheduleUpdates(changes, group, threshold, today) }
    if (updates.isEmpty()) return

    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Новий графік", Modifier.weight(1f), color = DashboardText, fontFamily = DashboardDisplay, fontSize = 13.sp)
            Text("Усі", Modifier.clickable(role = Role.Button) { onOpen(null) }.heightIn(min = 48.dp)
                .wrapContentHeight().padding(start = 12.dp), color = DashboardMuted, fontFamily = DashboardMono, fontSize = 11.sp)
        }

        for (update in updates) {
            val delta = update.delta ?: 0.0
            val (icon, description, color) = when {
                update.published -> Triple(Icons.Filled.CalendarToday, "Опубліковано графік", DashboardMuted)
                delta > 0 -> Triple(Icons.AutoMirrored.Filled.TrendingUp, "Більше без світла", dashboardColor("POWER_OFF"))
                delta < 0 -> Triple(Icons.AutoMirrored.Filled.TrendingDown, "Менше без світла", dashboardColor("POWER_ON"))
                else -> Triple(Icons.Filled.AccessTime, "Оновлено час графіка", DashboardMuted)
            }
            val shape = RoundedCornerShape(14.dp)
            Column(
                Modifier.fillMaxWidth().clip(shape).background(DashboardPanel).border(1.dp, DashboardLine, shape)
                    .clickable(role = Role.Button, onClickLabel = "Деталі зміни") { onOpen(update.id) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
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
                ScheduleChangeTracks(update.graphic, fullDay = false, firstPublication = update.published, dashboard = true)
            }
        }
    }
}
