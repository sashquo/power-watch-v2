package com.example.powerwatchviewer

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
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



@Composable fun DurationTrack(value: Double?,scale: Double,planned: Boolean) {
    val track = ChartSurface
    val missing = NoData
    val outage = PowerOff
    Canvas(Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))) {
        drawRect(track)
        val fraction=durationFraction(value,scale)
        if(fraction==null)drawRect(missing.copy(alpha=.26f))
        else if(fraction>0) {
            val width=size.width*fraction
            if(planned)paintHatch(outage,0f,0f,width,size.height)
            else drawRoundRect(outage,size=Size(width,size.height),cornerRadius=androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
        }
    }
}
@Composable fun PairLegend() {
    Row(horizontalArrangement=Arrangement.spacedBy(18.dp),verticalAlignment=Alignment.CenterVertically) {
        TimelineKindKey(false,"Факт",PowerOff);TimelineKindKey(true,"Графік",PowerOff)
    }
}
@Composable fun PairedWeekBars(days: List<JSONObject>,onDay: (String)->Unit) {
    val scale=dailyScale(days);val font=LocalDensity.current.fontScale
    val outage = PowerOff
    val missing = NoData
    val grid = Hairline
    val scroll=rememberScrollState()
    LaunchedEffect(days.lastOrNull()?.optString("date_local"),scroll.maxValue,font) {
        if(scroll.maxValue!=Int.MAX_VALUE)scroll.scrollTo(scroll.maxValue)
    }
    Column(verticalArrangement=Arrangement.spacedBy(10.dp),modifier=Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
            PairLegend();Text("0–${(scale/60).toInt()} год",color=Muted,style=MaterialTheme.typography.labelSmall)
        }
        Surface(color=ChartSurface,shape=RoundedCornerShape(14.dp),modifier=Modifier.fillMaxWidth()) {
            BoxWithConstraints(Modifier.padding(horizontal=10.dp,vertical=12.dp)) {
                val cell=(maxWidth/days.size.coerceAtLeast(1)).coerceAtLeast(39.dp*font)
                Row(Modifier.fillMaxWidth().horizontalScroll(scroll)) {
                    days.forEach {d->
                        val actual=measuredDuration(d);val plan=d.nullableNumber("planned_outage_minutes")
                        val incomplete=actual!=null&&!measurementComplete(d)
                        Column(Modifier.width(cell).clip(RoundedCornerShape(6.dp)).clickable {onDay(d.getString("date_local"))}.semantics {contentDescription="${dayLabel(d.optString("date_local"))}: факт ${minutes(actual)}, графік ${minutes(plan)}${if (incomplete) ", неповні вимірювання" else ""}"},horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp)) {
                            Text(durationClock(actual),color=if(actual==null)Muted else PowerOff,style=MaterialTheme.typography.labelSmall,maxLines=1)
                            Text(durationClock(plan),color=Muted,style=MaterialTheme.typography.labelSmall,maxLines=1)
                            Canvas(Modifier.fillMaxWidth().height(72.dp)) {
                                for(i in 0..4){val y=size.height*i/4;drawLine(grid.copy(alpha=.5f),Offset(0f,y),Offset(size.width,y),1.dp.toPx())}
                                val gap=3.dp.toPx();val w=12.dp.toPx();val left=(size.width-2*w-gap)/2
                                listOf(actual,plan).forEachIndexed {i,value->val x=left+i*(w+gap);val f=durationFraction(value,scale)
                                    if(f==null)drawLine(missing.copy(alpha=.6f),Offset(x,size.height-4.dp.toPx()),Offset(x+w,size.height-4.dp.toPx()),2.dp.toPx())
                                    else if(f==0f)drawLine(if(i==0)outage else grid,Offset(x,size.height-1.dp.toPx()),Offset(x+w,size.height-1.dp.toPx()),1.dp.toPx())
                                    else {
                                        val y=size.height*(1-f);val h=size.height*f
                                        val path=androidx.compose.ui.graphics.Path().apply {addRoundRect(androidx.compose.ui.geometry.RoundRect(x,y,x+w,size.height,androidx.compose.ui.geometry.CornerRadius(2.dp.toPx())))}
                                        clipPath(path) {if(i==0)drawRect(outage,Offset(x,y),Size(w,h)) else paintHatch(outage,x,y,w,h)}
                                    }
                                }
                            }
                            Text(LocalDate.parse(d.getString("date_local")).format(java.time.format.DateTimeFormatter.ofPattern("dd.MM")),color=Muted,style=MaterialTheme.typography.labelSmall,maxLines=1)
                        }
                    }
                }
            }
        }
    }
}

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

@OptIn(ExperimentalLayoutApi::class)
@Composable fun OutageComparisonStrip(day: JSONObject,plan: List<ChartInterval>,actual: List<ChartInterval>,now: Long,mode: String) {
    val bounds=plan.filter {it.state=="POWER_OFF"}
    val start=timestamp(day.optString("start"))!!
    val end=timestamp(day.optString("end"))!!
    val from=when(mode){"zoom"->bounds.firstOrNull()?.start?:start;"now"->if(now in start until end)now else start;else->start}
    val to=if(mode=="zoom")bounds.lastOrNull()?.end?:end else end
    val segments=plannedOutageEvidence(plan,actual,now).mapNotNull {
        it.copy(start=maxOf(it.start,from),end=minOf(it.end,to)).takeIf {p->p.end>p.start}
    }
    SmallHeading("Де збіглось, де ні")
    if(segments.isEmpty()) {
        Text(if(plan.any {it.state!="UNKNOWN"})"У цьому проміжку немає планових відключень" else "Плану для порівняння немає",style=MaterialTheme.typography.bodySmall,color=Muted)
        return
    }
    val colors = powerColors()
    val track = Hairline
    val unknown = NoData
    Canvas(Modifier.fillMaxWidth().height(25.dp).clip(RoundedCornerShape(6.dp)).semantics {contentDescription="Факт у вікнах планових відключень"}) {
        drawRect(track.copy(alpha=.55f))
        segments.forEach {p->
            val x=chartFraction(p.start,from,to)*size.width
            val width=chartFraction(p.end,from,to)*size.width-x
            val color=if(p.state=="UNKNOWN")unknown.copy(alpha=.58f) else colors.getOrElse(p.state) { colors.getValue("UNKNOWN") }
            drawRect(color,Offset(x,0f),Size(width,size.height))
        }
    }
    DayAxis(from,to)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
        TimelineKindKey(false,"збіг",PowerOff);TimelineKindKey(false,"світло попри план",PowerOn)
        TimelineKindKey(false,"без даних",NoData.copy(alpha=.58f));TimelineKindKey(false,"поза вікнами",Hairline)
    }
    val elapsed=segments.filter {it.start<now}
    if(elapsed.isNotEmpty()) {
        fun amount(state: String)=elapsed.filter {it.state==state}.sumOf {(minOf(it.end,now)-it.start)/60000.0}
        Text("Підсумок до зараз",style=MaterialTheme.typography.labelSmall,color=Muted)
        Metric("Без світла за планом",minutes(amount("POWER_OFF")),PowerOff)
        Metric("Світло попри план",minutes(amount("POWER_ON")),PowerOn)
        Metric("Без даних у вікнах плану",minutes(amount("UNKNOWN")))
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
@Composable fun ChangeEntry(change: JSONObject,onOpen: ()->Unit,compact: Boolean=false) {
    val impact=changeImpact(change);val days=change.optJSONArray("days")?.objects().orEmpty()
    val day=days.firstOrNull {it.optString("date_local")==today()}?:days.firstOrNull {it.optString("date_local")>today()}?:days.firstOrNull()
    val edits=day?.let(::changeTimes).orEmpty();val published=edits.any {it.kind=="published"}
    val color=when {impact.delta==null||impact.delta==0.0->Muted;impact.delta>0->PowerOff;else->PowerOn}
    val detected=change.optString("detected_at");val detectedDate=timestamp(detected)?.let {Instant.ofEpochMilli(it).atZone(Kyiv).toLocalDate().toString()}
    val time=(if(compact)friendlyTime(detected) else localTime(detected))+(if(day!=null&&day.optString("date_local")!=detectedDate)" · "+dayLabel(day.optString("date_local")) else "")
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if(compact)SurfaceColor else Color.Transparent).clickable(onClick=onOpen).semantics {contentDescription="Деталі зміни"}) {
        val stack=compact||maxWidth.value/LocalDensity.current.fontScale<300
        Row(Modifier.fillMaxWidth().padding(horizontal=if(compact)14.dp else 0.dp,vertical=13.dp),verticalAlignment=Alignment.Top,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(28.dp).background(color.copy(alpha=.13f),RoundedCornerShape(8.dp)),contentAlignment=Alignment.Center) {
                Icon(if(published)Icons.Default.CalendarToday else if((impact.delta?:0.0)>0)Icons.Default.TrendingUp else if((impact.delta?:0.0)<0)Icons.Default.TrendingDown else Icons.Default.AccessTime,null,tint=color,modifier=Modifier.size(15.dp))
            }
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Text(time,style=MaterialTheme.typography.labelMedium,color=Quiet)
                edits.firstOrNull()?.let {ShiftText(it)}?:Text("Графік змінено",style=MaterialTheme.typography.titleSmall)
                if(published)impact.value?.let {Text(it,color=Muted,style=MaterialTheme.typography.bodySmall)}
                else if(stack)impact.value?.let {DeltaPill(it,color)}
                if(edits.size>1||days.size>1)Text("+${maxOf(edits.size,days.size)-1}",color=Muted,style=MaterialTheme.typography.labelSmall)
            }
            if(!published&&!stack)impact.value?.let {DeltaPill(it,color)}
        }
    }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun IntervalGraphicSheet(day: JSONObject,item: JSONObject,planned: Boolean,onClose: ()->Unit) {
    val start=item.getString(if(planned)"start_utc" else "start");val end=item.getString(if(planned)"end_utc" else "end")
    val a=timestamp(start)!!;val b=timestamp(end)!!;val now=System.currentTimeMillis()
    val future=!planned&&(item.optBoolean("future")||a>now);val state=if(planned)planIntervalState(day,item) else item.optString("state","UNKNOWN")
    var exact by remember {mutableStateOf(false)}
    val graphic=intervalGraphic(day,item,planned,now);val from=graphic.from;val to=graphic.to
    ModalBottomSheet(onDismissRequest=onClose,containerColor=SurfaceColor,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(22.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(if(planned)"За графіком · ${if(state=="UNKNOWN")"без даних" else powerLabel(state).lowercase()}" else if(future)"Ще попереду" else if(state=="UNKNOWN")"Немає спостережень" else powerLabel(state),Modifier.weight(1f),style=MaterialTheme.typography.titleLarge);IconButton(onClick={exact=!exact}){Icon(Icons.Default.Info,"Точний час і джерела",tint=Muted)}}
        Text(dayLabel(day.getString("date_local")),style=MaterialTheme.typography.labelMedium,color=Muted)
        Text(if(future)"—" else minutes((b-a)/60000.0),style=MaterialTheme.typography.displaySmall,color=powerColor(state))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(intervalClock(start,day.getString("date_local")),style=MaterialTheme.typography.titleLarge);Text(if(item.optBoolean("ongoing"))"зараз" else intervalClock(end,day.getString("date_local")),style=MaterialTheme.typography.titleLarge)}
        TimelineStrip("Факт",graphic.actual,from,to)
        TimelineStrip("Графік",graphic.plan,from,to)
        GraphicAxis(from,to);StateKey()
        graphic.matched?.nullableNumber("end_delta_minutes")?.let {Text(deltaLabel(it,"Дали"),color=Blue,style=MaterialTheme.typography.labelMedium)}
        if(exact){
            val formatter=java.time.format.DateTimeFormatter.ofPattern("dd.MM HH:mm:ss").withZone(Kyiv)
            Text("${formatter.format(Instant.parse(start))} → ${formatter.format(Instant.parse(end))}",style=MaterialTheme.typography.bodySmall,color=Muted)
            if(!future)Text("${(b-a)/1000} с",style=MaterialTheme.typography.bodySmall,color=Muted)
            Text(if(planned)"ДТЕК / YASNO · ${planDayState(day)}" else if(state=="UNKNOWN")"Цей проміжок не додаю до відключень" else "Виміряно до ${localTime(end)}",style=MaterialTheme.typography.bodySmall,color=Muted)
            if(item.optBoolean("ongoing"))Text("Кінець ще не підтверджено",style=MaterialTheme.typography.bodySmall,color=Muted)
        }
        TextButton(onClick=onClose,modifier=Modifier.fillMaxWidth()){Text("Зрозуміло")}
    }}
}
