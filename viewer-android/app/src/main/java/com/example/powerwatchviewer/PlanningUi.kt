package com.example.powerwatchviewer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import org.json.JSONObject
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToInt

fun deltaLabel(value: Double?,verb: String): String = when {
    value==null->"Межу не зафіксовано"
    value==0.0->"$verb вчасно"
    abs(value)<1->"$verb у межах хвилини"
    else->"$verb на ${minutes(abs(value).roundToInt().toDouble())} ${if(value<0)"раніше" else "пізніше"}"
}
fun planDayState(data: JSONObject): String {
    val state=data.optString("schedule_state")
    return when {
        data.optString("day_status")=="WaitingForSchedule"->"Ще не опублікували"
        state=="STALE"->"Збережений графік"
        else->scheduleLabel(state)
    }
}
@Composable fun ScheduleFreshness(checked: String?,verified: Boolean) {
    val known=!checked.isNullOrBlank()&&checked!="null"
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
        Icon(if(verified&&known)Icons.Default.CheckCircleOutline else if(!known)Icons.Default.Schedule else Icons.Default.CloudOff,null,tint=if(verified&&known)Blue else Muted,modifier=Modifier.size(14.dp))
        Text(if(checked.isNullOrBlank()||checked=="null")"Ще не перевірено" else "Перевірено ${friendlyTime(checked).replace("Сьогодні · ","о ")}",style=MaterialTheme.typography.labelSmall,color=Muted)
    }
}
@Composable fun KeyDot(color: Color,label: String) {
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {Box(Modifier.size(7.dp).background(color,CircleShape));Text(label,color=Muted,style=MaterialTheme.typography.labelSmall)}
}
@Composable fun PlanComparison(data: JSONObject?) {
    val comparison=data?.optJSONObject("comparison")?:return
    val windows=comparison.optJSONArray("windows")?.objects()?:emptyList()
    val episodes=comparison.optJSONArray("episodes")?.objects()?:emptyList()
    if(windows.isEmpty()&&episodes.isEmpty())return
    Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("План проти факту",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
        if(comparison.optString("basis")=="saved")Text("Порівнюю зі збереженим планом",style=MaterialTheme.typography.bodySmall,color=Amber)
        windows.forEach { w->ComparisonWindow(w) }
        val matched=windows.flatMap { w->val ids=w.optJSONArray("episode_ids");(0 until (ids?.length()?:0)).map {ids!!.getString(it)} }.toSet()
        val unmatched=episodes.filter {it.optString("id") !in matched}
        if(unmatched.isNotEmpty())ExpandablePanel(if(windows.isEmpty())"Фактичні відключення" else "Поза вікнами плану") {
            unmatched.forEach { e->EpisodeSummary(e) }
        }
        if(comparison.optString("basis")!="none")ExpandablePanel("Цифри порівняння") {
            Metric("Без світла поза планом",minutes(comparison.nullableNumber("outside_minutes")),Amber)
            Metric("Світло було під час плану",minutes(comparison.nullableNumber("powered_during_plan_minutes")),Blue)
            Text("Лише час із даними. Порівняння з останнім збереженим планом дня.",color=Muted,style=MaterialTheme.typography.bodySmall)
            data?.optString("schedule_changed_at")?.takeIf {it.isNotBlank()&&it!="null"}?.let {Text("Редакція · ${friendlyTime(it)}",color=Muted,style=MaterialTheme.typography.bodySmall)}
        }
    }
}
@Composable private fun ComparisonWindow(w: JSONObject) {
    var expanded by rememberSaveable(w.optString("id")) {mutableStateOf(false)}
    val status=w.optString("status")
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Icon(when(status){"complete"->Icons.Default.CheckCircleOutline;"pending"->Icons.Default.Schedule;"no_outage"->Icons.Default.Bolt;else->Icons.Default.Timeline},null,tint=if(status=="complete"||status=="no_outage")Blue else Amber,modifier=Modifier.size(20.dp))
            Text(when(status){"complete"->"Світло повернулось";"pending"->"Ще попереду";"no_outage"->"Не вимикали";"unobserved"->"Немає спостережень";else->"Є частина даних"},style=MaterialTheme.typography.labelLarge,color=Muted)
        }
        ComparisonTimeRow("План",w.optString("planned_start"),w.optString("planned_end"),Muted)
        ComparisonTimeRow("Факт",w.optString("actual_start"),w.optString("actual_end"),Amber)
        WindowBars(w)
        if(status!="pending") {
            if(w.nullableNumber("start_delta_minutes")!=null)Text(deltaLabel(w.nullableNumber("start_delta_minutes"),"Вимкнули"),style=MaterialTheme.typography.bodyMedium)
            if(w.nullableNumber("end_delta_minutes")!=null)Text(deltaLabel(w.nullableNumber("end_delta_minutes"),"Дали"),color=Blue,style=MaterialTheme.typography.bodyMedium)
            if(status=="partial"||status=="unobserved")Text("Прогалини не додаю до відключення",color=Muted,style=MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick={expanded=!expanded},contentPadding=PaddingValues(0.dp)) {
            Icon(if(expanded)Icons.Default.ExpandLess else Icons.Default.ExpandMore,null,Modifier.size(18.dp));Text(if(expanded)"Менше" else "Тривалість і деталі")
        }
        if(expanded) {
            Metric("За планом",minutes(runCatching {(Instant.parse(w.getString("planned_end")).toEpochMilli()-Instant.parse(w.getString("planned_start")).toEpochMilli())/60000.0}.getOrNull()))
            Metric(if(status=="complete")"Фактично" else "Виміряно",minutes(w.nullableNumber("measured_minutes")),Amber)
            w.nullableNumber("duration_delta_minutes")?.let {Metric("Різниця",if(abs(it)<1)"У межах хвилини" else "${if(it<0)"−" else "+"}${minutes(abs(it).roundToInt().toDouble())}")}
            Text("Межі — підтверджені зміни датчика. — означає, що межу не зафіксовано.",style=MaterialTheme.typography.bodySmall,color=Muted)
        }
    }
}
@Composable fun ComparisonTimeRow(label: String,start: String,end: String,color: Color) {
    val timeStyle=if(LocalDensity.current.fontScale>1.3f)MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        if(label.isNotBlank())Text(label,Modifier.width(42.dp),color=Muted,style=MaterialTheme.typography.labelMedium)
        Text(localTime(start),style=timeStyle,fontWeight=FontWeight.SemiBold,color=color)
        Icon(Icons.Default.ArrowForward,null,tint=Muted,modifier=Modifier.size(16.dp))
        Text(localTime(end),style=timeStyle,fontWeight=FontWeight.SemiBold,color=color)
    }
}
@Composable private fun WindowBars(w: JSONObject) {
    val p=runCatching {Instant.parse(w.getString("planned_start")).toEpochMilli() to Instant.parse(w.getString("planned_end")).toEpochMilli()}.getOrNull()?:return
    val a=runCatching {Instant.parse(w.getString("actual_start")).toEpochMilli()}.getOrNull()
    val b=runCatching {Instant.parse(w.getString("actual_end")).toEpochMilli()}.getOrNull()
    val from=minOf(p.first,a?:p.first);val to=maxOf(p.second,b?:p.second);val length=(to-from).coerceAtLeast(1)
    val muted = Muted
    val outage = PowerOff
    Canvas(Modifier.fillMaxWidth().height(24.dp).semantics {contentDescription="Графік і підтверджений факт"}) {
        val h=5.dp.toPx()
        drawLine(muted,Offset((p.first-from).toFloat()/length*size.width,h),Offset((p.second-from).toFloat()/length*size.width,h),h,cap=androidx.compose.ui.graphics.StrokeCap.Round)
        if(a!=null&&b!=null)drawLine(outage,Offset((a-from).toFloat()/length*size.width,3*h),Offset((b-from).toFloat()/length*size.width,3*h),h,cap=androidx.compose.ui.graphics.StrokeCap.Round)
        else drawLine(muted.copy(alpha=.2f),Offset(0f,3*h),Offset(size.width,3*h),h)
    }
}
@Composable private fun EpisodeSummary(e: JSONObject) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
        Icon(Icons.Default.PowerOff,null,tint=Amber,modifier=Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {Text("${localTime(e.optString("off_at"))} → ${localTime(e.optString("on_at"))}",fontWeight=FontWeight.SemiBold);Text(if(e.optBoolean("complete"))"Підтверджені межі" else "Спостерігали ${localTime(e.optString("observed_start"))}–${localTime(e.optString("observed_end"))}",style=MaterialTheme.typography.bodySmall,color=Muted)}
        Text(minutes(e.nullableNumber("measured_minutes")),color=Amber)
    }
}
@Composable fun IntervalDetails(day: JSONObject,item: JSONObject,planned: Boolean,onClose: ()->Unit) {IntervalGraphicSheet(day,item,planned,onClose)}
data class ObservationPeriod(val start: String,val end: String,val state: String,val records: List<JSONObject>,val gap: Boolean=false)
fun observationPeriods(events: List<JSONObject>): List<ObservationPeriod> {
    val output=mutableListOf<ObservationPeriod>()
    for(e in events.sortedWith(compareBy({it.optString("observed_at")},{it.optString("event_id")}))) {
        val at=e.optString("observed_at");val last=output.lastOrNull()
        val gap=last?.let {runCatching {Instant.parse(at).toEpochMilli()-Instant.parse(it.end).toEpochMilli()}.getOrDefault(Long.MAX_VALUE)}?:0
        if(last!=null&&gap>15*60000)output.add(ObservationPeriod(last.end,at,"UNKNOWN",emptyList(),true))
        if(last!=null&&gap in 0..15*60000&&last.state==e.optString("state")&&e.optString("kind")!="startup")output[output.lastIndex]=last.copy(end=at,records=last.records+e)
        else output.add(ObservationPeriod(at,at,e.optString("state"),listOf(e)))
    }
    return output.reversed()
}
@Composable fun ObservationJournal(events: List<JSONObject>) {
    val periods=remember(events) {observationPeriods(events)}
    if(periods.isEmpty()){Panel {Text("Апдейтів ще немає",color=Muted)};return}
    ExpandablePanel("Періоди датчика · ${periods.size}") {
        periods.forEach { p->
            var raw by rememberSaveable(p.start,p.end,p.state) {mutableStateOf(false)}
            val tint=when(p.state){"POWER_ON"->PowerOn;"POWER_OFF"->PowerOff;else->NoData}
            Row(Modifier.fillMaxWidth().clickable {raw=!raw}.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Icon(if(p.gap)Icons.Default.SensorsOff else if(p.state=="POWER_ON")Icons.Default.Bolt else Icons.Default.PowerOff,null,tint=tint)
                Column(Modifier.weight(1f)) {Text(if(p.gap)"Розрив зв’язку" else powerLabel(p.state),fontWeight=FontWeight.SemiBold);Text("${localTime(p.start,true)} → ${localTime(p.end)}",color=Muted,style=MaterialTheme.typography.bodySmall)}
                if(!p.gap)Text("${p.records.size}",color=Muted,style=MaterialTheme.typography.labelSmall)
                Icon(if(raw)Icons.Default.ExpandLess else Icons.Default.ExpandMore,null,tint=Muted,modifier=Modifier.size(18.dp))
            }
            if(raw) {
                Text(if(p.gap)"Цей час не виміряний" else "${p.records.size} апдейтів · це спостереження, не точна тривалість",style=MaterialTheme.typography.bodySmall,color=Muted)
                p.records.asReversed().forEach {e->Text("${localTime(e.optString("observed_at"),true)} · ${when(e.optString("kind")){"transition"->"Зміна стану";"startup"->"Запуск датчика";else->"Апдейт"}}",style=MaterialTheme.typography.bodySmall,color=Muted)}
            }
            HorizontalDivider(color=Muted.copy(alpha=.12f))
        }
    }
}
