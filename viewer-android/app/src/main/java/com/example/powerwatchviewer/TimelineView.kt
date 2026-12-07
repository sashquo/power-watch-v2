package com.example.powerwatchviewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

fun intervalClock(at: String,date: String): String = runCatching {
    val time=Instant.parse(at);val next=LocalDate.parse(date).plusDays(1).atStartOfDay(Kyiv).toInstant()
    val actual=time.atZone(Kyiv).toLocalDate();val day=LocalDate.parse(date)
    if(time==next)"24:00" else if(actual==day.plusDays(1))"завтра ${localTime(at)}" else if(actual>day)actual.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM"))+" "+localTime(at) else if(actual<day)"вчора ${localTime(at)}" else localTime(at)
}.getOrDefault("—")
@OptIn(ExperimentalLayoutApi::class)
@Composable fun Timeline(data: JSONObject?) {
    if(data==null){Panel {Text("Графік ще завантажується",color=Muted)};return}
    var mode by rememberSaveable(data.optString("date_local")){mutableStateOf("day")}
    val planned=data.optJSONArray("planned")?.objects()?:emptyList()
    val actual=data.optJSONArray("segments")?.objects()?:emptyList()
    val now=liveClock()
    val view=graphicDay(data).apply {
        if(mode=="night")put("end",LocalDate.parse(data.getString("date_local")).atTime(6,0).atZone(Kyiv).toInstant().toString())
    }
    var expanded by rememberSaveable(data.optString("date_local")){mutableStateOf(false)}
    Panel {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
            Text(planDayState(data),style=MaterialTheme.typography.labelLarge,color=Muted)
            Icon(if(data.optBoolean("schedule_verified"))Icons.Default.CheckCircleOutline else Icons.Default.CloudOff,null,tint=Muted,modifier=Modifier.size(16.dp))
        }
        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            listOf("now" to "Від зараз","day" to "24 год","night" to "Ніч 00–06","zoom" to "Лише відключення").forEach {(key,label)->FilterChip(mode==key,onClick={mode=key},label={Text(label,style=MaterialTheme.typography.labelMedium)})}
        }
        val left=chartIntervals(view,planned,true)
        val right=chartIntervals(view,actual,false)
        ScheduleFreshness(data.optString("schedule_checked_at",data.optString("schedule_fetched_at")),data.optBoolean("schedule_verified"))
        OutageComparisonStrip(view,left,right,now,mode)
        TextButton(onClick={expanded=!expanded},modifier=Modifier.fillMaxWidth()) {
            Text(if(expanded)"Згорнути інтервали" else "Показати всі інтервали")
        }
        if(expanded)DayAgenda(view,left,right,onlyOutages=mode=="zoom",fromNow=mode=="now")
        ExactIntervals(data,planned,actual)
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ExactIntervals(day: JSONObject,plan: List<JSONObject>,actual: List<JSONObject>) {
    var expanded by rememberSaveable(day.optString("date_local")){mutableStateOf(false)}
    var selected by remember {mutableStateOf<Pair<JSONObject,Boolean>?>(null)}
    TextButton(onClick={expanded=!expanded},modifier=Modifier.fillMaxWidth()) {
        Icon(Icons.Default.FormatListBulleted,null,Modifier.size(18.dp));Spacer(Modifier.width(7.dp));Text("Точні інтервали",Modifier.weight(1f));Icon(Icons.Default.ChevronRight,null)
    }
    if(expanded)ModalBottomSheet(onDismissRequest={expanded=false},containerColor=SurfaceColor) {Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Точні інтервали · ${dayLabel(day.getString("date_local"))}",style=MaterialTheme.typography.titleMedium)
        if(plan.isNotEmpty()){Text("План",style=MaterialTheme.typography.labelLarge,color=Muted);plan.forEach {s->IntervalLine(day,s,true){expanded=false;selected=s to true}}}
        Text("Факт",style=MaterialTheme.typography.labelLarge,color=Muted)
        actual.filter {Instant.parse(it.getString("start")).toEpochMilli()<System.currentTimeMillis()}.forEach {s->
            val copy=if(s.optString("state")=="UNKNOWN")JSONObject(s.toString()).put("end",Instant.ofEpochMilli(minOf(Instant.parse(s.getString("end")).toEpochMilli(),System.currentTimeMillis())).toString()) else s
            IntervalLine(day,copy,false){expanded=false;selected=copy to false}
        }
    }}
    selected?.let {(item,planned)->IntervalDetails(day,item,planned){selected=null}}
}
@Composable private fun IntervalLine(day: JSONObject,item: JSONObject,plan: Boolean,onClick: ()->Unit) {
    val a=item.getString(if(plan)"start_utc" else "start");val b=item.getString(if(plan)"end_utc" else "end")
    val state=if(plan)"POWER_OFF" else item.optString("state")
    val tint=when(state){"POWER_ON"->PowerOn;"POWER_OFF"->PowerOff;else->NoData}
    Row(Modifier.fillMaxWidth().clickable(onClick=onClick).padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
        Icon(when(state){"POWER_ON"->Icons.Default.Bolt;"POWER_OFF"->Icons.Default.PowerOff;else->Icons.Default.SensorsOff},powerLabel(state),tint=tint,modifier=Modifier.size(18.dp))
        Column(Modifier.weight(1f)){Text("${intervalClock(a,day.getString("date_local"))} → ${intervalClock(b,day.getString("date_local"))}",style=MaterialTheme.typography.bodyMedium,fontWeight=FontWeight.SemiBold);if(!plan&&state=="UNKNOWN")Text("Без даних",style=MaterialTheme.typography.labelSmall,color=Muted)}
        Text(minutes((Instant.parse(b).toEpochMilli()-Instant.parse(a).toEpochMilli())/60000.0),style=MaterialTheme.typography.labelSmall,color=Muted)
        Icon(Icons.Default.ChevronRight,null,tint=Muted,modifier=Modifier.size(16.dp))
    }
}
