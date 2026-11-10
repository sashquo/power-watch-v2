package com.example.powerwatchviewer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant

data class AgendaPeriod(val start: Long,val end: Long,val left: ChartInterval,val right: ChartInterval)
fun agendaPeriods(left: List<ChartInterval>,right: List<ChartInterval>): List<AgendaPeriod> {
    val bounds=(left+right).flatMap {listOf(it.start,it.end)}.distinct().sorted()
    return bounds.zipWithNext().mapNotNull {(a,b)->
        val l=left.find {a>=it.start&&a<it.end};val r=right.find {a>=it.start&&a<it.end}
        if(l==null||r==null||a==b)null else AgendaPeriod(a,b,l,r)
    }
}
@Composable fun DayAgenda(day: JSONObject,left: List<ChartInterval>,right: List<ChartInterval>,leftTitle: String="План",rightTitle: String="Факт",rightPlanned: Boolean=false,onOpen: (() -> Unit)?=null,onlyOutages: Boolean=false,fromNow: Boolean=false) {
    var selected by remember {mutableStateOf<Pair<ChartInterval,Boolean>?>(null)}
    val now=liveClock();val date=day.getString("date_local")
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("Час",Modifier.width(94.dp),style=MaterialTheme.typography.labelSmall,color=Muted)
        Text(leftTitle,Modifier.weight(1f),style=MaterialTheme.typography.labelLarge,color=Muted)
        Text(rightTitle,Modifier.weight(1f),style=MaterialTheme.typography.labelLarge,color=Muted)
    }
    agendaPeriods(left,right).filter {!fromNow||it.end>now}.filter {!onlyOutages||it.left.state=="POWER_OFF"||it.right.state=="POWER_OFF"}.forEach {p->
        val current=now in p.start until p.end
        if(current)Text("Зараз · ${localTime(Instant.ofEpochMilli(now).toString())}",style=MaterialTheme.typography.labelSmall,color=Blue)
        Row(Modifier.fillMaxWidth().background(if(current)Blue.copy(alpha=.09f) else androidx.compose.ui.graphics.Color.Transparent,RoundedCornerShape(10.dp)).padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Column(Modifier.width(94.dp)) {
                Text(intervalClock(Instant.ofEpochMilli(p.start).toString(),date),style=MaterialTheme.typography.bodyMedium,fontWeight=FontWeight.SemiBold)
                Text("до "+intervalClock(Instant.ofEpochMilli(p.end).toString(),date),style=MaterialTheme.typography.labelMedium,color=Muted)
                Text(minutes((p.end-p.start)/60000.0),style=MaterialTheme.typography.labelSmall,color=Muted)
            }
            listOf(p.left to true,p.right to rightPlanned).forEachIndexed {index,(interval,planned)->
                val label=when(interval.state){"POWER_ON"->"Є";"POWER_OFF"->"Немає";else->"—"}
                Box(Modifier.weight(1f).heightIn(min=48.dp).background(powerColor(interval.state).copy(alpha=.14f),RoundedCornerShape(8.dp)).clickable {if(onOpen!=null)onOpen() else selected=interval to planned}.semantics {contentDescription="${if(index==0)leftTitle else rightTitle}: ${powerLabel(interval.state)}, ${localTime(Instant.ofEpochMilli(p.start).toString())}–${intervalClock(Instant.ofEpochMilli(p.end).toString(),date)}"}.padding(6.dp),contentAlignment=Alignment.Center) {
                    Text(label,color=powerColor(interval.state),style=MaterialTheme.typography.labelLarge,fontWeight=FontWeight.SemiBold)
                }
            }
        }
        HorizontalDivider(color=Muted.copy(alpha=.08f))
    }
    Text("— без даних · натисни стан для деталей",style=MaterialTheme.typography.labelSmall,color=Muted)
    selected?.let {(p,planned)->
        val item=JSONObject(p.item.toString()).put("state",p.state)
        if(!planned&&p.state=="UNKNOWN"&&p.end>now){
            if(p.start>=now)item.put("future",true) else item.put("end",Instant.ofEpochMilli(now).toString())
        }
        IntervalDetails(day,item,planned){selected=null}
    }
}
