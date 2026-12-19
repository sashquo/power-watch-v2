package com.example.powerwatchviewer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun DashboardDial(
    day: DashboardDay, state: String, target: DaylightTarget?, onDay: () -> Unit, onSources: () -> Unit
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = TextStyle(
        color = DashboardMuted, fontFamily = DashboardMono,
        fontSize = (12f / (density.fontScale / 1.25f).coerceAtLeast(1f)).sp
    )
    val labels = remember(day.date, style, measurer) {
        listOf(0 to "00", 6 to "06", 12 to "12", 18 to "18").map { (hour, label) ->
            val at = day.date.atTime(hour, 0).atZone(Kyiv).toInstant().toEpochMilli()
            hour to (at to measurer.measure(label, style))
        }
    }
    val clock = localTime(Instant.ofEpochMilli(day.now).toString())
    BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1.1f), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().clickable(role = Role.Button, onClickLabel = "Відкрити день", onClick = onDay)
            .semantics { contentDescription = "Добовий циферблат. Зараз $clock" }) {
            val unit = size.height / 320f
            val radius = 120 * unit
            val origin = center - Offset(radius, radius)
            val bounds = Size(radius * 2, radius * 2)
            fun point(turn: Float, distance: Float): Offset {
                val angle = turn * Math.PI * 2 - Math.PI / 2
                return center + Offset((cos(angle) * distance).toFloat(), (sin(angle) * distance).toFloat())
            }
            drawCircle(DashboardBackground.copy(alpha = .74f), 124 * unit)
            drawCircle(DashboardLine, 124 * unit, style = Stroke(unit))
            for (index in 0 until 144) {
                val hour = index % 6 == 0
                val turn = index / 144f
                drawLine(DashboardMuted.copy(alpha = if (hour) .75f else .34f),
                    point(turn, 131 * unit), point(turn, (if (hour) 137 else 134) * unit), unit)
            }
            repeat(24) { hour ->
                val turn = hour / 24f
                drawLine(DashboardMuted.copy(alpha = .66f), point(turn, 108 * unit),
                    point(turn, (if (hour % 6 == 0) 100 else 105) * unit), unit)
            }
            fun segment(item: ChartInterval, planned: Boolean) {
                val start = chartFraction(item.start, day.start, day.end) * 360
                val span = chartFraction(item.end, day.start, day.end) * 360 - start
                val gap = if (span < 359.9f) minOf(.28f, span * .09f) else 0f
                val effect = if (planned) PathEffect.dashPathEffect(floatArrayOf(2.6f * unit, 2.4f * unit)) else null
                val strength = when {
                    item.state == "UNKNOWN" -> .31f
                    planned -> .78f
                    else -> 1f
                }
                drawArc(dashboardColor(item.state).copy(alpha = strength), start - 90 + gap, span - 2 * gap,
                    false, origin, bounds, style = Stroke(9 * unit, pathEffect = effect))
            }
            day.actual.forEach { segment(it, planned = false) }
            day.planned.forEach { segment(it, planned = true) }
            labels.forEach { (hour, entry) ->
                val (at, label) = entry
                val distance = if (hour == 0 || hour == 12) 147 else 148
                val marker = point(chartFraction(at, day.start, day.end), distance * unit)
                val x = (marker.x - label.size.width / 2f).coerceIn(0f, (size.width - label.size.width).coerceAtLeast(0f))
                val y = (marker.y - label.size.height / 2f).coerceIn(0f, (size.height - label.size.height).coerceAtLeast(0f))
                drawText(label, topLeft = Offset(x, y))
            }
            val current = chartFraction(day.now, day.start, day.end)
            drawLine(DashboardText, point(current, 104 * unit), point(current, 134 * unit), 2 * unit, StrokeCap.Round)
            drawCircle(DashboardBackground, 6.5f * unit, point(current, radius))
            drawCircle(DashboardText, 4.5f * unit, point(current, radius))
        }
        val coreWidth = maxWidth * .54f
        Column(
            Modifier.width(coreWidth).heightIn(min = 66.dp)
                .clickable(role = Role.Button, onClickLabel = "Джерела та актуальність", onClick = onSources),
            verticalArrangement = Arrangement.spacedBy(5.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            DashboardCountdown(target, day.now, state, coreWidth.value)
        }
    }
}

@Composable
private fun DashboardCountdown(target: DaylightTarget?, now: Long, state: String, width: Float) {
    val color = dashboardColor(state)
    val late = target != null && now >= target.at
    val waiting = late && target?.awaitingSensor == true
    val title = when {
        target == null -> "Час за графіком невідомий"
        waiting -> "Чекаємо дані сенсора"
        late -> "Затримка"
        target.restoring -> "До відновлення за графіком"
        else -> "До вимкнення за графіком"
    }
    val density = LocalDensity.current
    val compact = width / density.fontScale < 135
    Text(title, color = DashboardText, fontFamily = DashboardMono, textAlign = TextAlign.Center,
        fontSize = if (compact) 9.sp else 10.sp, lineHeight = if (compact) 13.sp else 16.sp)
    val simple = when {
        target == null -> "—"
        waiting -> localTime(Instant.ofEpochMilli(target.at).toString())
        else -> null
    }
    if (simple != null) {
        Text(simple, color = color, fontFamily = DashboardDisplay, fontSize = 24.sp, textAlign = TextAlign.Center)
        return
    }
    checkNotNull(target)
    val duration = abs(target.at - now)
    val minutes = if (late) duration / 60_000 else (duration + 59_999) / 60_000
    val hours = minutes / 60
    val remainder = minutes % 60
    val measurer = rememberTextMeasurer()
    fun countdown() = buildAnnotatedString {
        if (late) append("−")
        if (hours > 0) {
            append(hours.toString())
            withStyle(SpanStyle(fontSize = 10.sp)) { append(" год ") }
        }
        if (hours == 0L || remainder > 0) {
            append(remainder.toString())
            withStyle(SpanStyle(fontSize = 10.sp)) { append(" хв") }
        }
    }
    val max = with(density) { width.dp.toPx() }
    val nominal = minOf(width * .29f / density.fontScale.coerceAtLeast(1f), 52f)
    val measured = measurer.measure(countdown(),
        TextStyle(fontFamily = DashboardDisplay, fontSize = nominal.sp), softWrap = false).size.width
    val numberSize = (nominal * (max / measured.coerceAtLeast(1)).coerceAtMost(1f) * .95f).sp
    Text(countdown(), fontFamily = DashboardDisplay, fontSize = numberSize,
        lineHeight = numberSize * 1.14f, maxLines = 1, softWrap = false, textAlign = TextAlign.Center,
        style = TextStyle(brush = Brush.verticalGradient(listOf(DashboardText, color))))
    if (late) {
        Text("За графіком о ${localTime(Instant.ofEpochMilli(target.at).toString())}",
            color = DashboardMuted, fontFamily = DashboardMono, fontSize = 9.sp, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun DashboardPowerIcon(state: String, color: androidx.compose.ui.graphics.Color, modifier: Modifier) {
    Canvas(modifier) {
        val unit = size.minDimension / 24
        fun p(x: Float, y: Float) = Offset(x * unit, y * unit)
        if (state == "UNKNOWN") {
            drawLine(color, p(7f, 12f), p(17f, 12f), 2 * unit, StrokeCap.Round)
        } else {
            val bolt = Path().apply {
                moveTo(13 * unit, 2 * unit)
                lineTo(4 * unit, 14 * unit)
                lineTo(10.5f * unit, 14 * unit)
                lineTo(9 * unit, 22 * unit)
                lineTo(20 * unit, 9 * unit)
                lineTo(13 * unit, 9 * unit)
                close()
            }
            if (state == "POWER_ON") drawPath(bolt, color)
            else {
                drawPath(bolt, color, style = Stroke(1.6f * unit))
                drawLine(color, p(3f, 21f), p(21f, 3f), 1.9f * unit, StrokeCap.Round)
            }
        }
    }
}
