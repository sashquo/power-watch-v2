package com.example.powerwatchviewer

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.abs

fun validChangePeriod(from: String,to: String): Boolean=runCatching {val a=LocalDate.parse(from);val b=LocalDate.parse(to);!b.isBefore(a)&&java.time.temporal.ChronoUnit.DAYS.between(a,b)<366}.getOrDefault(false)
fun changeSubstantive(change: JSONObject,threshold: Int): Boolean = change.optJSONArray("days")?.objects()?.any {d->d.optJSONArray("changes")?.objects()?.any {c->c.optString("type")!="shift"||listOf("start_delta_minutes","end_delta_minutes","duration_delta_minutes").any {abs(c.nullableNumber(it)?:0.0)>=threshold}}==true}==true
fun changesInRange(changes: List<JSONObject>,from: String,to: String)=changes.filter {runCatching {val d=Instant.parse(it.getString("detected_at")).atZone(Kyiv).toLocalDate().toString();d>=from&&d<=to}.getOrDefault(false)}
fun changeTitle(change: JSONObject): String {
    val types=change.optJSONArray("days")?.objects()?.flatMap {it.optJSONArray("changes")?.objects()?:emptyList()}?.map {it.optString("type")}.orEmpty()
    return when {types.size>1->"${types.size} зміни в одному оновленні";types.firstOrNull()=="added"->"Додали відключення";types.firstOrNull()=="removed"->"Скасували відключення";types.firstOrNull()=="published"->"Опублікували план";types.firstOrNull()=="status"->"Змінився режим графіка";types.firstOrNull() in listOf("split","merged","restructured")->"Перебудували відключення";else->"Пересунули відключення"}
}
@Composable fun LatestChangeIndicator(s: ViewerState,onOpen: ()->Unit) {s.changes.firstOrNull {changeSubstantive(it,s.scheduleThreshold)}?.let {ChangeEntry(it,onOpen)}}
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun ChangesPage(s: ViewerState,model: ViewerModel?) {
    var from by rememberSaveable(s.changesFrom){mutableStateOf(s.changesFrom)};var to by rememberSaveable(s.changesTo){mutableStateOf(s.changesTo)}
    var period by rememberSaveable {mutableStateOf(false)};var minor by rememberSaveable {mutableStateOf(false)};var selected by remember {mutableStateOf<JSONObject?>(null)};var visible by rememberSaveable(from,to){mutableIntStateOf(20)}
    var archive by rememberSaveable(s.group){mutableStateOf(false)}
    fun select(a: String,b: String){from=a;to=b;model?.changePeriod(a,b)}
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        CompactFilter(from==today()&&to==today(),"Сьогодні"){select(today(),today())}
        CompactFilter(from==LocalDate.parse(today()).minusDays(6).toString()&&to==today(),"7 днів"){select(LocalDate.parse(today()).minusDays(6).toString(),today())}
        CompactFilter(period,"Період"){period=true}
    }
    if(period){val picker=rememberDateRangePickerState(initialSelectedStartDateMillis=LocalDate.parse(from).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),initialSelectedEndDateMillis=LocalDate.parse(to).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        val a=picker.selectedStartDateMillis?.let {Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString()};val b=picker.selectedEndDateMillis?.let {Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString()}
        DatePickerDialog(onDismissRequest={period=false},confirmButton={TextButton(onClick={if(a!=null&&b!=null){select(a,b);period=false}},enabled=a!=null&&b!=null&&validChangePeriod(a,b)){Text("Обрати")}},dismissButton={TextButton(onClick={period=false}){Text("Назад")}}){DateRangePicker(state=picker,modifier=Modifier.heightIn(max=480.dp),title={Text("До 366 днів",Modifier.padding(20.dp))})}
    }
    if(s.changesLoading)LinearProgressIndicator(Modifier.fillMaxWidth())
    TextButton(onClick={archive=true}) {
        Icon(Icons.Default.History,null,Modifier.size(18.dp))
        Spacer(Modifier.width(7.dp))
        Text("Архів графіка")
    }
    s.changesError?.let {Text(it,color=Muted,style=MaterialTheme.typography.bodySmall)}
    val all=changesInRange(s.changes.filter {matchesViewerGroup(it,s.group)},from,to);val main=all.filter {changeSubstantive(it,s.scheduleThreshold)};val small=all.filterNot {changeSubstantive(it,s.scheduleThreshold)}
    if(all.isEmpty()&&!s.changesLoading)Panel {Icon(Icons.Default.ManageHistory,null,tint=Blue);Text(if(s.offline)"За цей період ще немає збережених змін" else "За цей період змін не знайшов",style=MaterialTheme.typography.titleMedium)}
    changeDateGroups(main.take(visible)).forEach {group->
        Column(Modifier.fillMaxWidth().padding(top=8.dp),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth().padding(bottom=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                SmallHeading(dayLabel(group.date),Modifier.weight(1f))
                Text("${group.changes.size} оновл.",style=MaterialTheme.typography.labelSmall,color=Muted)
                if(s.changesCursor==null&&!s.historyIndexPending)group.delta?.let {delta->Text(signedMinutes(delta),style=MaterialTheme.typography.labelMedium,fontWeight=FontWeight.SemiBold,color=if(delta>0)PowerOff else if(delta<0)PowerOn else Muted)}
            }
            group.changes.forEach {change->ChangeCard(change){selected=change}}
        }
    }
    if(main.size>visible)TextButton(onClick={visible+=20},modifier=Modifier.fillMaxWidth()){Text("Показати більше",color=Muted)}
    if(small.isNotEmpty()){TextButton(onClick={minor=!minor}){Icon(if(minor)Icons.Default.ExpandLess else Icons.Default.ExpandMore,null);Text("Незначні зміни · ${small.size}")};if(minor)small.forEach {ChangeCard(it){selected=it}}}
    if(s.historyIndexPending)Text("Довантажую старі версії. Онови історію ще раз.",style=MaterialTheme.typography.bodySmall,color=Muted)
    if(s.changesCursor!=null)OutlinedButton(onClick={visible+=20;model?.refreshChanges(true)},enabled=!s.changesLoading&&!s.offline,modifier=Modifier.fillMaxWidth()){Text("Раніші зміни")}


    val detail=(s.changeDetail?:selected)?.takeIf {matchesViewerGroup(it,s.group)}
    detail?.let {ChangeDetail(it){selected=null;model?.closeChange()}}
    if(archive)ScheduleArchiveSheet(s,model){archive=false}
}
@Composable private fun ChangeCard(change: JSONObject,onOpen: ()->Unit) {ChangeEntry(change,onOpen)}
@Composable private fun ChangeDetail(change: JSONObject,onClose: ()->Unit) {ChangeGraphicSheet(change,onClose)}
@Composable fun ChangeThreshold(value: Int,enabled: Boolean,onChange: (Int)->Unit) {
    var current by remember(value){mutableFloatStateOf(value.toFloat())}
    ExpandablePanel("Поріг зміни · $value хв") {
        Slider(value=current,onValueChange={current=it},onValueChangeFinished={onChange((current/5).toInt()*5)},valueRange=0f..180f,steps=35,enabled=enabled)
        Text("Зсув від ${current.toInt()} хв. Додані й скасовані відключення повідомлю завжди.",style=MaterialTheme.typography.bodySmall,color=Muted)
    }
}
@Composable fun StabilityCard(data: JSONObject) {
    Panel {
        Text("Як смикають твій графік",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){SmallNumber("Версій · 24 год",data.optJSONObject("revisions")?.optInt("last_24h")?.toString()?:"—",Modifier.weight(1f));SmallNumber("Суттєвих · 7 днів",data.optJSONObject("meaningful")?.optInt("last_7d")?.toString()?:"—",Modifier.weight(1f))}
        val trend=data.optJSONArray("trend")?.objects().orEmpty();var selected by remember {mutableIntStateOf(-1)}
        Text("Останні 7 днів · за збереженими версіями",style=MaterialTheme.typography.labelSmall,color=Muted)
        val deltas=trend.mapNotNull {it.nullableNumber("delta_minutes")};if(deltas.isNotEmpty()){val sum=deltas.sum();Text("Сумарна зміна плану · ${if(sum>0)"+" else if(sum<0)"−" else ""}${minutes(abs(sum))}",style=MaterialTheme.typography.bodySmall,color=if(sum>0)Amber else Blue)}
        Text("Зміна планових хвилин без світла",style=MaterialTheme.typography.labelMedium,color=Muted)
        val chartMuted = Muted
        val chartOutage = PowerOff
        val chartAccent = Blue
        Canvas(Modifier.fillMaxWidth().height(90.dp).pointerInput(trend){detectTapGestures {p->if(trend.isNotEmpty())selected=(p.x/size.width*trend.size).toInt().coerceIn(0,trend.lastIndex)}}.semantics{contentDescription="Динаміка локального графіка"}) {
            if(trend.isNotEmpty()){val peak=trend.maxOf {abs(it.nullableNumber("delta_minutes")?:0.0)}.coerceAtLeast(1.0);val cell=size.width/trend.size;val base=size.height/2;drawLine(chartMuted.copy(alpha=.3f),Offset(0f,base),Offset(size.width,base),1.dp.toPx());trend.forEachIndexed {i,d->val n=d.nullableNumber("delta_minutes");if(n==null)drawCircle(chartMuted.copy(alpha=.4f),2.dp.toPx(),Offset(cell*(i+.5f),base)) else {val h=(abs(n)/peak*(base-4.dp.toPx())).toFloat().coerceAtLeast(1.dp.toPx());drawRect(if(n>0)chartOutage else chartAccent,Offset(i*cell+cell*.2f,if(n>0)base-h else base),Size(cell*.6f,h))}}}
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceAround){trend.forEach {Text(it.optString("date_local").takeLast(2),style=MaterialTheme.typography.labelSmall,color=Muted)}}
        trend.getOrNull(selected)?.let {d->Text("${dayLabel(d.getString("date_local"))}: ${d.nullableNumber("delta_minutes")?.let {"${if(it>0)"+" else ""}${it.toInt()} хв"}?:"немає порівнюваної зміни"} · оновлень ${d.optInt("updates")}",style=MaterialTheme.typography.bodySmall,color=Muted)}
        data.optJSONObject("comparison")?.let {c->HorizontalDivider(color=Muted.copy(alpha=.15f));Text("Збіг із фактом",style=MaterialTheme.typography.titleSmall);Text(if(c.optInt("comparable_outages")==0)"Ще немає повністю виміряних відключень для звірки" else "Розійшлися ${c.optInt("deviating_outages")} із ${c.optInt("comparable_outages")} відключень",color=Blue);Text("Розбіг від хвилини · лише підтверджені межі",style=MaterialTheme.typography.labelSmall,color=Muted);Metric("Без світла поза планом",minutes(c.nullableNumber("off_outside_plan_minutes")));Text("Без даних · ${minutes(c.nullableNumber("unknown_minutes"))}",style=MaterialTheme.typography.labelSmall,color=Muted)}
        Text("Це локальний графік, не оцінка енергосистеми.",style=MaterialTheme.typography.labelSmall,color=Muted)
    }
    ExpandablePanel("Усі показники графіка") {
        for(key in listOf("last_24h","last_7d")){val label=if(key=="last_24h")"24 години" else "7 днів";Metric("Версій · $label",(data.optJSONObject("revisions")?.optInt(key)?:0).toString());Metric("Суттєвих змін · $label",(data.optJSONObject("meaningful")?.optInt(key)?:0).toString());Metric("Перевірок джерела · $label",(data.optJSONObject("checks")?.optInt(key)?:0).toString())}
        data.optJSONObject("checks")?.optString("tracking_started_at")?.takeIf {it.isNotBlank()&&it!="null"}?.let {Text("Перевірки рахую з ${friendlyTime(it)}",style=MaterialTheme.typography.labelSmall,color=Muted)}
        Text("Зміни — за збереженими версіями. Звірка факту — з останнім збереженим планом дня.",style=MaterialTheme.typography.bodySmall,color=Muted)
        if(data.optString("comparison_unavailable_reason")=="unverified_sensor_schedule_mapping")Text("Для цієї черги немає підтвердженої звірки з датчиком.",style=MaterialTheme.typography.bodySmall,color=Muted)
    }
}
@Composable private fun SmallNumber(label: String,value: String,modifier: Modifier=Modifier){Column(modifier,verticalArrangement=Arrangement.spacedBy(5.dp)){Text(label,style=MaterialTheme.typography.labelSmall,color=Muted);Text(value,style=MaterialTheme.typography.headlineSmall,color=Blue)}}
@Composable fun EnergyPage(s: ViewerState) {
    val context=LocalContext.current;val data=s.energy
    if(s.energyLoading)LinearProgressIndicator(Modifier.fillMaxWidth())
    s.energyError?.let {Text(it,style=MaterialTheme.typography.bodySmall,color=Muted)}
    val metrics=data?.optJSONArray("metrics")?.objects().orEmpty()
    Panel {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){Icon(Icons.Default.Public,null,tint=Blue);Text("Україна",style=MaterialTheme.typography.titleLarge)}
        if(metrics.none {it.optString("state")=="FRESH"&&it.nullableNumber("value")!=null})Text("Немає актуальних даних",style=MaterialTheme.typography.titleMedium,color=Muted)
        listOf(listOf("load" to "Споживання","generation" to "Генерація"),listOf("imports" to "Імпорт","exports" to "Експорт")).forEach {row->Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){row.forEach {(key,label)->val m=metrics.find{it.optString("key")==key};SmallNumber(label,m?.nullableNumber("value")?.takeIf {m.optString("state")=="FRESH"}?.let {"${it.toInt()} МВт"}?:"—",Modifier.weight(1f))}}}
        Text(if(metrics.any {it.optString("state")=="FRESH"&&it.nullableNumber("value")!=null})"Джерело числових показників · ENTSO-E" else "Числові показники ще не під’єднані",style=MaterialTheme.typography.labelSmall,color=Muted)
    }
    val source=data?.optJSONArray("sources")?.objects()?.find {it.optString("id")=="ukrenergo"}
    Text("Повідомлення Укренерго",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
    source?.optString("checked_at")?.takeIf{it.isNotBlank()&&it!="null"}?.let {Text("${if(source.optString("state")=="STALE")"Збережено" else "Перевірено"} ${friendlyTime(it)}",style=MaterialTheme.typography.labelSmall,color=Muted)}
    var otherNews by rememberSaveable {mutableStateOf(false)}
    val allNews=data?.optJSONArray("news")?.objects().orEmpty();val mainNews=allNews.filter{it.optString("topic")=="system_notice"};val other=allNews.filterNot{it.optString("topic")=="system_notice"};val news=mainNews+if(otherNews)other else emptyList()
    if(news.isEmpty())Panel{Text("Немає актуальних даних",color=Muted);TextButton(onClick={context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://ua.energy/novyny/")))}){Text("Відкрити Укренерго");Icon(Icons.Default.OpenInNew,null,Modifier.size(16.dp))}}
    news.forEach {n->val url=n.optString("url");val safe=runCatching {val u=Uri.parse(url);u.scheme=="https"&&u.host=="ua.energy"}.getOrDefault(false)
        Surface(color=SurfaceColor,shape=MaterialTheme.shapes.large,modifier=Modifier.fillMaxWidth().clickable(enabled=safe){runCatching {context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}}){Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){Text(n.optString("title"),style=MaterialTheme.typography.bodyMedium);Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Укренерго · ${n.optString("published_date")}",style=MaterialTheme.typography.labelSmall,color=Muted);Icon(Icons.Default.OpenInNew,null,tint=Blue,modifier=Modifier.size(15.dp))}}}
    }
    if(other.isNotEmpty())TextButton(onClick={otherNews=!otherNews}){Icon(if(otherNews)Icons.Default.ExpandLess else Icons.Default.ExpandMore,null);Text("Інші публікації · ${other.size}")}
    ExpandablePanel("Джерела даних") {data?.optJSONArray("sources")?.objects()?.forEach {source->Metric(source.optString("name"),when(source.optString("state")){"FRESH"->"Перевірено";"STALE"->"Збережені дані";"NOT_CONFIGURED"->"Ще не під’єднане";else->"Немає даних"})};Text("Публікації не є вимірюваннями споживання чи генерації.",style=MaterialTheme.typography.bodySmall,color=Muted)}
}
