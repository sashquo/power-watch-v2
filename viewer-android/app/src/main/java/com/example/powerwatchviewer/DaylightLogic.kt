package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import kotlin.math.ceil

internal fun timestamp(value: String?): Long?=runCatching {Instant.parse(value).toEpochMilli()}.getOrNull()

/** A current label is a status observation, not an extension of measured statistics. */
fun currentRun(day: JSONObject?,device: JSONObject?,now: Long): StoryPeriod? {
    val state=effectiveState(device,now)
    if(day==null||state !in listOf("POWER_ON","POWER_OFF"))return null
    if (day.has("device_id") && device?.has("device_id") == true && day.opt("device_id") != device.opt("device_id")) return null
    val observed=timestamp(device?.optString("last_observed_at"))?:return null
    val all=runCatching {dayStory(day,now).filter {!it.planned}}.getOrDefault(emptyList())
    val last=all.lastOrNull {it.state!="UNKNOWN"}?:return null
    val maxGap = gridReadingTtlSeconds(device ?: return null) * 1000L
    if(last.state!=state||observed-last.end !in 0..maxGap||now-last.end !in 0..maxGap)return null
    val transition=timestamp(device?.optString("last_transition_at"))
    if(transition!=null&&transition>last.end)return null
    var start=last.start
    for(p in all.asReversed().dropWhile {it!=last}.drop(1)) {
        if(p.state!=state||p.end!=start)break
        start=p.start
    }
    return last.copy(start=start)
}

data class DaylightTarget(val at: Long,val from: Long?,val restoring: Boolean,val late: Boolean,val awaitingSensor: Boolean) {
    fun fraction(now: Long): Float?=from?.takeIf {it<at}?.let {((now-it).toDouble()/(at-it)).toFloat().coerceIn(0f,1f)}
}

fun daylightTarget(schedule: JSONObject?,device: JSONObject?,day: JSONObject?,now: Long): DaylightTarget? {
    val state=effectiveState(device,now)
    if(state !in listOf("POWER_ON","POWER_OFF")||!planIsFresh(schedule,now))return null
    val merged = mergedOutageWindows(schedule ?: return null)
    val run=currentRun(day,device,now)
    val observed=timestamp(device?.optString("last_observed_at"))?:return null
    // A midnight clip of today's timeline is not a new transition. A deadline on
    // yesterday's plan needs both an uninterrupted episode and a pre-deadline bulletin.
    val midnight = Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate().atStartOfDay(Kyiv).toInstant().toEpochMilli()
    val since = timestamp(device?.optString("current_state_since"))
        ?.takeIf { it > 0 && it < midnight && run?.start == midnight }
    val published = timestamp(schedule.optString("source_updated_at"))
    val candidate=if(state=="POWER_OFF") {
        // A planned outage ends the preceding window in which power was expected.
        merged.firstOrNull {now>=it.first&&now<it.second}
            ?:merged.lastOrNull { (start, end) ->
                run != null && end <= now && (end > run.start ||
                    (since != null && published != null && published <= end && since < end && start < midnight))
            }
    } else {
        // A restoration after an outage started does not create a spurious missed-off deadline.
        merged.firstOrNull {run!=null&&run.start<it.first&&now>=it.first&&now<it.second}
            ?:merged.firstOrNull {it.first>now}
    }?:return null
    val at=if(state=="POWER_OFF")candidate.second else candidate.first
    val dates=schedule.optJSONArray("days")?.objects().orEmpty().associateBy {it.optString("date_local")}
    var date=Instant.ofEpochMilli(minOf(now,at)).atZone(Kyiv).toLocalDate()
    val lastDate=Instant.ofEpochMilli(maxOf(now,at)).atZone(Kyiv).toLocalDate()
    while(!date.isAfter(lastDate)) {
        if(dates[date.toString()]?.optString("status") !in listOf("ScheduleApplies","NoOutages"))return null
        date=date.plusDays(1)
    }
    val past=now>at
    val confirmed=observed>=at&&run!=null&&run.end>=at
    val from=if(state=="POWER_OFF")maxOf(candidate.first,since ?: run?.start ?: candidate.first) else run?.start
    return DaylightTarget(at,from, state=="POWER_OFF",past&&confirmed,past&&!confirmed)
}

fun signedCountdown(target: DaylightTarget,now: Long): String = when {
    target.awaitingSensor->"Перевіряємо Sensor"
    target.late->"−"+minutes(((now-target.at).coerceAtLeast(0)/60000.0).toInt().coerceAtLeast(1).toDouble())
    else->countdown(target.at,now)
}

data class ChangeTimes(val before: String?,val after: String?,val kind: String)
fun changeTimes(day: JSONObject): List<ChangeTimes> {
    val date=day.optString("date_local")
    fun bounds(items: List<JSONObject>)=items.mapNotNull {s->val a=s.optString("start_utc");val b=s.optString("end_utc");if(timestamp(a)!=null&&timestamp(b)!=null)a to b else null}
    fun text(p: Pair<String,String>)="${intervalClock(p.first,date)}–${intervalClock(p.second,date)}"
    return day.optJSONArray("changes")?.objects().orEmpty().flatMap {c->
        val kind=c.optString("type")
        val before=bounds(c.optJSONArray("before")?.objects().orEmpty())
        val after=bounds(c.optJSONArray("after")?.objects().orEmpty())
        if(kind=="published") listOf(ChangeTimes(null,"Новий графік",kind))
        else if(before.size==1&&after.size==1) {
            val a=before.single();val b=after.single()
            val pair=when {a.second==b.second->intervalClock(a.first,date) to intervalClock(b.first,date);a.first==b.first->intervalClock(a.second,date) to intervalClock(b.second,date);else->text(a) to text(b)}
            listOf(ChangeTimes(pair.first,pair.second,kind))
        } else if(before.isNotEmpty()||after.isNotEmpty())listOf(ChangeTimes(before.takeIf {it.isNotEmpty()}?.joinToString {text(it)},after.takeIf {it.isNotEmpty()}?.joinToString {text(it)},kind))
        else {
            val a=bounds(day.optJSONObject("before")?.optJSONArray("slots")?.objects().orEmpty())
            val b=bounds(day.optJSONObject("after")?.optJSONArray("slots")?.objects().orEmpty())
            if(a.size==1&&b.size==1)listOf(ChangeTimes(text(a.single()),text(b.single()),kind))
            else listOf(ChangeTimes(null,if(kind=="removed")"Скасовано" else "Графік змінено",kind))
        }
    }
}

fun datedAnalytics(data: JSONObject?,count: Int,reference: String=today()): List<JSONObject> {
    val indexed=data?.optJSONArray("days")?.objects().orEmpty().associateBy {it.optString("date_local")}
    return (count-1 downTo 0).map {n->val date=LocalDate.parse(reference).minusDays(n.toLong())
        indexed[date.toString()]?:JSONObject().put("date_local",date.toString()).put("start",date.atStartOfDay(Kyiv).toInstant().toString()).put("end",date.plusDays(1).atStartOfDay(Kyiv).toInstant().toString())
    }
}
fun dailyScale(days: List<JSONObject>): Double=days.maxOfOrNull {d->
    val date=LocalDate.parse(d.getString("date_local"));(date.plusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()-date.atStartOfDay(Kyiv).toInstant().toEpochMilli())/60000.0
}?:1440.0
fun durationFraction(value: Double?,scale: Double): Float?=value?.takeIf {it.isFinite()&&it>=0&&scale>0}?.let {(it/scale).toFloat().coerceIn(0f,1f)}

data class IntervalGraphic(val actual: List<ChartInterval>,val plan: List<ChartInterval>,val from: Long,val to: Long,val matched: JSONObject?)
fun planIntervalState(day: JSONObject,item: JSONObject): String = if(day.optString("day_status",day.optString("schedule_state")) !in listOf("ScheduleApplies","NoOutages"))"UNKNOWN" else item.optString("state","POWER_OFF")
fun intervalGraphic(day: JSONObject,item: JSONObject,planned: Boolean,now: Long): IntervalGraphic {
    val view=graphicDay(day)
    val a=timestamp(item.optString(if(planned)"start_utc" else "start"))!!
    val b=timestamp(item.optString(if(planned)"end_utc" else "end"))!!
    val state=if(planned)planIntervalState(day,item) else item.optString("state","UNKNOWN")
    val matched=day.optJSONObject("comparison")?.optJSONArray("windows")?.objects()?.firstOrNull {w->val x=timestamp(w.optString("planned_start"));val y=timestamp(w.optString("planned_end"));x!=null&&y!=null&&x<b&&y>a}
    val actual=if(planned)day.optJSONArray("segments")?.objects().orEmpty() else listOf(item)
    val slots=if(planned)if(state=="POWER_ON"||state=="UNKNOWN")emptyList() else listOf(item) else matched?.let {listOf(JSONObject().put("start_utc",it.optString("planned_start")).put("end_utc",it.optString("planned_end")))}?:day.optJSONArray("planned")?.objects().orEmpty()
    val status=when {planned&&state=="UNKNOWN"->"UNKNOWN";planned&&state=="POWER_ON"->"NoOutages";planned||matched!=null->"ScheduleApplies";else->day.optString("day_status",day.optString("schedule_state"))}
    val plan=chartIntervals(JSONObject(view.toString()).put("day_status",status),slots,true)
    val measured=chartIntervals(view,actual,false).flatMap {p->when {
        p.state=="UNKNOWN"->listOf(p)
        p.start>=now->listOf(p.copy(state="UNKNOWN"))
        p.end>now->listOf(p.copy(end=now),p.copy(start=now,state="UNKNOWN"))
        else->listOf(p)
    }}
    return IntervalGraphic(measured,plan,minOf(a,timestamp(matched?.optString("planned_start"))?:a),maxOf(b,timestamp(matched?.optString("planned_end"))?:b).coerceAtLeast(a+1),matched)
}

fun relativeReminderTitle(r: CachedReminder,now: Long): String {
    val restoring=r.kind!="hour-start";val boundary=if(restoring)r.end else r.start
    val n=ceil((boundary-now).coerceAtLeast(0)/60000.0).toLong()
    val time=if(n>0&&n%60==0L)"${n/60} год" else if(n<60)"$n хв" else "${n/60} год ${n%60} хв"
    return (if(restoring)"🟢 Увімкнуть" else "🔴 Вимкнуть")+" через $time"
}
