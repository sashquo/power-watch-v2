package com.example.powerwatchviewer

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

@Composable fun CockpitToday(s: ViewerState,model: ViewerModel?,onChanges: ()->Unit,onForecast: ()->Unit) {ExperienceToday(s,model,onChanges,onForecast)}

@Composable fun SettingsRow(icon: ImageVector,title: String,subtitle: String,onClick: ()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick=onClick).heightIn(min=64.dp).padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Icon(icon,null,tint=Blue);Column(Modifier.weight(1f)){Text(title,style=MaterialTheme.typography.titleSmall);Text(subtitle,style=MaterialTheme.typography.bodySmall,color=Muted)};Icon(Icons.Default.ChevronRight,title,tint=Muted)
    }
}
@Composable fun CockpitSettings(s: ViewerState,dark: Boolean,onTheme: ()->Unit,onOpen: (String)->Unit) {
    Panel {
        SettingsRow(if(dark)Icons.Default.LightMode else Icons.Default.DarkMode,
            if(dark)"Світла тема" else "Темна тема", "Оформлення Viewer", onTheme)
        HorizontalDivider(color=Hairline)
        SettingsRow(Icons.Default.History,"Історія","Статистика й зміни графіка"){onOpen("history")}
        HorizontalDivider(color=Hairline)
        SettingsRow(Icons.Default.Notifications,"Сповіщення",s.pushStatus){onOpen("alerts")}
        HorizontalDivider(color=Muted.copy(alpha=.12f))
        SettingsRow(Icons.Default.LocationOn,"Адреса та черга","${s.location} · ${s.group}"){onOpen("address")}
        HorizontalDivider(color=Muted.copy(alpha=.12f))
        SettingsRow(Icons.Default.Sensors,"Sensor і синхронізація","Стан, батарея та джерело графіка"){onOpen("sensor")}
        HorizontalDivider(color=Muted.copy(alpha=.12f))
        SettingsRow(Icons.Default.Lock,"Приватність і сесія","Доступ та очищення кешу"){onOpen("privacy")}
    }
    Text("Power Watch · ${BuildConfig.VERSION_NAME}",style=MaterialTheme.typography.labelSmall,color=Muted)
}
@Composable fun SensorDetails(s: ViewerState,model: ViewerModel?) {
    val context=LocalContext.current;val device=s.status?.optJSONArray("devices")?.objects()?.find {it.optString("device_id")==s.deviceId}
    Panel {
        Text(powerLabel(effectiveState(device)),style=MaterialTheme.typography.titleLarge,color=powerColor(effectiveState(device)))
        Metric("Sensor",s.deviceId.ifBlank {"Ще немає"})
        Metric("Останній апдейт",friendlyTime(device?.optString("last_observed_at")?:""))
        Metric("Остання зміна",friendlyTime(device?.optString("last_transition_at")?:""))
        Metric("Батарея",if(device==null||device.isNull("battery_percent"))"—" else "${device.optInt("battery_percent")}%")
        Metric("Синхронізація",s.syncedAt?.let(::friendlyTime)?:"—")
    }
    Panel {
        Text("Джерело графіка",style=MaterialTheme.typography.titleMedium)
        Text(s.schedule?.optString("provider")?:"ДТЕК Київські електромережі",color=Muted)
        Metric("Перевірено",friendlyTime(s.schedule?.optString("fetched_at")?:""))
        Metric("Оновлення джерела",friendlyTime(s.schedule?.optString("source_updated_at")?:""))
        Metric("API","v1")
        TextButton(onClick={context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,model?.repository?.diagnostic()?:""),"Діагностика Power Watch"))}){Text("Поділитися діагностикою")}
    }
}
@Composable fun PrivacyDetails(s: ViewerState,model: ViewerModel?) {
    Panel {Text("Твої дані",style=MaterialTheme.typography.titleLarge);Text("Адреса й ключ захищені на телефоні. Діагностика їх не містить.",color=Muted);s.sessionExpires?.let {Metric("Сесія до",friendlyTime(it))};OutlinedButton(onClick={model?.disconnect()}){Text("Вийти й очистити кеш")}}
}

@Composable fun CockpitAnalytics(s: ViewerState,model: ViewerModel?) {ExperienceAnalytics(s,model){model?.selectDate(it)}}
@Composable fun WeekBars(days: List<JSONObject>,onSelect: (String)->Unit) {
    val peak=days.maxOfOrNull {it.nullableNumber("actual_outage_minutes")?:0.0}?.coerceAtLeast(60.0)?:60.0
    Row(Modifier.fillMaxWidth().height(104.dp),horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.Bottom){days.forEach {d->
        val value=d.nullableNumber("actual_outage_minutes");Column(Modifier.weight(1f).fillMaxHeight().clickable {onSelect(d.getString("date_local"))}.semantics {contentDescription="${dayLabel(d.optString("date_local"))}: ${if(value==null)"Без даних" else minutes(value)}"},verticalArrangement=Arrangement.Bottom,horizontalAlignment=Alignment.CenterHorizontally){
            Box(Modifier.fillMaxWidth(.75f).height(if(value==null)72.dp else (4+68*(value/peak).toFloat()).dp).background(if(value==null)NoData.copy(alpha=.25f) else if(value==0.0)PowerOn else PowerOff,RoundedCornerShape(topStart=3.dp,topEnd=3.dp)))
            if(days.size<=7)Text(d.optString("date_local").takeLast(2),style=MaterialTheme.typography.labelSmall,color=Muted)
        }
    }}
}
@Composable fun DailyHistoryRow(day: JSONObject,selected: Boolean,onSelect: ()->Unit) {
    Column(Modifier.fillMaxWidth().background(if(selected)Blue.copy(alpha=.08f) else Color.Transparent,RoundedCornerShape(8.dp)).clickable(onClick=onSelect).padding(10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(dayLabel(day.optString("date_local")),style=MaterialTheme.typography.titleSmall);Text(day.nullableNumber("actual_outage_minutes")?.let {minutes(it)}?:"Без даних",style=MaterialTheme.typography.titleSmall,color=PowerOff)}
        Text("Зі світлом "+minutes(day.nullableNumber("actual_on_minutes"))+" · Без даних "+minutes(day.nullableNumber("unknown_minutes")),style=MaterialTheme.typography.labelSmall,color=Muted)
        Text("Проміжків без світла: "+(if((day.nullableNumber("observed_minutes")?:0.0)>0)day.optInt("outage_count").toString() else "—")+" · Найдовший "+minutes(day.nullableNumber("longest_outage_minutes")?.takeIf {(day.nullableNumber("observed_minutes")?:0.0)>0}),style=MaterialTheme.typography.labelSmall,color=Muted)
        HorizontalDivider(color=Muted.copy(alpha=.12f))
    }
}
@Composable fun ActualDaySummary(day: JSONObject) {
    Panel {
        Text("Фактично · "+dayLabel(day.optString("date_local")),style=MaterialTheme.typography.titleMedium)
        Metric("Без світла",minutes(day.nullableNumber("actual_outage_minutes")),PowerOff)
        Metric("Зі світлом",minutes(day.nullableNumber("actual_on_minutes")),PowerOn)
        Metric("Без даних",minutes(day.nullableNumber("unknown_minutes")))
        Metric("Найдовший проміжок",minutes(day.nullableNumber("longest_outage_minutes")))
        Text("Тільки виміряний час Sensor",style=MaterialTheme.typography.labelSmall,color=Muted)
    }
}
@Composable fun ComparisonBalance(data: JSONObject) {
    val c=data.optJSONObject("comparison")?:JSONObject()
    Panel {Text("Збіг із планом",style=MaterialTheme.typography.titleMedium)
        Metric("Збіглося з планом",minutes(dayNumbers(data).within))
        listOf("Поза планом" to (c.nullableNumber("outside_minutes")?:dayNumbers(data).outside),"Світло під час плану" to c.nullableNumber("powered_during_plan_minutes")).forEachIndexed {i,(label,value)->Metric(label,minutes(value),if(i==0)PowerOff else PowerOn)}
        Text("Лише виміряний час. Без даних — окремо.",color=Muted,style=MaterialTheme.typography.labelSmall)
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun AnalyticsDetails(s: ViewerState,model: ViewerModel?,onClose: ()->Unit) {
    ModalBottomSheet(onDismissRequest=onClose,containerColor=SurfaceColor){Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
        Text("Деталі · ${dayLabel(s.selectedDate)}",style=MaterialTheme.typography.titleLarge)
        s.analytics?.optJSONObject("totals")?.let {t->Panel {Text("За ${s.days} днів",style=MaterialTheme.typography.titleMedium);Metric("Проміжків без світла",t.optInt("outage_count").toString());Metric("Найдовший запис",minutes(t.nullableNumber("longest_outage_minutes")));Metric("Час із даними",minutes(t.nullableNumber("observed_minutes")));Metric("Час без даних",minutes(t.nullableNumber("unknown_minutes")))}}
        DayStatsContent(s.timeline);PlanComparison(s.timeline)
        ObservationJournal(s.events.filter {it.optString("device_id")==s.deviceId})
        if(s.cursor!=null)TextButton(onClick={model?.moreEvents()}){Text("Раніші апдейти")}
        s.stability?.let {StabilityCard(it)}
        if(s.revisions.isNotEmpty()){Text("Архів версій",style=MaterialTheme.typography.titleMedium);s.revisions.forEach {Text("${friendlyTime(it.optString("fetched_at"))} · ${it.optString("source")}",style=MaterialTheme.typography.bodySmall,color=Muted)};if(s.revisionCursor!=null)TextButton(onClick={model?.moreRevisions()}){Text("Раніші версії")}}
        TextButton(onClick=onClose,modifier=Modifier.fillMaxWidth()){Text("Зрозуміло")}
    }}
}
