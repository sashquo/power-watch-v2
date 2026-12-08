package com.example.powerwatchviewer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.time.Instant

internal data class GlassTick(val tick: AxisTick, val anchor: Float, val left: Float, val lane: Int)

internal fun staggerGlassTicks(
    ticks: List<AxisTick>, start: Long, end: Long, width: Float,
    gap: Float, maxLanes: Int, measure: (String) -> Float
): List<GlassTick> {
    if (ticks.isEmpty() || width <= 0f) return emptyList()
    val ordered = (listOf(ticks.first(), ticks.last()) + ticks).distinct()
    val lanes = List(maxLanes) { mutableListOf<ClosedFloatingPointRange<Float>>() }
    return ordered.mapNotNull { tick ->
        val w = measure(tick.label)
        if (w > width) return@mapNotNull null
        val anchor = chartFraction(tick.at, start, end) * width
        val left = (anchor - w / 2).coerceIn(0f, width - w)
        val lane = lanes.indexOfFirst { row -> row.none { left < it.endInclusive + gap && left + w + gap > it.start } }
        if (lane < 0) return@mapNotNull null
        lanes[lane] += left..(left + w)
        GlassTick(tick, anchor, left, lane)
    }.sortedBy { it.tick.at }
}

@Composable
internal fun GlassPlanTrack(day: JSONObject, now: Long?, palette: GlassPalette, onOpen: () -> Unit) {
    val intervals = remember(day) { glassPlanIntervals(day) }
    val ticks = remember(day, intervals) { glassBoundaryTicks(day, intervals) }
    val from = timestamp(day.optString("start"))!!
    val to = timestamp(day.optString("end"))!!
    val date = day.getString("date_local")
    val description = intervals.joinToString(", ") {
        val start = intervalClock(Instant.ofEpochMilli(it.start).toString(), date)
        val end = intervalClock(Instant.ofEpochMilli(it.end).toString(), date)
        "${powerLabel(it.state)} $start–$end"
    }
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val style = TextStyle(color = palette.muted, fontSize = 10.5.sp, fontFeatureSettings = "tnum")
    val cursorStyle = style.copy(color = palette.text, fontSize = 11.sp)
    val rowHeight = 14.dp * density.fontScale.coerceAtLeast(1f)
    val cursorTime = now?.takeIf { it in from until to }
    BoxWithConstraints(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Відкрити день", onClick = onOpen)
        .semantics { contentDescription = "План: $description" }) {
        val placed = remember(ticks, maxWidth, density, style) {
            staggerGlassTicks(ticks, from, to, with(density) { maxWidth.toPx() }, with(density) { 5.dp.toPx() }, 3) {
                measurer.measure(it, style).size.width.toFloat()
            }
        }
        val rows = (placed.maxOfOrNull { it.lane } ?: 0) + 1
        Canvas(Modifier.fillMaxWidth().height(52.dp + rowHeight * rows)) {
            val barTop = 23.dp.toPx()
            val barHeight = 15.dp.toPx()
            val barBottom = barTop + barHeight
            val radius = CornerRadius(barHeight / 2)
            val shape = Path().apply { addRoundRect(RoundRect(0f, barTop, size.width, barBottom, radius)) }
            clipPath(shape) {
                intervals.forEach { part ->
                    val left = chartFraction(part.start, from, to) * size.width
                    val right = chartFraction(part.end, from, to) * size.width
                    val color = palette.stateColor(part.state)
                    if (part.state == "UNKNOWN") {
                        paintHatch(color, left, barTop, right - left, barHeight)
                    } else {
                        val brush = Brush.verticalGradient(
                            listOf(lerp(color, Color.White, if (palette.dark) .54f else .28f), color),
                            startY = barTop, endY = barBottom
                        )
                        drawRect(brush, Offset(left, barTop), Size(right - left, barHeight))
                    }
                }
            }
            placed.forEach { label ->
                val text = measurer.measure(label.tick.label, style)
                val top = barBottom + 5.dp.toPx() + label.lane * rowHeight.toPx()
                val middle = label.left + text.size.width / 2f
                val tickTop = barBottom + 1.dp.toPx()
                val elbow = tickTop + 2.dp.toPx()
                drawLine(palette.muted.copy(alpha = .6f), Offset(label.anchor, tickTop), Offset(label.anchor, elbow), 1.dp.toPx())
                if (label.lane == 0) drawLine(
                    palette.muted.copy(alpha = .55f), Offset(label.anchor, elbow), Offset(middle, top - 1.dp.toPx()), 1.dp.toPx()
                )
                drawText(text, topLeft = Offset(label.left, top))
            }
            if (cursorTime != null) {
                val cursor = chartFraction(cursorTime, from, to) * size.width
                drawLine(palette.text, Offset(cursor, barTop - 3.dp.toPx()), Offset(cursor, barBottom + 3.dp.toPx()), 2.dp.toPx())
                drawCircle(palette.text, 3.dp.toPx(), Offset(cursor, barTop + barHeight / 2))
                val text = measurer.measure(localTime(Instant.ofEpochMilli(cursorTime).toString()), cursorStyle)
                drawText(text, topLeft = Offset((cursor - text.size.width / 2f).coerceIn(0f, (size.width - text.size.width).coerceAtLeast(0f)), 0f))
            }
        }
    }
}
