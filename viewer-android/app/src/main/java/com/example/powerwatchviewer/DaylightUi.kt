package com.example.powerwatchviewer

import androidx.compose.foundation.*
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.time.Instant
import kotlin.math.abs

@OptIn(ExperimentalLayoutApi::class)
@Composable fun DaylightDashboard(s: ViewerState,model: ViewerModel?,onChanges: ()->Unit,onDay: ()->Unit) {
    val now=liveClock();val date=Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate().toString()
    LaunchedEffect(date){model?.selectDate(date)}
    var sources by remember {mutableStateOf(false)}
    val device=s.status?.optJSONArray("devices")?.objects()?.find {it.optString("device_id")==s.deviceId}
    val state=effectiveState(device,now)
    val sameGroup=if(s.status?.has("sensor_schedule_group")==true)s.status.optString("sensor_schedule_group")==s.group else s.group==BuildConfig.DEFAULT_GROUP&&s.status?.optJSONArray("devices")?.length()==1
    val target=if(sameGroup)daylightTarget(s.schedule,device,s.timeline,now) else null
    Column(Modifier.fillMaxWidth().padding(top=8.dp,bottom=10.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            EnergySymbol(state,22.dp)
            Text(powerLabel(state),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold,color=powerColor(state))
        }
        Row(Modifier.fillMaxWidth().heightIn(min=40.dp).clip(RoundedCornerShape(8.dp)).clickable {sources=true}.semantics {contentDescription="Джерела та актуальність"},verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            val observed=device?.optString("last_observed_at").orEmpty()
            Text("Дані сенсора · "+friendlyTime(observed,now).replace("Сьогодні · ",""),color=Quiet,style=MaterialTheme.typography.bodySmall,modifier=Modifier.weight(1f))
            Icon(Icons.Outlined.Info,null,tint=Quiet,modifier=Modifier.size(15.dp))
        }
        Spacer(Modifier.height(14.dp))
        if(target!=null) {
            SmallHeading(when {target.late->"ЗАТРИМКА";target.awaitingSensor->"ПЕРЕВІРЯЄМО СТАН";target.restoring->"ЗАЛИШИЛОСЬ БЕЗ СВІТЛА";else->"ДО ВІДКЛЮЧЕННЯ"})
            BoxWithConstraints(Modifier.padding(top=6.dp,bottom=10.dp)) {
                val text=signedCountdown(target,now)
                val compact=maxWidth.value/LocalDensity.current.fontScale<270
                Text(text,style=if(target.awaitingSensor)MaterialTheme.typography.headlineSmall else MaterialTheme.typography.displaySmall.copy(fontSize=if(compact)40.sp else 54.sp,lineHeight=if(compact)46.sp else 58.sp),fontWeight=FontWeight.ExtraBold,color=if(target.late)PowerOff else MaterialTheme.colorScheme.onSurface)
            }
            val time=friendlyTime(Instant.ofEpochMilli(target.at).toString(),now)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(6.dp),modifier=Modifier.fillMaxWidth()) {
                Text(if(target.late||target.awaitingSensor)"Мали ${if(target.restoring)"увімкнути" else "вимкнути"} "+time.replace("Сьогодні · ","о ").replace("Завтра · ","завтра о ") else time.replace("Сьогодні · ","До ").replace("Завтра · ","Завтра · "),style=MaterialTheme.typography.bodyMedium,color=Muted)
                Text("за графіком",Modifier.dashedOutline(Hairline,20.dp).padding(horizontal=10.dp,vertical=3.dp),style=MaterialTheme.typography.labelSmall,color=Muted)
            }
            target.fraction(now)?.let {progress->
                Spacer(Modifier.height(16.dp))
                val color=if(target.late)PowerOff else if(target.restoring)PowerOn else PowerOff
                PlannedProgress(progress,color,if(target.late)"Плановий час минув: затримка" else "Прогрес до планової зміни")
            }
        } else Text(when(state){"POWER_OFF"->"Час повернення невідомий";"POWER_ON"->if(planIsFresh(s.schedule,now)&&s.schedule?.optJSONArray("days")?.objects()?.any {it.optString("date_local")==date&&it.optString("status")=="NoOutages"}==true)"Сьогодні без планових відключень" else "Наступний час ще невідомий";else->"Чекаємо свіжі дані Sensor"},style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Medium)
    }
    val day=dayWithSchedule(s.timeline,s.schedule,date,now)
    if(day!=null) {
        HomeTimeline(day,now,onDay,s.schedule?.optString("fetched_at"),!planIsFresh(s.schedule,now))
        DailyFlow(day,device,compact=true,allowPlan=planIsFresh(s.schedule,now))
    } else if(s.loading)LinearProgressIndicator(Modifier.fillMaxWidth(),color=Muted)
    else Text("За сьогодні ще немає записів",color=Muted,style=MaterialTheme.typography.bodySmall)
    val recent=s.changes.filter {matchesViewerGroup(it,s.group)&&changeSubstantive(it,s.scheduleThreshold)}.sortedByDescending {timestamp(it.optString("detected_at"))?:Long.MIN_VALUE}.take(2)
    if(recent.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().padding(top=10.dp),verticalAlignment=Alignment.CenterVertically) {
            SmallHeading("ОСТАННІ ЗМІНИ",Modifier.weight(1f))
            TextButton(onClick=onChanges){Text("усі",style=MaterialTheme.typography.labelMedium);Icon(Icons.Default.ChevronRight,null,Modifier.size(13.dp))}
        }
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            recent.forEach {change->ChangeEntry(change,{model?.loadChange(change.optString("id"));onChanges()},compact=true)}
        }
    }
    if(sources)SourcesSheet(s){sources=false}
}

/** The detail day and dashboard share original measured bounds and the same current-run guard. */
@Composable fun DailyFlow(day: JSONObject,device: JSONObject?=null,compact: Boolean=false,allowPlan: Boolean=true) {
    val now=liveClock();var chosen by remember {mutableStateOf<StoryPeriod?>(null)};var expanded by remember(day.optString("date_local")){mutableStateOf(false)}
    val periods=remember(day.toString(),now/60000){dayStory(day,now)}
    val active=currentRun(day,device,now)
    val past=periods.filter {!it.planned}.filterNot {compact&&active!=null&&it.state=="UNKNOWN"&&it.start>=active.end}
    val planned=dayPlanPeriods(day,if(compact)now else null)
    val history=if(compact&&!expanded&&past.size>6)past.takeLast(6) else past
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        if(history.isNotEmpty()) {
            SmallHeading("Факт",Modifier.padding(top=8.dp,bottom=2.dp))
            if(compact&&past.size>6)TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Згорнути" else "Раніше · ${past.size-6}")}
            history.forEach {p->FlowRowItem(day,p,active?.let {it.start<=p.start&&it.end==p.end}==true){chosen=p}}
        }
        if(planned.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(top=14.dp,bottom=2.dp),verticalAlignment=Alignment.CenterVertically) {
                SmallHeading("Графік",Modifier.weight(1f))
                if(!allowPlan)Text("Збережений графік",style=MaterialTheme.typography.labelSmall,color=Muted)
            }
            planned.forEach {p->FlowRowItem(day,p,false){chosen=p}}
        }
        if(history.isEmpty()&&planned.isEmpty())Text("Немає даних",Modifier.padding(vertical=14.dp),color=Muted)
    }
    chosen?.let {p->val item=JSONObject(p.item.toString()).put("state",p.state)
        if(!p.planned)item.put("start",Instant.ofEpochMilli(p.start).toString()).put("end",Instant.ofEpochMilli(p.end).toString()).put("ongoing",active?.let {it.start<=p.start&&it.end==p.end}==true)
        IntervalDetails(day,item,p.planned){chosen=null}
    }
}

@Composable private fun FlowRowItem(day: JSONObject,p: StoryPeriod,ongoing: Boolean,onClick: ()->Unit) {
    val date=day.optString("date_local")
    val from=intervalClock(Instant.ofEpochMilli(p.start).toString(),date)
    val to=if(ongoing)"зараз" else intervalClock(Instant.ofEpochMilli(p.end).toString(),date)
    val color=powerColor(p.state);val shape=RoundedCornerShape(12.dp)
    val surface=if(p.planned)Color.Transparent else if(ongoing)color.copy(alpha=.09f) else SurfaceColor
    val outline=when {p.planned->Modifier.dashedOutline(Hairline);ongoing->Modifier.border(1.dp,color.copy(alpha=.32f),shape);else->Modifier}
    BoxWithConstraints(Modifier.fillMaxWidth().clip(shape).background(surface).then(outline).clickable(onClick=onClick).semantics {contentDescription="${if(p.planned)"Графік" else "Факт"}: ${powerLabel(p.state)}, $from–$to"}) {
        val stack=maxWidth.value/LocalDensity.current.fontScale<290
        val duration=(if(ongoing)"триває · ≥" else "")+minutes((p.end-p.start)/60000.0)
        Row(Modifier.fillMaxWidth().heightIn(min=54.dp).padding(horizontal=14.dp,vertical=11.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            EnergyChip(p.state,p.planned)
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text("$from–$to",style=MaterialTheme.typography.titleSmall,fontWeight=if(ongoing)FontWeight.Bold else FontWeight.Medium)
                if(stack)Text(duration,style=MaterialTheme.typography.bodySmall,color=color)
            }
            if(!stack)Text(duration,style=MaterialTheme.typography.bodySmall,fontWeight=if(ongoing)FontWeight.Bold else FontWeight.Medium,color=color)
            Icon(Icons.Default.ChevronRight,null,modifier=Modifier.size(14.dp),tint=Quiet)
        }
    }
}

@Composable fun DaylightAnalytics(s: ViewerState,model: ViewerModel?,onDay: (String)->Unit) {
    val now=liveClock();val reference=Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate().toString()
    LaunchedEffect(s.days,s.deviceId,s.syncedAt,reference){model?.refreshComparison()}
    var visible by rememberSaveable(s.days,s.group,s.deviceId){mutableIntStateOf(3)}
    val days=remember(s.analytics?.toString(),s.days,reference){datedAnalytics(s.analytics,s.days,reference)}
    val totals=s.analytics?.optJSONObject("totals");val scale=dailyScale(days)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        listOf(7,30).forEach {n->CompactFilter(s.days==n,"$n днів"){model?.selectDays(n)}}
    }
    Column(verticalArrangement=Arrangement.spacedBy(6.dp),modifier=Modifier.padding(top=4.dp,bottom=8.dp)) {
        Text("Без світла",style=MaterialTheme.typography.bodySmall,color=Muted)
        val amounts=days.mapNotNull(::measuredDuration)
        val total=if(amounts.isEmpty())null else totals?.nullableNumber("actual_outage_minutes")?:amounts.sum()
        val incomplete=total!=null&&days.any {!measurementComplete(it,reference)}
        Text((if(incomplete)"≥" else "")+minutes(total),style=MaterialTheme.typography.displaySmall.copy(fontSize=44.sp,lineHeight=48.sp),fontWeight=FontWeight.ExtraBold,color=PowerOff)
        val trend=periodTrend(s.analytics,s.previousAnalytics,reference)
        if(trend!=null) {
            Text("${signedMinutes(trend.delta)} / день",style=MaterialTheme.typography.bodySmall,color=if(trend.delta>0)PowerOff else if(trend.delta<0)PowerOn else Muted)
            Text("Проти попередніх ${s.days} днів",style=MaterialTheme.typography.labelSmall,color=Muted)
        }
    }
    PairedWeekBars(days.takeLast(7),onDay)
    SmallHeading("ДНІ · ФАКТ / ГРАФІК",Modifier.padding(top=8.dp,bottom=4.dp))
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(18.dp)) {
        days.asReversed().take(visible).forEach {day->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable {onDay(day.optString("date_local"))}.padding(vertical=3.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                val delta=completeDayDelta(day,reference)
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text(dayLabel(day.optString("date_local")),Modifier.weight(1f),style=MaterialTheme.typography.titleSmall,fontWeight=FontWeight.SemiBold)
                    if(delta!=null)Text(signedMinutes(delta),style=MaterialTheme.typography.labelMedium,color=if(delta>0)PowerOff else if(delta<0)PowerOn else Muted,modifier=Modifier.semantics {
                        contentDescription=when {delta>0->minutes(delta)+" більше без світла за план";delta<0->minutes(-delta)+" менше без світла за план";else->"Тривалість збіглася з планом"}
                    })
                    else if(measuredDuration(day)!=null&&!measurementComplete(day,reference))Icon(Icons.Default.DataUsage,"Неповні вимірювання",tint=Muted,modifier=Modifier.size(14.dp))
                    Icon(Icons.Default.ChevronRight,null,tint=Muted,modifier=Modifier.size(14.dp))
                }
                val amount=measuredDuration(day)
                DurationRow("Факт",amount,scale,false,amount!=null&&!measurementComplete(day,reference))
                DurationRow("Графік",day.nullableNumber("planned_outage_minutes"),scale,true)
            }
        }
    }
    if(visible<days.size)TextButton(onClick={visible=(visible+7).coerceAtMost(days.size)},modifier=Modifier.fillMaxWidth()){Text("Показати більше",color=Muted,style=MaterialTheme.typography.labelLarge)}
}

@Composable fun DurationRow(label: String,value: Double?,scale: Double,planned: Boolean,minimum: Boolean=false) {
    val font=LocalDensity.current.fontScale
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(label,Modifier.width(40.dp*font),color=Muted,style=MaterialTheme.typography.labelSmall,maxLines=1)
        Box(Modifier.weight(1f)){DurationTrack(value,scale,planned)}
        Text((if(minimum)"≥" else "")+durationClock(value),Modifier.width(48.dp*font),color=if(value==null||planned)Muted else PowerOff,style=MaterialTheme.typography.labelMedium,textAlign=androidx.compose.ui.text.style.TextAlign.End,maxLines=1)
    }
}
