package com.example.powerwatchviewer

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

fun graphicDay(day: JSONObject): JSONObject {
    val date=LocalDate.parse(day.getString("date_local"))
    return JSONObject(day.toString()).put("start",day.optString("start").takeIf {timestamp(it)!=null}?:date.atStartOfDay(Kyiv).toInstant().toString()).put("end",day.optString("end").takeIf {timestamp(it)!=null}?:date.plusDays(1).atStartOfDay(Kyiv).toInstant().toString())
}
@Composable fun TimelineStrip(
    label: String, intervals: List<ChartInterval>, from: Long, to: Long,
    changed: List<AgendaPeriod> = emptyList(), height: androidx.compose.ui.unit.Dp = 30.dp,
    dashboard: Boolean = false, showLabel: Boolean = true, highlightOutagesOnly: Boolean = false
) {
    val date=Instant.ofEpochMilli(from).atZone(Kyiv).toLocalDate().toString()
    val colors = if (dashboard) {
        mapOf("POWER_ON" to dashboardColor("POWER_ON"), "POWER_OFF" to dashboardColor("POWER_OFF"),
            "UNKNOWN" to DashboardMuted)
    } else powerColors()
    val track = if (dashboard) DashboardLine else ChartSurface
    val marker = if (dashboard) DashboardText else MaterialTheme.colorScheme.onSurface
    val labelStyle = if (dashboard) MaterialTheme.typography.labelSmall.copy(
        fontFamily = DashboardMono, fontSize = 10.sp, color = DashboardMuted
    ) else MaterialTheme.typography.labelSmall.copy(color = Muted)
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        if (showLabel) Text(label,Modifier.width(44.dp*LocalDensity.current.fontScale),style=labelStyle,maxLines=1)
        Canvas(Modifier.weight(1f).height(height).clip(RoundedCornerShape(3.dp)).semantics {contentDescription="$label: "+intervals.filter {it.end>from&&it.start<to}.joinToString {"${powerLabel(it.state)} ${intervalClock(Instant.ofEpochMilli(maxOf(it.start,from)).toString(),date)}–${intervalClock(Instant.ofEpochMilli(minOf(it.end,to)).toString(),date)}"}}) {
            drawRect(track)
            intervals.forEach {p->
                if (highlightOutagesOnly && p.state == "POWER_ON") return@forEach
                val a=maxOf(p.start,from);val b=minOf(p.end,to)
                if(b>a){val left=chartFraction(a,from,to)*size.width;val width=(chartFraction(b,from,to)*size.width-left)
                    if(label!="Факт")paintHatch(colors.getOrElse(p.state) { colors.getValue("UNKNOWN") },left,0f,width,size.height)
                    else drawRect(colors.getOrElse(p.state) { colors.getValue("UNKNOWN") }.copy(alpha=if(p.state=="UNKNOWN").28f else .95f),Offset(left,0f),Size(width,size.height))
                }
            }
            changed.forEach {p->
                val x=chartFraction(p.start,from,to)*size.width
                val width=chartFraction(p.end,from,to)*size.width-x
                if(width>0f)clipRect(x,0f,x+width,size.height) {
                    drawRect(marker.copy(alpha=.08f),Offset(x,0f),Size(width,size.height))
                    drawRect(marker.copy(alpha=.68f),Offset(x,0f),Size(width,size.height),style=Stroke(1.dp.toPx()))
                }
            }
        }
    }
}
@Composable fun GraphicAxis(
    from: Long, to: Long, dashboard: Boolean = false, showTrackLabel: Boolean = true, compactDay: Boolean = false
) {
    val indent = if (showTrackLabel) 44.dp * LocalDensity.current.fontScale + 8.dp else 0.dp
    DayAxis(from,to,Modifier.padding(start=indent), dashboard, compactDay)
}

@Composable private fun DayAxis(
    from: Long, to: Long, modifier: Modifier = Modifier, dashboard: Boolean = false, compactDay: Boolean = false
) {
    val density=LocalDensity.current
    val measurer=rememberTextMeasurer()
    val style=if (dashboard) MaterialTheme.typography.labelSmall.copy(
        fontFamily = DashboardMono, fontSize = 10.sp, color = DashboardMuted
    ) else MaterialTheme.typography.labelSmall.copy(fontSize=10.5.sp,color=Muted)
    val first=localTime(Instant.ofEpochMilli(from).toString())
    Canvas(modifier.fillMaxWidth().height((if (compactDay) 15.dp else 20.dp) * density.fontScale)) {
        val ticks = if (compactDay) {
            val noon = Instant.ofEpochMilli(from).atZone(Kyiv).toLocalDate()
                .atTime(12, 0).atZone(Kyiv).toInstant().toEpochMilli()
            listOf(AxisTick(from, "0"), AxisTick(noon, "12"), AxisTick(to, "24"))
        } else timelineTicks(from,to,size.width/density.density,density.fontScale).map {
            val tick = if (it.at==from&&first.takeLast(2)!="00") it.copy(label=first) else it
            if (dashboard) tick.copy(label = compactScheduleHour(tick.label)) else tick
        }
        val labels=placeAxisLabels(ticks,from,to,size.width){measurer.measure(it,style).size.width.toFloat()}
        labels.forEach {drawText(measurer.measure(it.text,style),topLeft=Offset(it.x,2.dp.toPx()))}
    }
}

@Composable fun StateKey() {
    Row(horizontalArrangement=Arrangement.spacedBy(14.dp)){KeyDot(PowerOn,"Є");KeyDot(PowerOff,"Немає");KeyDot(NoData,"Без даних")}
}
@Composable fun ShiftText(edit: ChangeTimes) {
    Text(buildAnnotatedString {
        edit.before?.let {withStyle(SpanStyle(color=Muted,textDecoration=TextDecoration.LineThrough)){append(it)};append(if(edit.after!=null)"  →  " else "  ")}
        withStyle(SpanStyle(fontWeight=FontWeight.SemiBold)){append(edit.after?:"Скасовано")}
    },style=MaterialTheme.typography.titleSmall)
}
@Composable fun DeltaPill(text: String,color: Color) {
    Text(text,Modifier.background(color.copy(alpha=.13f),RoundedCornerShape(20.dp)).padding(horizontal=9.dp,vertical=3.dp),color=color,style=MaterialTheme.typography.labelLarge,fontWeight=FontWeight.Bold)
}

internal data class ScheduleChangeGraphic(
    val dayStart: Long,
    val dayEnd: Long,
    val before: List<ChartInterval>,
    val after: List<ChartInterval>,
    val changed: List<AgendaPeriod>
) {
    fun bounds(fullDay: Boolean): Pair<Long, Long> {
        if (fullDay || changed.isEmpty()) return dayStart to dayEnd
        val hour = 3_600_000L
        val start = maxOf(dayStart, (changed.minOf { it.start } / hour - 1) * hour)
        val end = minOf(dayEnd, ((changed.maxOf { it.end } + hour - 1) / hour + 1) * hour)
        return start to end
    }
}

internal fun scheduleChangeGraphic(day: JSONObject): ScheduleChangeGraphic? {
    val date = runCatching { LocalDate.parse(day.optString("date_local")) }.getOrNull() ?: return null
    val view = graphicDay(JSONObject().put("date_local", date.toString()))
    val start = date.atStartOfDay(Kyiv).toInstant().toEpochMilli()
    val end = date.plusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()
    fun readSnapshot(key: String): List<ChartInterval> {
        val snapshot = day.optJSONObject(key) ?: return emptyList()
        val status = snapshot.optString("status")
        val slots = snapshot.optJSONArray("slots")?.objects().orEmpty()
        return when (status) {
            "NoOutages" -> chartIntervals(view.put("day_status", status), emptyList(), planned = true)
            "ScheduleApplies" -> chartIntervals(view.put("day_status", status), slots, planned = true)
                .takeIf { intervals -> intervals.any { it.state == "POWER_OFF" } }.orEmpty()
            else -> emptyList()
        }
    }
    val before = readSnapshot("before")
    val after = readSnapshot("after")
    return ScheduleChangeGraphic(start, end, before, after, changedSchedulePeriods(before, after))
}

@Composable
internal fun ScheduleChangeTracks(
    graphic: ScheduleChangeGraphic, fullDay: Boolean, firstPublication: Boolean, dashboard: Boolean = false
) {
    val (from, to) = graphic.bounds(fullDay)
    val height = if (dashboard) 18.dp else 30.dp
    if (graphic.before.isNotEmpty()) TimelineStrip("Було", graphic.before, from, to, graphic.changed, height, dashboard,
        highlightOutagesOnly = dashboard)
    else if (!firstPublication && !dashboard) Text("Було · —", style = MaterialTheme.typography.labelSmall, color = Muted)
    if (graphic.after.isNotEmpty()) TimelineStrip("Стало", graphic.after, from, to, graphic.changed, height, dashboard,
        highlightOutagesOnly = dashboard)
    else if (!dashboard) Text("Стало · —", style = MaterialTheme.typography.labelSmall, color = Muted)
    if (graphic.before.isNotEmpty() || graphic.after.isNotEmpty()) GraphicAxis(from, to, dashboard)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun ChangeGraphicSheet(change: JSONObject,onClose: ()->Unit) {
    var fullDay by remember {mutableStateOf(false)}
    val days=change.optJSONArray("days")?.objects().orEmpty()
    val firstPublication=days.singleOrNull()?.let {changeTimes(it).any {edit->edit.kind=="published"}}==true
    ModalBottomSheet(onDismissRequest=onClose,containerColor=SurfaceColor,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Text(if(firstPublication)"Новий графік" else "Зміна графіка",style=MaterialTheme.typography.headlineSmall)
        days.forEach {d->
            val date=d.getString("date_local")
            val graphic = remember(d) { scheduleChangeGraphic(d) } ?: return@forEach
            val edits=changeTimes(d);val published=graphic.before.isEmpty()&&edits.any {it.kind=="published"}
            if (published && graphic.after.isNotEmpty()) {
                DashboardPublishedSchedule(
                    DashboardPublishedDay(LocalDate.parse(date), graphic.after, saved = false, status = ""),
                    LocalDate.now(Kyiv)
                )
                return@forEach
            }
            val changed=graphic.changed
            Text(dayLabel(date),style=MaterialTheme.typography.titleSmall,color=Muted)
            if(!published && changed.isEmpty())edits.forEach {ShiftText(it)}
            changed.forEach {period->
                val a=intervalClock(Instant.ofEpochMilli(period.start).toString(),date)
                val b=intervalClock(Instant.ofEpochMilli(period.end).toString(),date)
                Text(buildAnnotatedString {
                    append("$a–$b   ")
                    withStyle(SpanStyle(color=powerColor(period.left.state),textDecoration=TextDecoration.LineThrough)) {
                        append(if(period.left.state=="POWER_OFF")"Немає" else "Є")
                    }
                    append(" → ")
                    withStyle(SpanStyle(color=powerColor(period.right.state),fontWeight=FontWeight.SemiBold)) {
                        append(if(period.right.state=="POWER_OFF")"Немає" else "Є")
                    }
                },style=MaterialTheme.typography.titleSmall)
            }
            ScheduleChangeTracks(graphic,fullDay,published)
            if(changed.isNotEmpty())TextButton(onClick={fullDay=!fullDay}){Text(if(fullDay)"Змінені години" else "Увесь день")}
            d.nullableNumber("delta_minutes")?.takeIf { it != 0.0 && !published }?.let {delta->
                DeltaPill(signedMinutes(delta)+" без світла",if(delta>0)PowerOff else PowerOn)
            }
        }
        if (!firstPublication) StateKey()
        TextButton(onClick=onClose,modifier=Modifier.fillMaxWidth()){Text("Закрити")}
    }}
}

internal fun DrawScope.paintHatch(color: Color,left: Float,top: Float,width: Float,height: Float) {
    if(width<=0||height<=0)return
    drawRect(color.copy(alpha=.13f),Offset(left,top),Size(width,height))
    clipRect(left,top,left+width,top+height) {
        var x=left-height
        while(x<left+width){drawLine(color.copy(alpha=.58f),Offset(x,top+height),Offset(x+height,top),3.dp.toPx());x+=8.dp.toPx()}
    }
}
