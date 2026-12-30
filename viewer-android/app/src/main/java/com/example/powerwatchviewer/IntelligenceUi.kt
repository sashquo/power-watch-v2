package com.example.powerwatchviewer

import androidx.compose.material3.*
import androidx.compose.runtime.*
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs

fun validChangePeriod(from: String,to: String): Boolean=runCatching {val a=LocalDate.parse(from);val b=LocalDate.parse(to);!b.isBefore(a)&&java.time.temporal.ChronoUnit.DAYS.between(a,b)<366}.getOrDefault(false)
fun changeSubstantive(change: JSONObject,threshold: Int): Boolean = change.optJSONArray("days")?.objects()?.any {d->d.optJSONArray("changes")?.objects()?.any {c->c.optString("type")!="shift"||listOf("start_delta_minutes","end_delta_minutes","duration_delta_minutes").any {abs(c.nullableNumber(it)?:0.0)>=threshold}}==true}==true
fun changesInRange(changes: List<JSONObject>,from: String,to: String)=changes.filter {runCatching {val d=Instant.parse(it.getString("detected_at")).atZone(Kyiv).toLocalDate().toString();d>=from&&d<=to}.getOrDefault(false)}
fun changeTitle(change: JSONObject): String {
    val types=change.optJSONArray("days")?.objects()?.flatMap {it.optJSONArray("changes")?.objects()?:emptyList()}?.map {it.optString("type")}.orEmpty()
    return when {types.size>1->"${types.size} зміни в одному оновленні";types.firstOrNull()=="added"->"Додали відключення";types.firstOrNull()=="removed"->"Скасували відключення";types.firstOrNull()=="published"->"Опублікували план";types.firstOrNull()=="status"->"Змінився режим графіка";types.firstOrNull() in listOf("split","merged","restructured")->"Перебудували відключення";else->"Пересунули відключення"}
}
@Composable fun ChangeThreshold(value: Int,enabled: Boolean,onChange: (Int)->Unit) {
    var current by remember(value){mutableFloatStateOf(value.toFloat())}
    ExpandablePanel("Поріг зміни · $value хв") {
        Slider(value=current,onValueChange={current=it},onValueChangeFinished={onChange((current/5).toInt()*5)},valueRange=0f..180f,steps=35,enabled=enabled)
        Text("Зсув від ${current.toInt()} хв. Додані й скасовані відключення повідомлю завжди.",style=MaterialTheme.typography.bodySmall,color=Muted)
    }
}
