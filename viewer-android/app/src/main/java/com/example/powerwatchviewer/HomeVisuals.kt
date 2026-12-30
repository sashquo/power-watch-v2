package com.example.powerwatchviewer

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONObject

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
@Composable fun ReminderSettings() {
    val c=LocalContext.current
    var enabled by remember {mutableStateOf(LocalReminders.enabled(c))}
    Panel {
        Row(verticalAlignment=Alignment.CenterVertically){Icon(Icons.Default.NotificationsActive,null,tint=Blue);Column(Modifier.weight(1f).padding(start=10.dp)){Text("Нагадування без інтернету",style=MaterialTheme.typography.titleSmall);Text(if(LocalReminders.exact(c))"Точний час" else "Час залежить від Android",style=MaterialTheme.typography.labelSmall,color=Muted)};Switch(enabled,onCheckedChange={enabled=it;LocalReminders.setEnabled(c,it)})}
        if(enabled&&!LocalReminders.exact(c)&&Build.VERSION.SDK_INT>=31)TextButton(onClick={c.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,Uri.parse("package:${c.packageName}")))}){Icon(Icons.Default.Alarm,null,Modifier.size(17.dp));Spacer(Modifier.width(6.dp));Text("Дозволити точний час")}
        Text("Без свіжих даних про стан мережі нагадування не надходять.",style=MaterialTheme.typography.bodySmall,color=Muted)
    }
}
