package com.example.powerwatchviewer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.time.Instant
import kotlin.math.roundToInt

@Composable
internal fun ArcHome(
    s: ViewerState, model: ViewerModel?, onDay: (String) -> Unit, onChanges: (String?) -> Unit
) {
    val now = liveClock()
    val today = Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate()
    val palette = arcPalette()
    val device = s.status?.optJSONArray("devices")?.objects()?.find { it.optString("device_id") == s.deviceId }
    val state = effectiveState(device, now)
    val timeline = s.timeline?.takeIf { it.optString("date_local") == today.toString() }
    val plans = remember(s.schedule, timeline, today, now) {
        listOf(homePlanDay(s.schedule, today, now, timeline), homePlanDay(s.schedule, today.plusDays(1), now))
    }
    val day = remember(plans[0], timeline, device, now) { arcDay(plans[0], timeline, device, now) }
    val forecast = homeForecast(s, device, now, plans)
    val recent = remember(s.changes, s.group, s.scheduleThreshold) {
        s.changes.filter { matchesViewerGroup(it, s.group) && changeSubstantive(it, s.scheduleThreshold) }
            .sortedByDescending { timestamp(it.optString("detected_at")) ?: Long.MIN_VALUE }
            .take(2)
    }
    var sources by rememberSaveable { mutableStateOf(false) }
    var chosen by remember(today, s.deviceId) { mutableStateOf<ChartInterval?>(null) }
    LaunchedEffect(today) { model?.selectDate(today.toString()) }

    Column(
        Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(top = 2.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ArcStatus(state, palette, Modifier.align(Alignment.Start)) { sources = true }
        ArcDial(day, forecast.target, palette, onDay = { onDay(today.toString()) }, onSources = { sources = true })
        ArcDayContext(day, device, state, plans.first(), palette)
        Spacer(Modifier.height(18.dp))
        ArcEvents(forecast.events, day, palette)
        Spacer(Modifier.height(24.dp))
        ArcIntervals(day, palette) { chosen = it }
        Spacer(Modifier.height(24.dp))
        ArcBalance(day, palette) { onDay(today.toString()) }
        if (recent.isNotEmpty()) {
            Spacer(Modifier.height(26.dp))
            ArcRecentChanges(recent, palette, onChanges)
        }
        Spacer(Modifier.height(20.dp))
        ArcFooter(device, plans.first(), s.schedule, now, palette) { sources = true }
    }
    if (sources) SourcesSheet(s) { sources = false }
    chosen?.let { period ->
        val item = JSONObject(period.item.toString())
            .put("start", Instant.ofEpochMilli(period.start).toString())
            .put("end", Instant.ofEpochMilli(period.end).toString())
            .put("state", period.state)
            .put("ongoing", day.active(period))
        IntervalDetails(day.frame, item, planned = false) { chosen = null }
    }
}

@Composable
private fun ArcStatus(state: String, palette: ArcPalette, modifier: Modifier, onSources: () -> Unit) {
    val color = palette.ink(state)
    Row(
        modifier.clip(CircleShape).background(palette.background.copy(alpha = if (palette.dark) .91f else .97f))
            .border(1.dp, color.copy(alpha = .58f), CircleShape)
            .clickable(role = Role.Button, onClickLabel = "Джерела та актуальність", onClick = onSources)
            .heightIn(min = 48.dp).padding(start = 11.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ArcPowerIcon(state, color, Modifier.size(21.dp))
        Text(if (state == "UNKNOWN") "Немає даних" else powerLabel(state),
            color = color, fontFamily = ArcDisplay, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

@Composable
private fun ArcPowerIcon(state: String, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val unit = size.width / 24
        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
        if (state == "UNKNOWN") {
            drawCircle(color, 8f * unit, style = Stroke(1.6f * unit))
            drawLine(color, point(8f, 12f), point(16f, 12f), 1.7f * unit, StrokeCap.Round)
        } else {
            val bolt = Path().apply {
                moveTo(13f * unit, 2f * unit)
                lineTo(3f * unit, 14f * unit)
                lineTo(10f * unit, 14f * unit)
                lineTo(9f * unit, 22f * unit)
                lineTo(19f * unit, 10f * unit)
                lineTo(12f * unit, 10f * unit)
                close()
            }
            if (state == "POWER_ON") drawPath(bolt, color)
            else {
                drawPath(bolt, color, style = Stroke(1.6f * unit))
                drawLine(color, point(3f, 21f), point(21f, 3f), 1.8f * unit, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun ArcDayContext(day: ArcDay, device: JSONObject?, state: String, plan: JSONObject, palette: ArcPalette) {
    val run = day.run
    val transition = timestamp(device?.optString("last_transition_at"))
    val since = if (run != null && transition == run.start) {
        val action = if (run.state == "POWER_OFF") "Вимкнули" else "Увімкнули"
        val duration = arcDuration(run.end - run.start).replace(' ', '\u00a0')
        "$action о ${localTime(Instant.ofEpochMilli(run.start).toString())} · $duration"
    } else null
    val note = when {
        plan.optString("day_status") == "EmergencyShutdowns" -> "Екстрені відключення"
        day.planned.all { it.state == "UNKNOWN" } -> "Графік очікується"
        !plan.optBoolean("schedule_verified") -> "Збережений план"
        else -> null
    }
    listOfNotNull(since ?: "Стан не підтверджено".takeIf { state == "UNKNOWN" }, note).forEach {
        Text(it, color = palette.muted, fontFamily = ArcBody, fontWeight = FontWeight.Medium,
            fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ArcEvents(events: List<PlannedPowerEvent>, day: ArcDay, palette: ArcPalette) {
    val compact = LocalDensity.current.fontScale > 1.25f
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        events.forEachIndexed { index, event ->
            if (index == 1) Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(18.dp), tint = palette.muted)
            val color = palette.ink(event.state)
            val zoned = event.at?.let { Instant.ofEpochMilli(it).atZone(Kyiv) }
            val label = if (event.state == "POWER_ON") "Відновлення" else "Вимкнення"
            val shape = RoundedCornerShape(19.dp)
            Column(
                Modifier.weight(1f).fillMaxHeight().heightIn(min = 79.dp).clip(shape)
                    .background(Brush.verticalGradient(listOf(
                        if (zoned != null) color.copy(alpha = .10f) else palette.surface, palette.surface
                    )))
                    .border(1.dp, palette.edge, shape)
                    .semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                if (zoned != null) Box(Modifier.padding(horizontal = 12.dp).fillMaxWidth().height(2.dp)
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, palette.color(event.state), Color.Transparent))))
                else Spacer(Modifier.height(2.dp))
                Column(Modifier.fillMaxWidth().padding(start = 11.dp, end = 9.dp, top = 8.dp, bottom = 10.dp)) {
                    Text(label, color = if (zoned != null) color else palette.muted, fontFamily = ArcBody,
                        fontWeight = FontWeight.Bold, fontSize = if (compact) 10.sp else 12.sp, lineHeight = 14.sp)
                    Text(event.at?.let { localTime(Instant.ofEpochMilli(it).toString()) } ?: "—",
                        color = palette.text, fontFamily = ArcDisplay, fontWeight = FontWeight.SemiBold,
                        style = TextStyle(fontFeatureSettings = "tnum"), fontSize = if (compact) 20.sp else 28.sp,
                        lineHeight = if (compact) 25.sp else 33.sp, maxLines = 1)
                    zoned?.toLocalDate()?.takeIf { it != day.date }?.let {
                        Text(dayLabel(it.toString(), day.date.toString()), color = palette.muted, fontFamily = ArcBody, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ArcIntervals(day: ArcDay, palette: ArcPalette, onOpen: (ChartInterval) -> Unit) {
    var all by rememberSaveable(day.date.toString()) { mutableStateOf(false) }
    val history = day.actual.asReversed().filterNot {
        day.run != null && it.state == "UNKNOWN" && it.start >= day.run.end
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (!day.hasMeasurements) {
            Text("Сьогодні ще немає вимірювань", color = palette.muted, fontFamily = ArcBody, fontSize = 13.sp)
            return@Column
        }
        val visible = if (all) history else history.take(5)
        visible.forEach { period ->
            val active = day.active(period)
            val tint = palette.color(period.state)
            val ink = palette.ink(period.state)
            val shape = RoundedCornerShape(15.dp)
            val date = day.date.toString()
            val from = intervalClock(Instant.ofEpochMilli(period.start).toString(), date)
            val until = if (active) "зараз" else intervalClock(Instant.ofEpochMilli(period.end).toString(), date)
            val duration = arcDuration(period.end - period.start)
            Row(
                Modifier.fillMaxWidth().clip(shape)
                    .background(if (active) Brush.horizontalGradient(listOf(tint.copy(alpha = .22f), tint.copy(alpha = .07f), palette.surface))
                        else Brush.verticalGradient(listOf(palette.surface, palette.background)))
                    .border(1.dp, if (active) tint.copy(alpha = .52f) else palette.edge, shape)
                    .clickable(role = Role.Button, onClickLabel = "Деталі інтервалу") { onOpen(period) }
                    .semantics { contentDescription = "Факт: ${powerLabel(period.state)}, $from–$until, $duration" }
                    .heightIn(min = 54.dp).padding(horizontal = 11.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Box(Modifier.size(30.dp).background(tint.copy(alpha = .15f), RoundedCornerShape(9.dp)),
                    contentAlignment = Alignment.Center) {
                    ArcPowerIcon(period.state, ink, Modifier.size(17.dp))
                }
                Text("$from — $until", Modifier.weight(1f), color = palette.text, fontFamily = ArcBody,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, fontSize = 14.sp,
                    lineHeight = 18.sp, style = TextStyle(fontFeatureSettings = "tnum"))
                Text(
                    if (active && period.end != day.now) "Виміряно $duration" else duration,
                    Modifier.widthIn(max = 126.dp), color = ink, fontFamily = ArcBody, fontWeight = FontWeight.Bold,
                    fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.End
                )
            }
        }
        if (history.size > 5) Text(
            if (all) "Згорнути" else "Усі інтервали", color = palette.muted,
            fontFamily = ArcBody, fontWeight = FontWeight.Bold, fontSize = 13.sp,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { all = !all }.padding(12.dp)
        )
    }
}

@Composable
private fun ArcBalance(day: ArcDay, palette: ArcPalette, onOpen: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .clickable(role = Role.Button, onClickLabel = "Відкрити план і факт", onClick = onOpen)
        .semantics { contentDescription = "План і факт" }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            ArcBalanceColumn("Світло сьогодні", day.light, day, palette.on, palette.onInk, palette, Modifier.weight(1f))
            ArcBalanceColumn("Без світла сьогодні", day.outage, day, palette.off, palette.offInk, palette, Modifier.weight(1f))
        }
        if (day.unmeasured >= 60_000) {
            Text("Без даних · ${arcDuration(day.unmeasured)}", color = palette.muted, fontFamily = ArcBody, fontSize = 12.sp)
        }
    }
}

@Composable
private fun ArcBalanceColumn(
    title: String, value: Long, day: ArcDay, color: Color, ink: Color, palette: ArcPalette, modifier: Modifier
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, color = palette.muted, fontFamily = ArcBody, fontSize = 12.sp)
        val fill = if (day.elapsed > 0) (value.toDouble() / day.elapsed * 20).roundToInt().coerceIn(0, 20) else 0
        Row(Modifier.fillMaxWidth().height(21.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            repeat(20) { cell ->
                Box(Modifier.weight(1f).fillMaxHeight().background(
                    if (cell < fill) color else palette.edge.copy(alpha = .68f), RoundedCornerShape(2.dp)))
            }
        }
        Text(if (day.hasMeasurements) arcDuration(value) else "—", color = ink, fontFamily = ArcDisplay,
            fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp)
        if (day.elapsed > 0) Text("із ${arcDuration(day.elapsed)}", color = palette.muted, fontFamily = ArcBody, fontSize = 11.sp)
    }
}

@Composable
private fun ArcRecentChanges(recent: List<JSONObject>, palette: ArcPalette, onOpen: (String?) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Останні зміни", Modifier.weight(1f), color = palette.muted, fontFamily = ArcDisplay,
                fontWeight = FontWeight.SemiBold, fontSize = 11.sp, letterSpacing = 1.4.sp)
            Text("Усі", Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { onOpen(null) }
                .heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 10.dp),
                color = palette.text, fontFamily = ArcBody, fontSize = 12.sp)
        }
        recent.forEach { change ->
            val days = change.optJSONArray("days")?.objects().orEmpty()
            val day = days.firstOrNull { it.optString("date_local") == today() }
                ?: days.firstOrNull { it.optString("date_local") > today() } ?: days.firstOrNull()
            val edits = day?.let(::changeTimes).orEmpty()
            val edit = edits.firstOrNull()
            val impact = changeImpact(change)
            val delta = impact.delta ?: 0.0
            val tint = when {
                delta > 0 -> palette.offInk
                delta < 0 -> palette.onInk
                else -> palette.muted
            }
            val icon = when {
                edit?.kind == "published" -> Icons.Default.CalendarToday
                delta > 0 -> Icons.AutoMirrored.Filled.TrendingUp
                delta < 0 -> Icons.AutoMirrored.Filled.TrendingDown
                else -> Icons.Default.History
            }
            val shape = RoundedCornerShape(15.dp)
            Row(Modifier.fillMaxWidth().clip(shape).background(palette.surface).border(1.dp, palette.edge, shape)
                .clickable(role = Role.Button, onClickLabel = "Деталі зміни") { onOpen(change.optString("id")) }
                .padding(11.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(29.dp).background(tint.copy(alpha = .14f), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center) {
                    Icon(icon, null, Modifier.size(16.dp), tint = tint)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val recorded = change.optString("detected_at")
                    val recordedDate = timestamp(recorded)?.let { Instant.ofEpochMilli(it).atZone(Kyiv).toLocalDate().toString() }
                    val appliesTo = day?.optString("date_local")?.takeIf { it != recordedDate }
                    Text(friendlyTime(recorded) + (appliesTo?.let { " · ${dayLabel(it)}" } ?: ""),
                        color = palette.muted, fontFamily = ArcBody, fontSize = 12.sp)
                    Text(buildAnnotatedString {
                        edit?.before?.let {
                            withStyle(SpanStyle(color = palette.muted, textDecoration = TextDecoration.LineThrough)) { append(it) }
                            append(" → ")
                        }
                        append(edit?.after ?: if (edit?.before != null) "Скасовано" else "Графік змінено")
                    }, color = palette.text, fontFamily = ArcBody, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    impact.value?.let { Text(it, color = tint, fontFamily = ArcBody, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                }
            }
        }
    }
}

@Composable
private fun ArcFooter(
    device: JSONObject?, day: JSONObject, schedule: JSONObject?, now: Long, palette: ArcPalette, onSources: () -> Unit
) {
    fun displayedTime(value: String): String = friendlyTime(value, now).removePrefix("Сьогодні · ")
    val sensor = device?.optString("last_observed_at").orEmpty()
    val checked = day.optString("schedule_checked_at").takeIf { timestamp(it) != null }
        ?: schedule?.optString("fetched_at").orEmpty()
    val hasPlan = day.optString("day_status") in listOf("ScheduleApplies", "NoOutages")
    val plan = if (hasPlan && !day.optBoolean("schedule_verified")) "Збережений графік" else "Графік"
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.edge))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClickLabel = "Джерела та актуальність", onClick = onSources)
            .heightIn(min = 48.dp).padding(vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Сенсор ${displayedTime(sensor)}", Modifier.weight(1f), color = palette.muted,
                fontFamily = ArcBody, fontSize = 12.sp)
            Text("$plan ${displayedTime(checked)}", Modifier.weight(1f), color = palette.muted,
                fontFamily = ArcBody, fontSize = 12.sp, textAlign = TextAlign.End)
        }
    }
}
