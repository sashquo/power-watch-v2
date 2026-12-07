package com.example.powerwatchviewer

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs

data class ChartInterval(val start: Long,val end: Long,val state: String,val item: JSONObject)
data class ChartLabel(val x: Float,val width: Float,val text: String)
data class AxisTick(val at: Long,val label: String)

fun chartFraction(at: Long,start: Long,end: Long): Float = ((at-start).toDouble()/(end-start).coerceAtLeast(1)).toFloat().coerceIn(0f,1f)
fun chartIntervals(day: JSONObject,items: List<JSONObject>,planned: Boolean): List<ChartInterval> {
    val start=Instant.parse(day.getString("start")).toEpochMilli();val end=Instant.parse(day.getString("end")).toEpochMilli()
    val known=day.optString("day_status",day.optString("schedule_state")) in listOf("ScheduleApplies","NoOutages")
    val parsed=items.mapNotNull {item->runCatching {
        val a=Instant.parse(item.getString(if(planned)"start_utc" else "start")).toEpochMilli().coerceAtLeast(start)
        val b=Instant.parse(item.getString(if(planned)"end_utc" else "end")).toEpochMilli().coerceAtMost(end)
        ChartInterval(a,b,if(planned&&known)"POWER_OFF" else if(planned)"UNKNOWN" else item.optString("state","UNKNOWN"),item)
    }.getOrNull()?.takeIf {it.end>it.start}}.sortedBy {it.start}
    val result=mutableListOf<ChartInterval>();var cursor=start
    fun gap(a: Long,b: Long) {if(b>a){val state=if(planned&&known)"POWER_ON" else "UNKNOWN";result+=ChartInterval(a,b,state,JSONObject().put(if(planned)"start_utc" else "start",Instant.ofEpochMilli(a).toString()).put(if(planned)"end_utc" else "end",Instant.ofEpochMilli(b).toString()).put("state",state).put("status",if(known)"ScheduleApplies" else "UNKNOWN"))}}
    for(p in parsed){gap(cursor,p.start);if(p.end>cursor)result+=p.copy(start=maxOf(cursor,p.start));cursor=maxOf(cursor,p.end)}
    gap(cursor,end);return result
}

// Widths come from the actual Compose text measurer, in the same pixel space as the track.
fun placeChartLabels(intervals: List<ChartInterval>,start: Long,end: Long,width: Float,now: Long?,measure: (String)->Float,date: String): List<ChartLabel> {
    if(width<=0)return emptyList()
    fun label(p: ChartInterval)="${intervalClock(Instant.ofEpochMilli(p.start).toString(),date)}–${intervalClock(Instant.ofEpochMilli(p.end).toString(),date)}"
    val ordered=intervals.sortedWith(compareBy<ChartInterval> {when {now!=null&&now>=it.start&&now<it.end->0;now!=null&&it.start>now&&it.state=="POWER_OFF"->1;it.state=="POWER_OFF"->2;else->3}}.thenBy {it.start})
    val placed=mutableListOf<ChartLabel>()
    val marker=now?.takeIf {it>start&&it<end}?.let {chartFraction(it,start,end)*width}
    for(p in ordered){val left=chartFraction(p.start,start,end)*width;val right=chartFraction(p.end,start,end)*width;val text=label(p);val w=measure(text)
        if(w+12>right-left)continue
        var x=(left+right-w)/2
        if(marker!=null&&x<marker+5&&x+w>marker-5){x=if(marker-w-6>=left+6)marker-w-6 else if(marker+6+w<=right-6)marker+6 else continue}
        if(placed.any {x<it.x+it.width+8&&x+w+8>it.x})continue
        placed+=ChartLabel(x,w,text)
    };return placed.sortedBy {it.x}
}
fun timelineTicks(start: Long,end: Long,widthDp: Float,fontScale: Float): List<AxisTick> {
    val hours=(end-start)/3600000.0
    val gaps=(widthDp/(56*fontScale)).toInt().coerceAtLeast(1)
    val step=(if(hours<=8)listOf(1,2,3,6) else listOf(3,6,12,24)).firstOrNull {hours/it<=gaps}?:24
    val date=Instant.ofEpochMilli(start).atZone(Kyiv).toLocalDate()
    fun label(at: java.time.ZonedDateTime): String = when {
        at.toLocalDate()==date.plusDays(1)&&at.hour==0&&at.minute==0 -> "24:00"
        at.toLocalDate()>date -> at.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM HH:mm"))
        else -> "%02d:%02d".format(at.hour,at.minute)
    }
    val ticks=mutableListOf<AxisTick>();var at=Instant.ofEpochMilli(start).atZone(Kyiv)
    while(at.toInstant().toEpochMilli()<=end){val ms=at.toInstant().toEpochMilli();if(ms==start||ms==end||at.hour%step==0)ticks+=AxisTick(ms,label(at));at=at.plusHours(1)}
    if(ticks.lastOrNull()?.at!=end)ticks+=AxisTick(end,label(Instant.ofEpochMilli(end).atZone(Kyiv)))
    return ticks.groupBy {it.label}.flatMap {(_,same)->if(same.size>1)same.map {it.copy(label=it.label+Instant.ofEpochMilli(it.at).atZone(Kyiv).offset.toString())} else same}.sortedBy {it.at}
}
fun placeAxisLabels(ticks: List<AxisTick>,start: Long,end: Long,width: Float,measure: (String)->Float): List<ChartLabel> {
    val placed=mutableListOf<ChartLabel>()
    val priority=listOfNotNull(ticks.firstOrNull(),ticks.lastOrNull())+ticks.drop(1).dropLast(1)
    priority.distinctBy {it.at}.forEach {t->val w=measure(t.label);if(w>width)return@forEach;val x=(chartFraction(t.at,start,end)*width-w/2).coerceIn(0f,width-w)
        if(placed.none {x<it.x+it.width+6&&x+w+6>it.x})placed+=ChartLabel(x,w,t.label)
    };return placed.sortedBy {it.x}
}

// Actual ON skips an already active planned outage. Actual OFF uses only its active window.
// A missing day between now and a future window cannot be silently treated as outage-free.
fun cockpitNext(schedule: JSONObject?,state: String,now: Long): PlanChange? {
    if(state !in listOf("POWER_ON","POWER_OFF")||schedule==null)return null
    val all=(schedule.optJSONArray("slots")?.objects()?:emptyList()).filter {it.optString("status")=="ScheduleApplies"}.mapNotNull {runCatching {Instant.parse(it.getString("start_utc")).toEpochMilli() to Instant.parse(it.getString("end_utc")).toEpochMilli()}.getOrNull()?.takeIf {p->p.second>p.first}}.sortedBy {it.first}
    val merged=mutableListOf<Pair<Long,Long>>()
    all.forEach {p->val last=merged.lastOrNull();if(last!=null&&p.first<=last.second)merged[merged.lastIndex]=last.first to maxOf(p.second,last.second) else merged+=p}
    val target=if(state=="POWER_OFF")merged.firstOrNull {now>=it.first&&now<it.second} else merged.firstOrNull {it.first>now}
    target?:return null
    val days=schedule.optJSONArray("days")?.objects().orEmpty().associateBy {it.optString("date_local")}
    var date=Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate();val last=Instant.ofEpochMilli(if(state=="POWER_OFF")now else target.first).atZone(Kyiv).toLocalDate()
    while(!date.isAfter(last)){if(days[date.toString()]?.optString("status") !in listOf("ScheduleApplies","NoOutages"))return null;date=date.plusDays(1)}
    val fetched=runCatching {Instant.parse(schedule.getString("fetched_at")).toEpochMilli()}.getOrNull()?:return null
    val fresh=schedule.optString("state")=="FRESH"&&now-fetched in 0 until 30*60000
    return PlanChange(if(state=="POWER_OFF")target.second else target.first,state=="POWER_OFF",target.second,fresh,target.first)
}
data class ChangeImpact(val title: String,val value: String?,val detail: String,val delta: Double?)
fun changeImpact(change: JSONObject,reference: String=today()): ChangeImpact {
    val days=change.optJSONArray("days")?.objects().orEmpty()
    val day=days.firstOrNull {it.optString("date_local")==reference}?:days.firstOrNull {it.optString("date_local")>reference}?:days.firstOrNull()
    if(day==null)return ChangeImpact("Змінився план",null,"Немає повного порівняння",null)
    val name=dayLabel(day.optString("date_local"),reference)
    val delta=day.nullableNumber("delta_minutes")
    if(day.optBoolean("comparable")&&delta!=null&&delta!=0.0)return ChangeImpact("$name · ${if(delta>0)"більше" else "менше"} без світла","${if(delta>0)"+" else "−"}${minutes(abs(delta))}","${days.size.let {if(it>1)"Змінено днів: $it" else "За оновленим планом"}}",delta)
    val shifts=day.optJSONArray("changes")?.objects().orEmpty()
    val shift=shifts.firstOrNull {it.optString("type")=="shift"}
    if(shift!=null){val before=shift.optJSONArray("before")?.optJSONObject(0);val after=shift.optJSONArray("after")?.optJSONObject(0)
        val ending=(shift.nullableNumber("end_delta_minutes")?:0.0)!=0.0;val key=if(ending)"end_utc" else "start_utc"
        if(before!=null&&after!=null)return ChangeImpact("$name · ${if(ending)"повернення" else "відключення"}",null,"${intervalClock(before.optString(key),day.optString("date_local"))} → ${intervalClock(after.optString(key),day.optString("date_local"))}",delta)
    }
    val after=day.optJSONObject("after")
    val published=shifts.any {it.optString("type")=="published"}
    val total=if(after?.optString("status") in listOf("ScheduleApplies","NoOutages"))after?.optJSONArray("slots")?.objects().orEmpty().sumOf {(Instant.parse(it.getString("end_utc")).toEpochMilli()-Instant.parse(it.getString("start_utc")).toEpochMilli())/60000.0} else null
    return ChangeImpact(if(published)"$name · план опубліковано" else changeTitle(change),if(published&&total!=null)"${minutes(total)} без світла" else null,if(published)"Попереднього підтвердженого плану немає" else "$name · межі у деталях",delta)
}
