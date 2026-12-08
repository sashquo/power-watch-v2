package com.example.powerwatchviewer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant

@Composable fun liveClock(): Long {
    val now by produceState(System.currentTimeMillis()) {while(true){kotlinx.coroutines.delay(15000);value=System.currentTimeMillis()}}
    return now
}
@Composable fun EnergyTrack(day: JSONObject,items: List<JSONObject>,planned: Boolean,showNow: Boolean=true,highlights: List<JSONObject> = emptyList(),onOpen: (() -> Unit)?=null) {
    val start=Instant.parse(day.getString("start")).toEpochMilli();val end=Instant.parse(day.getString("end")).toEpochMilli()
    val now=liveClock();val intervals=remember(day.toString(),items.toString(),planned){chartIntervals(day,items,planned)}
    var selected by remember(day.optString("date_local"),planned){mutableStateOf<JSONObject?>(null)}
    fun select(p: ChartInterval){if(onOpen!=null){onOpen();return};val item=JSONObject(p.item.toString()).put("state",p.state)
        if(!planned&&p.state=="UNKNOWN"&&p.end>now){if(p.start>=now)item.put("future",true) else item.put("end",Instant.ofEpochMilli(now).toString())}
        selected=item
    }
    val density=LocalDensity.current;val measurer=rememberTextMeasurer();val style=MaterialTheme.typography.labelSmall.copy(fontWeight=FontWeight.SemiBold)
    val colors = powerColors()
    val ink = Ink
    val description=intervals.joinToString("; "){"${intervalClock(Instant.ofEpochMilli(it.start).toString(),day.getString("date_local"))}–${intervalClock(Instant.ofEpochMilli(it.end).toString(),day.getString("date_local"))}: ${if(it.state=="UNKNOWN")"Без даних" else powerLabel(it.state)}"}
    Column(verticalArrangement=Arrangement.spacedBy(5.dp)) {
    BoxWithConstraints(Modifier.fillMaxWidth().height(56.dp).semantics {
        contentDescription=(if(planned)"План: " else "Факт: ")+description
        customActions=intervals.map {p->CustomAccessibilityAction("${powerLabel(p.state)} ${localTime(Instant.ofEpochMilli(p.start).toString())}–${intervalClock(Instant.ofEpochMilli(p.end).toString(),day.getString("date_local"))}"){select(p);true}}
    }) {
        val width=with(density){maxWidth.toPx()};val clock=now.takeIf {showNow&&it>start&&it<end}
        val labels=remember(intervals,width,density.fontScale,now/60000){placeChartLabels(intervals,start,end,width,clock,{measurer.measure(AnnotatedString(it),style).size.width.toFloat()},day.getString("date_local"))}
        val ticks=timelineTicks(start,end,maxWidth.value,density.fontScale)
        Canvas(Modifier.fillMaxSize().pointerInput(intervals,start,end,now/60000){detectTapGestures {pos->val at=start+((end-start)*pos.x/size.width).toLong();intervals.firstOrNull {at>=it.start&&at<it.end}?.let(::select)}}) {
            intervals.forEach {p->val x=chartFraction(p.start,start,end)*size.width;val right=chartFraction(p.end,start,end)*size.width;drawRect(colors.getOrElse(p.state) { colors.getValue("UNKNOWN") },Offset(x,0f),Size(right-x,size.height))
                if(p.state=="UNKNOWN"){val pastRight=(chartFraction(now,start,end)*size.width).coerceIn(x,right);var h=x;while(h<pastRight){drawLine(ink.copy(alpha=.22f),Offset(h,size.height),Offset((h+10.dp.toPx()).coerceAtMost(pastRight),0f),1.dp.toPx());h+=12.dp.toPx()}}
            }
            // UTC positions with Kyiv wall-clock labels also cover 23/25-hour days.
            ticks.forEach {t->val x=chartFraction(t.at,start,end)*size.width;drawLine(ink.copy(alpha=.2f),Offset(x,0f),Offset(x,size.height),1.dp.toPx())}
            val nightEnd=Instant.ofEpochMilli(start).atZone(Kyiv).toLocalDate().atTime(6,0).atZone(Kyiv).toInstant().toEpochMilli()
            if(nightEnd>start)drawRect(ink.copy(alpha=.09f),Offset.Zero,Size(chartFraction(nightEnd,start,end)*size.width,size.height))
            highlights.forEach {p->runCatching {val x=chartFraction(Instant.parse(p.getString("start_utc")).toEpochMilli(),start,end)*size.width;val r=chartFraction(Instant.parse(p.getString("end_utc")).toEpochMilli(),start,end)*size.width;if(r>x)drawRect(Color.White,Offset(x,2.dp.toPx()),Size(r-x,size.height-4.dp.toPx()),style=androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))}}
            clock?.let {val x=chartFraction(it,start,end)*size.width;drawLine(Color.White,Offset(x,0f),Offset(x,size.height),2.dp.toPx())}
        }
        labels.forEach {label->val p=intervals.firstOrNull {chartFraction(it.start,start,end)*width<=label.x&&chartFraction(it.end,start,end)*width>=label.x+label.width}
            Text(label.text,style=style,color=if(LocalViewerDark.current && p?.state=="UNKNOWN")Color.White else ink,maxLines=1,softWrap=false,modifier=Modifier.offset(x=with(density){label.x.toDp()},y=14.dp))
        }
    }
    val important=intervals.filter {it.state=="POWER_OFF"}.sortedWith(compareBy<ChartInterval> {if(now in it.start until it.end)0 else if(it.start>now)1 else 2}.thenBy {it.start}).take(3).sortedBy {it.start}
    important.forEach {p->
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable {select(p)}.padding(vertical=4.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(6.dp,28.dp).background(PowerOff))
            Column(Modifier.weight(1f)) {
                Text("${intervalClock(Instant.ofEpochMilli(p.start).toString(),day.getString("date_local"))}–${intervalClock(Instant.ofEpochMilli(p.end).toString(),day.getString("date_local"))}",style=MaterialTheme.typography.bodyMedium,fontWeight=FontWeight.SemiBold)
                Text(if(now in p.start until p.end)"Поточне "+(if(planned)"за планом" else "вимірювання") else if(p.start>now)"Далі" else "Завершено",style=MaterialTheme.typography.labelSmall,color=Muted)
            }
            Text(minutes((p.end-p.start)/60000.0),style=MaterialTheme.typography.labelMedium,color=PowerOff)
        }
    }
    }
    selected?.let {IntervalDetails(day,it,planned){selected=null}}
}
@Composable fun EnergyAxis(day: JSONObject) {
    val start=Instant.parse(day.getString("start")).toEpochMilli();val end=Instant.parse(day.getString("end")).toEpochMilli();val density=LocalDensity.current
    val measurer=rememberTextMeasurer();val style=MaterialTheme.typography.labelSmall
    BoxWithConstraints(Modifier.fillMaxWidth().height(25.dp*density.fontScale)) {
        val width=with(density){maxWidth.toPx()}
        placeAxisLabels(timelineTicks(start,end,maxWidth.value,density.fontScale),start,end,width,{measurer.measure(AnnotatedString(it),style).size.width.toFloat()}).forEach {label->Text(label.text,style=style,color=Muted,maxLines=1,softWrap=false,modifier=Modifier.offset(x=with(density){label.x.toDp()}))}
    }
}
