package com.example.powerwatchviewer

import android.animation.ValueAnimator
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

internal data class GlassPalette(
    val background: Color, val surface: Color, val edge: Color, val text: Color,
    val muted: Color, val on: Color, val off: Color, val unknown: Color, val dark: Boolean
) {
    fun stateColor(state: String) = when (state) {
        "POWER_ON" -> on
        "POWER_OFF" -> off
        else -> unknown
    }
}

@Composable
internal fun glassPalette(): GlassPalette = if (LocalViewerDark.current) GlassPalette(
    Color(0xFF0B101C), Color(0xFF141C2A), Color(0xFF3C475B), Color(0xFFF2F5FC),
    Color(0xFFA8B3C8), Color(0xFF7DD3FC), Color(0xFFF9A8D4), Color(0xFF6B7280), true
) else GlassPalette(
    Color(0xFFEAF0F9), Color(0xFFF8FAFF), Color(0xFFACBBD2), Color(0xFF15243C),
    Color(0xFF475775), Color(0xFF075D85), Color(0xFF8E2D63), Color(0xFF596579), false
)

private val GlassEasing = CubicBezierEasing(.2f, .8f, .2f, 1f)
private val BlueLight = Color(0xFF7DD3FC)
private val PinkLight = Color(0xFFF9A8D4)

@Composable
internal fun Modifier.glassBackdrop(): Modifier {
    val palette = glassPalette()
    return background(palette.background).drawWithCache {
        val sky = Brush.radialGradient(
            listOf(BlueLight.copy(alpha = if (palette.dark) .10f else .19f), Color.Transparent),
            Offset(0f, size.height * .19f), size.width * .85f
        )
        val pink = Brush.radialGradient(
            listOf(PinkLight.copy(alpha = if (palette.dark) .09f else .20f), Color.Transparent),
            Offset(size.width, size.height * .68f), size.width * .86f
        )
        onDrawBehind { drawRect(sky); drawRect(pink) }
    }
}

@Composable
fun PlannerHome(s: ViewerState, model: ViewerModel?, onDay: () -> Unit) {
    val now = liveClock()
    val date = Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate()
    val palette = glassPalette()
    val device = s.status?.optJSONArray("devices")?.objects()?.find {
        it.optString("device_id") == s.deviceId
    }
    val plans = remember(s.schedule, s.timeline, date) {
        listOf(glassPlanDay(s.schedule, date, now, s.timeline), glassPlanDay(s.schedule, date.plusDays(1), now))
    }
    val forecast = glassForecast(s, device, now, plans)
    val comparison = glassComparison(s.timeline, plans.first(), now)
    var sources by rememberSaveable { mutableStateOf(false) }
    var entered by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(date) { model?.selectDate(date.toString()) }
    val animateEntrance = !entered
    LaunchedEffect(Unit) { entered = true }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassEntrance(0, animateEntrance) {
            GlassHero(palette, effectiveState(device, now), forecast, date, now) { sources = true }
        }
        GlassEntrance(65, animateEntrance) { GlassEvents(forecast.events, date, palette) }
        GlassEntrance(130, animateEntrance) { GlassSchedule(plans, date, now, palette) { selected ->
            model?.selectDate(selected)
            onDay()
        } }
        GlassEntrance(195, animateEntrance) { GlassInsights(comparison, palette) {
            model?.selectDate(date.toString())
            onDay()
        } }
    }
    if (sources) SourcesSheet(s) { sources = false }
}

@Composable
private fun GlassEntrance(delay: Int, animate: Boolean, content: @Composable () -> Unit) {
    val progress = remember { Animatable(if (animate && ValueAnimator.areAnimatorsEnabled()) 0f else 1f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(650, delayMillis = delay, easing = GlassEasing)) }
    Box(Modifier.graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 13.dp.toPx()
    }) { content() }
}

@Composable
private fun GlassPanel(
    palette: GlassPalette,
    modifier: Modifier = Modifier,
    radius: Int = 28,
    tint: Color = Color.Transparent,
    clickLabel: String? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(radius.dp)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) .97f else 1f, tween(220), label = "Glass press")
    Box(modifier.fillMaxWidth().graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }.clip(shape).background(Brush.linearGradient(listOf(
        lerp(palette.surface, Color.White, if (palette.dark) .035f else .65f),
        palette.surface,
        lerp(palette.surface, tint, if (tint == Color.Transparent) 0f else .13f)
    ))).border(1.dp, palette.edge.copy(alpha = .85f), shape)
        .then(if (onClick == null) Modifier else Modifier.clickable(
            interactionSource = interaction, indication = ripple(), role = Role.Button,
            onClickLabel = clickLabel, onClick = onClick
        ))) { content() }
}

@Composable
private fun GlassHero(
    palette: GlassPalette, state: String, forecast: GlassForecast,
    date: LocalDate, now: Long, onSources: () -> Unit
) {
    val target = forecast.target
    val pending = forecast.pending(now)
    val remaining = forecast.remainingFraction(now)
    val sweep = animateFloatAsState(if (pending) 0f else remaining ?: 0f, tween(650, easing = GlassEasing), label = "Countdown ring")
    val tint = animateColorAsState(palette.stateColor(state), tween(380), label = "Power color")
    var inViewport by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(inViewport, lifecycle) {
        if (inViewport && ValueAnimator.areAnimatorsEnabled()) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val start = withInfiniteAnimationFrameNanos { it }
                while (true) withInfiniteAnimationFrameNanos { frame ->
                    val progress = ((frame - start) % 30_000_000_000L).toFloat() / 15_000_000_000f
                    phase = FastOutSlowInEasing.transform(if (progress < 1f) progress else 2f - progress)
                }
            }
        }
    }
    GlassPanel(
        palette, Modifier.onGloballyPositioned { inViewport = it.boundsInWindow().height > 20f },
        tint = PinkLight, clickLabel = "Джерела та актуальність", onClick = onSources
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().drawWithCache {
            val blue = Brush.radialGradient(
                listOf(BlueLight.copy(alpha = if (palette.dark) .29f else .23f), Color.Transparent),
                center = Offset(size.width * .05f, size.height * .09f), radius = size.width * .69f
            )
            val pink = Brush.radialGradient(
                listOf(PinkLight.copy(alpha = if (palette.dark) .27f else .24f), Color.Transparent),
                center = Offset(size.width * .92f, size.height * .92f), radius = size.width * .66f
            )
            val specular = Brush.sweepGradient(listOf(Color.Transparent, Color.White.copy(alpha = .075f),
                Color.Transparent, Color.Transparent), Offset(size.width / 2, size.height / 2))
            val curve = Size(size.width * 1.57f, size.height * 1.23f)
            onDrawBehind {
                val shift = (phase - .5f) * size.width * .10f
                translate(shift, -shift / 2) { drawRect(blue, topLeft = Offset(-shift, shift / 2), size = size) }
                translate(-shift, shift / 2) { drawRect(pink, topLeft = Offset(shift, -shift / 2), size = size) }
                rotate(phase * 70f) { drawCircle(specular, size.maxDimension) }
                rotate(-23f + phase * 4f) {
                    drawOval(BlueLight.copy(alpha = .24f), Offset(-size.width * .28f, -size.height * .58f),
                        curve, style = Stroke(1.dp.toPx()))
                }
                rotate(-27f + phase * 4f) {
                    drawOval(PinkLight.copy(alpha = .27f), Offset(-size.width * .04f, size.height * .75f),
                        curve, style = Stroke(1.dp.toPx()))
                }
            }
        }.padding(vertical = 13.dp, horizontal = 8.dp), contentAlignment = Alignment.Center) {
            val diameter = minOf(maxWidth, 292.dp)
            val font = LocalDensity.current.fontScale
            val fraction = if (pending) 0f else remaining
            val status = powerLabel(state)
            val stateDescription = if (pending) "$status, плановий час минув" else status
            Box(Modifier.width(diameter).heightIn(min = diameter).semantics {
                contentDescription = stateDescription
                if (fraction != null) progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
            }, contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(diameter)) {
                    val stroke = 12.dp.toPx()
                    val margin = stroke
                    val length = size.minDimension - margin * 2
                    val rect = Size(length, length)
                    val top = Offset(margin, margin)
                    val brush = Brush.linearGradient(listOf(
                        lerp(tint.value, Color.White, if (palette.dark) .42f else .12f), tint.value
                    ))
                    drawCircle(palette.edge.copy(alpha = .48f), length / 2, style = Stroke(stroke))
                    val angle = sweep.value * 360f
                    if (angle > 0f) {
                        drawArc(tint.value.copy(alpha = .11f), -90f, angle, false, top, rect,
                            style = Stroke(stroke * 1.75f, cap = StrokeCap.Round))
                        drawArc(brush, -90f, angle, false, top, rect, style = Stroke(stroke, cap = StrokeCap.Round))
                        val radians = Math.toRadians((angle - 90).toDouble())
                        val tip = center + Offset((cos(radians) * length / 2).toFloat(), (sin(radians) * length / 2).toFloat())
                        drawCircle(tint.value.copy(alpha = .23f), stroke * .85f, tip)
                        drawCircle(lerp(tint.value, Color.White, .3f), stroke / 2.5f, tip)
                    }
                }
                Crossfade(Triple(state, pending, target?.restoring), animationSpec = tween(380), label = "Power state") { (shown, waiting, restoring) ->
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 30.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(Modifier.size(43.dp).clip(RoundedCornerShape(15.dp))
                            .background(tint.value.copy(alpha = .10f))
                            .border(1.dp, tint.value.copy(alpha = .46f), RoundedCornerShape(15.dp)),
                            contentAlignment = Alignment.Center) {
                            GlassPowerIcon(shown, tint.value, Modifier.size(26.dp))
                        }
                        val label = when {
                            waiting -> if (restoring == true) "Очікуємо включення" else "Очікуємо вимкнення"
                            restoring == true -> "До включення"
                            restoring == false -> "До вимкнення"
                            shown == "UNKNOWN" -> "Немає даних"
                            else -> powerLabel(shown)
                        }
                        Text(label, color = palette.text, fontSize = 19.sp, textAlign = TextAlign.Center)
                        val count = if (target != null && !pending) durationClock(ceil((target.at - now) / 60000.0)) else "—"
                        Text(count, color = palette.text, style = TextStyle(fontFeatureSettings = "tnum"),
                            fontSize = (if (diameter < 270.dp) 55 else 68).sp / font.coerceAtLeast(1f).coerceAtMost(1.6f),
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 70.sp / font.coerceAtLeast(1f).coerceAtMost(1.6f),
                            maxLines = 1)
                        val subtitle = when {
                            target != null && pending -> "Після " + plannerTime(target.at, date.toString())
                            target != null -> plannerTime(target.at, date.toString())
                            shown == "UNKNOWN" -> "Стан не підтверджено"
                            else -> "Час за графіком невідомий"
                        }
                        Text(subtitle, color = palette.muted, fontSize = if (target != null && !pending) 19.sp else 13.sp,
                             textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassPowerIcon(state: String, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val scale = size.width / 24f
        fun point(x: Float, y: Float) = Offset(x * scale, y * scale)
        val stroke = Stroke(1.9f * scale, cap = StrokeCap.Round, join = StrokeJoin.Round)
        if (state == "UNKNOWN") {
            drawCircle(color, size.width * .38f, style = stroke)
            drawLine(color, point(12f, 7f), point(12f, 13f), stroke.width, StrokeCap.Round)
            drawCircle(color, stroke.width / 2, point(12f, 17f))
        } else {
            val path = Path().apply {
                moveTo(13f * scale, 2f * scale)
                lineTo(3f * scale, 14f * scale)
                lineTo(10f * scale, 14f * scale)
                lineTo(9f * scale, 22f * scale)
                lineTo(21f * scale, 10f * scale)
                lineTo(13f * scale, 10f * scale)
                close()
            }
            drawPath(path, color, style = stroke)
            if (state == "POWER_OFF") drawLine(color, point(3f, 3f), point(21f, 21f), stroke.width, StrokeCap.Round)
        }
    }
}

@Composable
private fun GlassEvents(events: List<GlassEvent>, date: LocalDate, palette: GlassPalette) {
    val largeText = LocalDensity.current.fontScale > 1.2f
    Row(Modifier.height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        events.forEachIndexed { index, event ->
            if (index != 0) Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(20.dp), tint = palette.muted)
            val color = if (event.at == null) palette.muted else palette.stateColor(event.state)
            val time = event.at?.let { Instant.ofEpochMilli(it).atZone(Kyiv) }
            val label = if (event.state == "POWER_ON") "Включать" else "Відключать"
            GlassPanel(palette, Modifier.weight(1f).fillMaxHeight().semantics(mergeDescendants = true) {
                if (time == null) stateDescription = "Час за графіком невідомий"
            }, radius = 22, tint = color) {
                val day = time?.toLocalDate()?.takeIf { it != date }?.let { dayLabel(it.toString(), date.toString()) }
                if (largeText) {
                    Column(Modifier.fillMaxWidth().padding(10.dp)) {
                        Text(label, color = palette.muted, style = MaterialTheme.typography.labelSmall)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            GlassPowerIcon(event.state, color, Modifier.size(17.dp))
                            GlassEventTime(time, color, 20)
                        }
                        day?.let { Text(it, color = palette.muted, style = MaterialTheme.typography.labelSmall) }
                    }
                } else {
                    Row(Modifier.fillMaxWidth().heightIn(min = 74.dp).padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        GlassPowerIcon(event.state, color, Modifier.size(21.dp))
                        Column(Modifier.weight(1f)) {
                            Text(label, color = palette.muted, style = MaterialTheme.typography.labelMedium)
                            GlassEventTime(time, color, 24)
                            day?.let { Text(it, color = palette.muted, style = MaterialTheme.typography.labelSmall) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassEventTime(time: java.time.ZonedDateTime?, color: Color, size: Int) {
    Text(time?.format(DateTimeFormatter.ofPattern("HH:mm")) ?: "—", color = color,
        fontSize = size.sp, fontWeight = FontWeight.SemiBold, style = TextStyle(fontFeatureSettings = "tnum"))
}

@Composable
private fun GlassSchedule(
    plans: List<JSONObject>, date: LocalDate, now: Long, palette: GlassPalette,
    onDay: (String) -> Unit
) {
    val pager = rememberPagerState { plans.size }
    val scope = rememberCoroutineScope()
    val dateFormat = remember { DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag("uk")) }
    GlassPanel(palette) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            HorizontalPager(state = pager, verticalAlignment = Alignment.Top) { index ->
                val day = plans[index]
                val selected = date.plusDays(index.toLong())
                val label = dayLabel(selected.toString(), date.toString())
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f), color = palette.text,
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(selected.format(dateFormat), color = palette.muted, style = MaterialTheme.typography.labelSmall)
                    }
                    GlassPlanTrack(day, if (index == 0) now else null, palette) { onDay(selected.toString()) }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val state = plans[pager.currentPage].optString("day_status")
                val description = when {
                    state == "EmergencyShutdowns" -> "Екстрені відключення"
                    glassPlanIntervals(plans[pager.currentPage]).all { it.state == "UNKNOWN" } -> "Графік очікується"
                    !planIsFreshForDisplay(plans[pager.currentPage], now) -> "Збережений план"
                    else -> "План"
                }
                Text(description, Modifier.weight(1f), color = palette.muted, style = MaterialTheme.typography.labelSmall)
                TextButton(onClick = {
                    scope.launch {
                        val next = 1 - pager.currentPage
                        if (ValueAnimator.areAnimatorsEnabled()) pager.animateScrollToPage(next) else pager.scrollToPage(next)
                    }
                }) { Text(if (pager.currentPage == 0) "Завтра →" else "← Сьогодні", color = palette.muted) }
            }
            Row(Modifier.align(Alignment.CenterHorizontally).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(2) { index ->
                    Box(Modifier.size(if (pager.currentPage == index) 6.dp else 5.dp)
                        .background(if (pager.currentPage == index) palette.on else palette.muted.copy(alpha = .5f), RoundedCornerShape(50)))
                }
            }
        }
    }
}

private fun planIsFreshForDisplay(day: JSONObject, now: Long) =
    day.optBoolean("schedule_verified") && timestamp(day.optString("schedule_checked_at"))?.let { now - it in 0 until 30 * 60_000L } == true

@Composable
private fun GlassInsights(comparison: GlassComparison?, palette: GlassPalette, onOpen: () -> Unit) {
    GlassPanel(palette, Modifier.semantics { contentDescription = "План і факт" }, radius = 22, onClick = onOpen) {
        Row(Modifier.height(IntrinsicSize.Min).padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(minutes(comparison?.extraLight), color = palette.on, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text("Світло понад план", color = palette.muted, style = MaterialTheme.typography.labelMedium)
            }
            VerticalDivider(Modifier.fillMaxHeight().padding(vertical = 2.dp), color = palette.edge)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(minutes(comparison?.extraOutage), color = palette.off, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text("Без світла поза планом", color = palette.muted, style = MaterialTheme.typography.labelMedium)
            }
            Icon(Icons.Default.ChevronRight, null, Modifier.size(15.dp), tint = palette.muted)
        }
    }
}
