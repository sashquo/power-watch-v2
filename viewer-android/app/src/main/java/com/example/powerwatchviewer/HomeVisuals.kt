package com.example.powerwatchviewer

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant

data class DayNumbers(val on: Double?,val off: Double?,val within: Double?,val outside: Double?,val unknown: Double)
fun dayNumbers(data: JSONObject): DayNumbers {
    val off=data.nullableNumber("actual_outage_minutes")
    val observed=data.nullableNumber("observed_minutes")
    val on=data.nullableNumber("actual_on_minutes")?:if(off!=null&&observed!=null&&observed>0)(observed-off).coerceAtLeast(0.0) else null
    return DayNumbers(on,off,data.nullableNumber("planned_overlap_minutes"),data.nullableNumber("unplanned_observed_minutes"),data.nullableNumber("unknown_minutes")?:0.0)
}
@Composable fun SyncStrip(s: ViewerState,onRetry: ()->Unit) {
    var details by remember {mutableStateOf(false)}
    Surface(Modifier.fillMaxWidth(),color=ChartSurface,shape=RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(start=12.dp,end=4.dp,top=3.dp,bottom=3.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                Icon(Icons.Default.CloudOff,null,tint=Muted,modifier=Modifier.size(19.dp))
                Column(Modifier.weight(1f).clickable {details=!details}) {
                    Text(if(s.error?.startsWith("Код")==true)"Підключення не діє" else "Офлайн · збережені дані",style=MaterialTheme.typography.labelLarge)
                    Text(s.syncedAt?.let {"Оновлено ${friendlyTime(it)}"}?:"Ще не було оновлення",style=MaterialTheme.typography.labelSmall,color=Muted)
                }
                IconButton(onClick=onRetry,enabled=!s.loading){Icon(Icons.Default.Refresh,"Повторити оновлення",tint=Blue)}
            }
            if(details&&s.error!=null)Text(s.error,style=MaterialTheme.typography.bodySmall,color=Muted,modifier=Modifier.padding(bottom=8.dp))
        }
    }
}
@Composable fun NextWindowCard(next: PlanChange?,schedule: JSONObject?,now: Long) {
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.Schedule,null,tint=Blue,modifier=Modifier.size(18.dp))
            Text(if(next?.restoring==true)"Зараз за планом" else "Наступне відключення",Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
            if(next!=null)Text(dayLabel(Instant.ofEpochMilli(next.start?:next.at).atZone(Kyiv).toLocalDate().toString()),color=Muted,style=MaterialTheme.typography.labelSmall)
        }
        if(next==null) {
            val dayStatus=schedule?.optJSONArray("days")?.objects()?.find {it.optString("date_local")==today()}?.optString("status")?:"UNAVAILABLE"
            Text(if(dayStatus=="NoOutages")"Планових відключень немає" else "Час ще не відомий",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
            if(dayStatus!="NoOutages")Text(scheduleLabel(dayStatus),color=Muted,style=MaterialTheme.typography.bodySmall)
        } else {
            val start=next.start?:next.at;val end=next.end?:next.at
            val accent = Blue
            val outage = PowerOff
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                WindowPoint("Відключення",start,Icons.Default.PowerOff,Amber)
                WindowPoint("Повернення",end,Icons.Default.Bolt,Blue,Instant.ofEpochMilli(start).atZone(Kyiv).toLocalDate()!=Instant.ofEpochMilli(end).atZone(Kyiv).toLocalDate())
            }
            Canvas(Modifier.fillMaxWidth().height(15.dp)) {
                val y=size.height/2;val x=5.dp.toPx();val right=size.width-x
                drawLine(accent.copy(alpha=.2f),Offset(x,y),Offset(right,y),3.dp.toPx())
                if(now in start until end)drawLine(outage,Offset(x,y),Offset(x+(right-x)*(now-start).toFloat()/(end-start),y),3.dp.toPx())
                drawCircle(outage,4.dp.toPx(),Offset(x,y));drawCircle(accent,4.dp.toPx(),Offset(right,y))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text("${if(next.restoring)"До повернення" else "Почнеться через"} ${countdown(next.at,now)}",style=MaterialTheme.typography.labelLarge,color=Blue,modifier=Modifier.weight(1f))
                Text(minutes((end-start)/60000.0),style=MaterialTheme.typography.labelMedium,color=Muted)
            }
            if(!next.verified)Text("За збереженим планом",style=MaterialTheme.typography.labelSmall,color=Muted)
        }
    }
}
@Composable private fun WindowPoint(label: String,at: Long,icon: ImageVector,tint: Color,showDate: Boolean=false) {
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement=Arrangement.spacedBy(5.dp),verticalAlignment=Alignment.CenterVertically){Icon(icon,null,tint=tint,modifier=Modifier.size(14.dp));Text(label,style=MaterialTheme.typography.labelSmall,color=Muted)}
        Text(localTime(Instant.ofEpochMilli(at).toString()),style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.SemiBold)
        if(showDate)Text(dayLabel(Instant.ofEpochMilli(at).atZone(Kyiv).toLocalDate().toString()),style=MaterialTheme.typography.labelSmall,color=Muted)
    }
}
@Composable fun DayBalance(data: JSONObject) {
    val n=dayNumbers(data);val total=((n.on?:0.0)+(n.off?:0.0)+n.unknown).coerceAtLeast(1.0)
    val unknown = NoData
    val online = PowerOn
    val outage = PowerOff
    val muted = Muted
    Panel {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text("Баланс дня",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
            data.optString("measured_until").takeIf {it.isNotBlank()}?.let {Text("до ${localTime(it)}",style=MaterialTheme.typography.labelSmall,color=Muted)}
        }
        Canvas(Modifier.fillMaxWidth().height(10.dp)) {
            val on=((n.on?:0.0)/total*size.width).toFloat();val off=((n.off?:0.0)/total*size.width).toFloat()
            drawRect(unknown);drawRect(online,Offset.Zero,Size(on,size.height));drawRect(outage,Offset(on,0f),Size(off,size.height))
            var x=on+off;while(x<size.width){drawLine(muted.copy(alpha=.4f),Offset(x,size.height),Offset((x+6.dp.toPx()).coerceAtMost(size.width),0f),1.dp.toPx());x+=8.dp.toPx()}
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            NumberTile("Зі світлом",n.on,Icons.Default.Bolt,Blue,Modifier.weight(1f))
            NumberTile("Без світла",n.off,Icons.Default.PowerOff,Amber,Modifier.weight(1f))
        }
        HorizontalDivider(color=Muted.copy(alpha=.12f))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            NumberTile("Збіглося з планом",n.within,Icons.Default.EventAvailable,Muted,Modifier.weight(1f))
            NumberTile("Поза планом",n.outside,Icons.Default.EventBusy,Muted,Modifier.weight(1f))
        }
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Default.SensorsOff,null,tint=Muted,modifier=Modifier.size(14.dp));Text("Без даних · ${minutes(n.unknown)}",style=MaterialTheme.typography.labelSmall,color=Muted)
        }
    }
}
@Composable private fun NumberTile(label: String,value: Double?,icon: ImageVector,tint: Color,modifier: Modifier) {
    Column(modifier.padding(vertical=4.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement=Arrangement.spacedBy(5.dp),verticalAlignment=Alignment.CenterVertically){Icon(icon,null,tint=tint,modifier=Modifier.size(16.dp));Text(label,style=MaterialTheme.typography.labelSmall,color=Muted)}
        Text(minutes(value),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold,color=tint)
    }
}
@Composable fun ReminderSettings() {
    val c=LocalContext.current
    var enabled by remember {mutableStateOf(LocalReminders.enabled(c))}
    Panel {
        Row(verticalAlignment=Alignment.CenterVertically){Icon(Icons.Default.NotificationsActive,null,tint=Blue);Column(Modifier.weight(1f).padding(start=10.dp)){Text("Нагадування без інтернету",style=MaterialTheme.typography.titleSmall);Text(if(LocalReminders.exact(c))"Точний час · зі свіжим Sensor" else "Час залежить від Android",style=MaterialTheme.typography.labelSmall,color=Muted)};Switch(enabled,onCheckedChange={enabled=it;LocalReminders.setEnabled(c,it)})}
        if(enabled&&!LocalReminders.exact(c)&&Build.VERSION.SDK_INT>=31)TextButton(onClick={c.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,Uri.parse("package:${c.packageName}")))}){Icon(Icons.Default.Alarm,null,Modifier.size(17.dp));Spacer(Modifier.width(6.dp));Text("Дозволити точний час")}
        Text("Без свіжих даних Sensor нагадування пропущу.",style=MaterialTheme.typography.bodySmall,color=Muted)
    }
}
