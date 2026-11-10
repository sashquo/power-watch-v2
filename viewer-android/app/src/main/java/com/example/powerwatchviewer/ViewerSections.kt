package com.example.powerwatchviewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import android.content.Intent
import android.net.Uri
import org.json.JSONObject

@Composable fun ExpandablePanel(title: String,initiallyOpen: Boolean=false,content: @Composable ColumnScope.()->Unit) {
    var expanded by rememberSaveable(title) { mutableStateOf(initiallyOpen) }
    Panel {
        Row(Modifier.fillMaxWidth().clickable { expanded=!expanded }.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
            Icon(if(expanded)Icons.Default.ExpandLess else Icons.Default.ExpandMore,if(expanded)"Згорнути $title" else "Розгорнути $title",tint=Muted)
        }
        if(expanded)content()
    }
}
@Composable fun DayStatsContent(data: JSONObject?) {
    if(data==null){Text("Чекаю перші апдейти датчика",color=Muted);return}
    Metric("Планово без світла",minutes(data.nullableNumber("planned_outage_minutes")))
    Metric("Виміряний час",minutes(data.nullableNumber("observed_minutes")),Blue)
    Metric("Проміжків без світла",data.optInt("outage_count").toString())
    Metric("Найдовший запис",minutes(data.nullableNumber("longest_outage_minutes")))
    Text("Без даних не означає без світла.",color=Muted,style=MaterialTheme.typography.bodySmall)
}
@Composable fun LocationSettings(s: ViewerState,model: ViewerModel?) {
    val context=LocalContext.current
    var street by rememberSaveable { mutableStateOf("") }
    var house by rememberSaveable { mutableStateOf("") }
    var streetId by rememberSaveable { mutableStateOf<Int?>(null) }
    var queue by rememberSaveable(s.group) { mutableStateOf(s.group) }
    Panel {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.LocationOn,null,tint=Blue);Text("Адреса та черга",style=MaterialTheme.typography.titleLarge)
        }
        Text(s.location,fontWeight=FontWeight.SemiBold)
        Text("ДТЕК Київські електромережі · черга ${s.group.ifBlank { "не обрана" }}",color=Muted)
        Text("Графік — для цієї адреси. Датчик — твоя розетка.",color=Muted,style=MaterialTheme.typography.bodySmall)
    }
    ExpandablePanel("Змінити адресу") {
        if(s.locationBusy)LinearProgressIndicator(Modifier.fillMaxWidth())
        s.locationMessage?.let { Text(it,color=Amber) }
        OutlinedTextField(value=street,onValueChange={street=it;streetId=null;house=""},label={Text("Вулиця в Києві")},singleLine=true,modifier=Modifier.fillMaxWidth())
        OutlinedButton(onClick={model?.lookupAddress("streets",street)},enabled=!s.locationBusy&&street.trim().length>=2) { Text("Знайти вулицю") }
        if(s.addressKind=="streets")s.addressItems.forEach { item->TextButton(onClick={street=item.getString("value");streetId=item.getInt("id");model?.lookupAddress("houses","1",streetId)}){Text(item.getString("value"))} }
        if(streetId!=null) {
            OutlinedTextField(value=house,onValueChange={house=it},label={Text("Номер будинку")},singleLine=true,modifier=Modifier.fillMaxWidth())
            OutlinedButton(onClick={model?.lookupAddress("houses",house,streetId)},enabled=!s.locationBusy&&house.isNotBlank()) { Text("Знайти будинок") }
            if(s.addressKind=="houses")s.addressItems.forEach { item->TextButton(onClick={house=item.getString("value");model?.lookupAddress("resolve",streetId=streetId,houseId=item.getInt("id"),street=street,house=house)}) { Text("Обрати ${item.getString("value")}") } }
        }
        TextButton(onClick={context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://www.dtek-kem.com.ua/ua/shutdowns")))}) { Text("Глянути на ДТЕК") }
    }
    ExpandablePanel("Обрати чергу вручну") {
        Text("Чергу візьми з ДТЕК. Адресу це не перевіряє.",style=MaterialTheme.typography.bodySmall,color=Muted)
        OutlinedTextField(value=queue,onValueChange={queue=it},label={Text("Черга · наприклад 37.1")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),singleLine=true,modifier=Modifier.fillMaxWidth())
        Button(onClick={model?.changeGroup(queue)},enabled=!s.locationBusy&&!s.offline&&queue.matches(Regex("[0-9]{1,2}\\.[0-9]"))) { Text("Зберегти чергу") }
    }
}
