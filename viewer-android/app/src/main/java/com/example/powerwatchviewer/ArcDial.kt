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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun ArcDial(day: ArcDay, target: DaylightTarget?, palette: ArcPalette, onDay: () -> Unit, onSources: () -> Unit) {
    val time = arcMotion(active = true)
    val measurer = rememberTextMeasurer()
    val fontScale = LocalDensity.current.fontScale
    val tickStyle = TextStyle(
        fontSize = (10f / (fontScale / 1.2f).coerceAtLeast(1f)).sp,
        fontFamily = ArcBody, fontWeight = FontWeight.Bold,
        color = palette.muted, shadow = if (palette.dark) Shadow(Color.Black, blurRadius = 4f) else null
    )
    val tickLabels = listOf("00:00 · 24:00", "06:00", "12:00", "18:00")
    val tickLayouts = tickLabels.map { measurer.measure(it, tickStyle) }
    val markerLayout = measurer.measure("зараз", tickStyle.copy(color = palette.text))
    val ticks = remember(day.date) { (0..18 step 6).map { day.date.atTime(it, 0).atZone(Kyiv).toInstant().toEpochMilli() } }
    val cursor = chartFraction(day.now, day.start, day.end)
    val clock = localTime(Instant.ofEpochMilli(day.now).toString())
    BoxWithConstraints(Modifier.widthIn(max = 344.dp).fillMaxWidth().aspectRatio(1f),
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()
            .clickable(role = Role.Button, onClickLabel = "Відкрити день", onClick = onDay)
            .semantics { contentDescription = "Добовий циферблат. Зараз $clock" }) {
            val unit = size.minDimension / 340
            val ring = 124 * unit
            fun point(fraction: Float, distance: Float): Offset {
                val radians = fraction * 2 * Math.PI - Math.PI / 2
                return center + Offset((cos(radians) * distance).toFloat(), (sin(radians) * distance).toFloat())
            }

            fun arc(interval: ChartInterval, planned: Boolean, glow: Boolean) {
                val start = chartFraction(interval.start, day.start, day.end) * 360
                val end = chartFraction(interval.end, day.start, day.end) * 360
                val gap = if (end - start < 359.9f) minOf(.48f, (end - start) * .10f) else 0f
                val sweep = end - start - gap * 2
                val angle = start - 90 + gap
                val color = palette.color(interval.state)
                val bounds = Size(ring * 2, ring * 2)
                val origin = center - Offset(ring, ring)
                if (glow) {
                    drawArc(color.copy(alpha = .10f), angle, sweep, false, origin, bounds, style = Stroke(29 * unit))
                    drawArc(color.copy(alpha = .24f), angle, sweep, false, origin, bounds, style = Stroke(21 * unit))
                }
                val dashed = if (planned) PathEffect.dashPathEffect(floatArrayOf(2f * unit, 3f * unit)) else null
                val strength = when {
                    interval.state == "UNKNOWN" -> if (planned) .34f else .22f
                    planned -> if (palette.dark) .52f else .67f
                    else -> 1f
                }
                drawArc(color.copy(alpha = strength), angle, sweep, false, origin, bounds,
                    style = Stroke(14 * unit, pathEffect = dashed))
            }

            val phase = time.value
            drawCircle(palette.edge.copy(alpha = .68f), ring, style = Stroke(20 * unit))
            drawCircle(palette.off.copy(alpha = .33f), ring + 12 * unit, style = Stroke(
                unit, pathEffect = PathEffect.dashPathEffect(floatArrayOf(unit, 7 * unit), phase * unit * 2)
            ))
            val core = ring - 32 * unit
            val centerFill = if (palette.dark) listOf(Color(0xFF29160E), palette.background)
                else listOf(palette.surface, Color(0xFFF4E2D2))
            drawCircle(Brush.radialGradient(centerFill, center - Offset(0f, core * .28f), core * 1.35f), radius = core)
            drawCircle(palette.edge, radius = core, style = Stroke(unit))

            day.actual.forEach { arc(it, planned = false, glow = day.active(it) && it.state == "POWER_OFF") }
            day.planned.forEach { arc(it, planned = true, glow = false) }
            var hour = Instant.ofEpochMilli(day.start).atZone(Kyiv)
            while (hour.toInstant().toEpochMilli() < day.end) {
                val fraction = chartFraction(hour.toInstant().toEpochMilli(), day.start, day.end)
                val major = hour.hour % 6 == 0
                drawLine(
                    palette.muted.copy(alpha = if (major) .86f else .38f),
                    point(fraction, ring - 15 * unit), point(fraction, ring - (if (major) 24 else 19) * unit),
                    strokeWidth = (if (major) 1.5f else 1f) * unit
                )
                hour = hour.plusHours(1)
            }
            fun labelBounds(anchor: Offset, width: Int, height: Int): Rect {
                val x = (anchor.x - width / 2f).coerceIn(0f, (size.width - width).coerceAtLeast(0f))
                val y = (anchor.y - height / 2f).coerceIn(0f, (size.height - height).coerceAtLeast(0f))
                return Rect(x, y, x + width, y + height)
            }
            val labelRects = ticks.zip(tickLayouts).map { (at, measured) ->
                val direction = chartFraction(at, day.start, day.end)
                val radius = if (direction in .12f..0.38f || direction in .62f..0.88f) ring + 34 * unit else ring + 26 * unit
                val bounds = labelBounds(point(direction, radius), measured.size.width, measured.size.height)
                drawText(measured, topLeft = bounds.topLeft)
                bounds
            }

            val tip = point(cursor, ring)
            drawLine(palette.text, point(cursor, ring - 28 * unit), point(cursor, ring + 12 * unit),
                strokeWidth = 2 * unit, cap = StrokeCap.Round)
            val pulse = (phase % 2.2f) / 2.2f
            drawCircle(palette.text.copy(alpha = .42f * (1 - pulse)), (6f + 8 * pulse) * unit, tip, style = Stroke(unit))
            drawCircle(palette.text, 4.5f * unit, tip)
            val markerPosition = listOf(0f, -.055f, .055f, -.10f, .10f).firstNotNullOfOrNull { offset ->
                val anchor = point(cursor + offset, ring + 29 * unit)
                labelBounds(anchor, markerLayout.size.width, markerLayout.size.height)
                    .takeIf { candidate -> labelRects.none { it.inflate(4 * unit).overlaps(candidate) } }
            }
            markerPosition?.let { drawText(markerLayout, topLeft = it.topLeft) }
        }
        val coreWidth = maxWidth * .52f
        Column(
            Modifier.width(coreWidth).heightIn(min = 48.dp, max = coreWidth)
                .clickable(role = Role.Button, onClickLabel = "Джерела та актуальність", onClick = onSources)
                .padding(horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
        ) {
            ArcCountdown(target, day.now, coreWidth.value, palette)
        }
    }
}

@Composable
private fun ArcCountdown(target: DaylightTarget?, now: Long, width: Float, palette: ArcPalette) {
    val past = target != null && now >= target.at
    val label = when {
        target == null -> "Час за графіком невідомий"
        past && target.awaitingSensor -> "Чекаємо дані сенсора"
        past -> "Затримка"
        target.restoring -> "До відновлення"
        else -> "До вимкнення"
    }
    val density = LocalDensity.current
    val scale = density.fontScale
    val compact = width / scale < 131f
    Text(label, color = palette.muted, fontFamily = ArcBody, fontWeight = FontWeight.Bold,
        fontSize = if (compact) 10.sp else 12.sp, lineHeight = if (compact) 13.sp else 15.sp, textAlign = TextAlign.Center)
    if (target != null && !past) Text("за графіком", color = palette.muted, fontFamily = ArcBody, fontWeight = FontWeight.Bold,
        fontSize = if (compact) 9.sp else 10.sp, lineHeight = 12.sp, textAlign = TextAlign.Center)
    if (target == null) {
        Text("—", color = palette.text, fontFamily = ArcDisplay, fontWeight = FontWeight.Bold, fontSize = 31.sp)
        return
    }
    if (past && target.awaitingSensor) {
        Text(localTime(Instant.ofEpochMilli(target.at).toString()), color = palette.text,
            fontFamily = ArcDisplay, fontWeight = FontWeight.SemiBold, fontSize = if (compact) 17.sp else 24.sp)
        return
    }
    val duration = kotlin.math.abs(target.at - now)
    val total = if (past) duration / 60000 else (duration + 59_999) / 60000
    val hour = total / 60
    val minute = total % 60
    val measurer = rememberTextMeasurer()
    val unitSize = (if (compact) 9 else 11).sp
    val timeText: (androidx.compose.ui.unit.TextUnit) -> androidx.compose.ui.text.AnnotatedString = { number ->
        buildAnnotatedString {
            withStyle(SpanStyle(fontSize = number, fontWeight = FontWeight.Bold)) {
                if (past) append("−")
                append(if (hour > 0) "$hour" else "$minute")
            }
            withStyle(SpanStyle(fontSize = unitSize, color = palette.muted)) {
                append(if (hour > 0) " год " else " хв")
            }
            if (hour > 0 && minute > 0) {
                withStyle(SpanStyle(fontSize = number, fontWeight = FontWeight.Bold)) { append("$minute") }
                withStyle(SpanStyle(fontSize = unitSize, color = palette.muted)) { append(" хв") }
            }
        }
    }
    val style = TextStyle(fontFamily = ArcDisplay, fontFeatureSettings = "tnum")
    val targetSize = if (hour > 0) width * .295f else width * .34f
    val maxWidth = with(density) { (width - 12f).dp.toPx() }
    val preferredSize = (targetSize / scale.coerceAtLeast(1f)).coerceIn(17f, 54f)
    val textWidth = measurer.measure(timeText(preferredSize.sp), style, softWrap = false).size.width
    val number = (preferredSize * (maxWidth / textWidth.coerceAtLeast(1)).coerceAtMost(1f) * .99f).sp
    val display = if (palette.dark) Brush.verticalGradient(
        listOf(Color(0xFFFFF6EC), Color(0xFFFFB27A), palette.off)
    ) else Brush.verticalGradient(listOf(palette.text, palette.offInk))
    Text(
        timeText(number),
        style = style.copy(brush = display), textAlign = TextAlign.Center, lineHeight = number * 1.15f,
        maxLines = 1, softWrap = false
    )
    if (past) Text("За графіком о ${localTime(Instant.ofEpochMilli(target.at).toString())}", color = palette.muted,
        fontFamily = ArcBody, fontSize = if (compact) 9.sp else 11.sp, lineHeight = 14.sp, textAlign = TextAlign.Center)
}
