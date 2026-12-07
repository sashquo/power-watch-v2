package com.example.powerwatchviewer

import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.abs

fun planIsFresh(schedule: JSONObject?,now: Long): Boolean=runCatching {schedule?.optString("state")=="FRESH"&&now-Instant.parse(schedule.getString("fetched_at")).toEpochMilli() in 0 until 30*60000}.getOrDefault(false)
@Composable fun StatusSymbol(state: String,size: Int=22) {
    EnergySymbol(state,size.dp,powerLabel(state))
}
@Composable fun SectionTitle(title: String,action: String?=null,onClick: ()->Unit={}) {
    Row(Modifier.fillMaxWidth().padding(top=12.dp),verticalAlignment=Alignment.CenterVertically){Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold);if(action!=null)TextButton(onClick=onClick){Text(action)}}
}
@Composable fun ExperienceToday(s: ViewerState,model: ViewerModel?,onChanges: ()->Unit,onDay: ()->Unit) {DaylightDashboard(s,model,onChanges,onDay)}
@Composable fun DayStory(day: JSONObject,compact: Boolean=false,allowPlan: Boolean=true,currentState: String?=null) {DailyFlow(day,compact=compact,allowPlan=allowPlan)}
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun SourcesSheet(s: ViewerState,onClose: ()->Unit) {
    val d=s.status?.optJSONArray("devices")?.objects()?.find {it.optString("device_id")==s.deviceId}
    ModalBottomSheet(onDismissRequest=onClose,containerColor=SurfaceColor){Column(Modifier.fillMaxWidth().padding(22.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
        Text("Джерела",style=MaterialTheme.typography.headlineSmall)
        Text("Sensor · фактичний стан",style=MaterialTheme.typography.titleMedium)
        Metric("Останній апдейт",friendlyTime(d?.optString("last_observed_at")?:""))
        Text("ДТЕК / YASNO · план",style=MaterialTheme.typography.titleMedium)
        Metric("Черга",s.group)
        Metric("Джерело",s.schedule?.optJSONArray("days")?.objects()?.firstOrNull()?.optString("source")?.takeIf {it.isNotBlank()}?:"—")
        Metric("Перевірка джерела",friendlyTime(s.schedule?.optString("fetched_at")?:""))
        Text(if(planIsFresh(s.schedule,System.currentTimeMillis()))"Графік перевірено" else "Лише збережений графік",color=Muted)
        Text("Sensor підтверджує факт. Графік показує очікувані години.",style=MaterialTheme.typography.bodySmall,color=Muted)
        TextButton(onClick=onClose,modifier=Modifier.fillMaxWidth()){Text("Зрозуміло")}
    }}
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun DayScreen(s: ViewerState,model: ViewerModel?) {
    var calendar by remember {mutableStateOf(false)};var compare by rememberSaveable {mutableStateOf(true)};var details by remember {mutableStateOf(false)}
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        IconButton(onClick={model?.selectDate(LocalDate.parse(s.selectedDate).minusDays(1).toString())}){Icon(Icons.Default.ChevronLeft,"Попередній день")}
        TextButton(onClick={calendar=true},modifier=Modifier.weight(1f)){Icon(Icons.Default.CalendarToday,null,Modifier.size(16.dp));Spacer(Modifier.width(8.dp));Text(dayLabel(s.selectedDate),style=MaterialTheme.typography.titleMedium)}
        IconButton(onClick={model?.selectDate(LocalDate.parse(s.selectedDate).plusDays(1).toString())}){Icon(Icons.Default.ChevronRight,"Наступний день")}
    }
    if(calendar){val picker=rememberDatePickerState(initialSelectedDateMillis=LocalDate.parse(s.selectedDate).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli());DatePickerDialog(onDismissRequest={calendar=false},confirmButton={TextButton(onClick={picker.selectedDateMillis?.let {model?.selectDate(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString())};calendar=false}){Text("Обрати")}},dismissButton={TextButton(onClick={calendar=false}){Text("Назад")}}){DatePicker(picker)}}
    val day=dayWithSchedule(s.timeline,s.schedule,s.selectedDate,liveClock())
    if(day==null)Text("Завантажую день…",color=Muted) else {
        if(s.selectedDate<=today())CompactDayTotals(day)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){FilterChip(!compare,onClick={compare=false},label={Text("Перебіг дня")});FilterChip(compare,onClick={compare=true},label={Text("План і факт")})}
        if(compare){Timeline(day);ComparisonBalance(day)}else DailyFlow(day,s.status?.optJSONArray("devices")?.objects()?.find {it.optString("device_id")==s.deviceId})
    }
    var archive by rememberSaveable(s.selectedDate,s.group){mutableStateOf(false)}
    if(s.selectedDate<today()&&day?.optString("day_status") !in listOf("ScheduleApplies","NoOutages")) {
        TextButton(onClick={archive=true}){Text("Архівний план")}
    }
    if(archive)ScheduleArchiveSheet(s,model,s.selectedDate){archive=false}
    OutlinedButton(onClick={details=true},modifier=Modifier.fillMaxWidth()){Text("Дані та журнал")}
    if(details)AnalyticsDetails(s,model){details=false}
}
@Composable fun CompactDayTotals(day: JSONObject) {
    Panel {
        Text("Фактично",style=MaterialTheme.typography.labelLarge,color=Muted)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(20.dp)) {
            Column(Modifier.weight(1f)){Text("Без світла",style=MaterialTheme.typography.bodySmall,color=Muted);Text(minutes(day.nullableNumber("actual_outage_minutes")),style=MaterialTheme.typography.headlineSmall,color=PowerOff)}
            Column(Modifier.weight(1f)){Text("Зі світлом",style=MaterialTheme.typography.bodySmall,color=Muted);Text(minutes(day.nullableNumber("actual_on_minutes")),style=MaterialTheme.typography.headlineSmall,color=PowerOn)}
        }
        Text("Без даних · ${minutes(day.nullableNumber("unknown_minutes"))}",style=MaterialTheme.typography.labelSmall,color=Muted)
    }
}
@Composable fun ExperienceAnalytics(s: ViewerState,model: ViewerModel?,onDay: (String)->Unit) {DaylightAnalytics(s,model,onDay)}
@Composable fun LabeledWeekBars(days: List<JSONObject>,onDay: (String)->Unit) {PairedWeekBars(days,onDay)}
