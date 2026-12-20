package com.example.powerwatchviewer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.text.TextStyle
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable fun ViewerScreen(s: ViewerState,model: ViewerModel?,initialTab: String="today",navigationRequest: Long=0,navigationDate: String?=null,navigationChange: String?=null) {
    val context = LocalContext.current
    val appearance = remember(context.applicationContext) {
        context.applicationContext.getSharedPreferences("viewer-appearance", 0)
    }
    var palette by remember { mutableStateOf(DashboardPalette.fromKey(appearance.getString("accent-palette", null))) }
    if (model != null) SideEffect {
        (context as? ComponentActivity)?.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
    }
    CompositionLocalProvider(LocalDashboardPalette provides palette) {
        PowerTheme {
            ViewerContent(s, model, initialTab, navigationRequest, navigationDate, navigationChange) { selected ->
                palette = selected
                appearance.edit().putString("accent-palette", selected.key).apply()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ViewerContent(
    s: ViewerState, model: ViewerModel?, initialTab: String, navigationRequest: Long,
    navigationDate: String?, navigationChange: String?, onPalette: (DashboardPalette) -> Unit
) {
    val context=LocalContext.current
    LaunchedEffect(s.connected) {
        val prefs=context.getSharedPreferences("push-runtime",0)
        if(model!=null&&s.connected&&PushSupport.available(context)&&Build.VERSION.SDK_INT>=33&&context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED&&!prefs.getBoolean("asked",false)) {
            prefs.edit().putBoolean("asked",true).apply();(context as? ComponentActivity)?.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),71)
        }
    }
    var tab by rememberSaveable {mutableStateOf(initialTab)}
    var parent by rememberSaveable {mutableStateOf("today")}
    var statisticsDetails by remember {mutableStateOf(false)}
    val saved=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    fun open(key: String) { parent = tab; tab = key }
    fun back() {
        tab = if (tab == "forecast") parent.takeIf { it in listOf("today", "changes", "history") } ?: "today" else "today"
    }
    BackHandler(s.connected && tab != "today") { back() }
    LaunchedEffect(tab) {
        if (tab == "changes") {
            model?.refreshChanges()
            model?.refreshStability()
        }
    }
    LaunchedEffect(initialTab, navigationRequest) {
        if (navigationRequest > 0) {
            tab = initialTab
            if (initialTab in listOf("today", "forecast")) model?.selectDate(navigationDate ?: today())
            navigationChange?.let { model?.loadChange(it) }
        }
    }
    val showHome = s.connected && tab == "today"
    val now = liveClock()
    val devices = s.status?.optJSONArray("devices")?.objects().orEmpty()
    val device = devices.find { it.optString("device_id") == s.deviceId }
    val current = effectiveState(device, now)
    val homeScroll = rememberScrollState()
    var reconnect by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        modifier = if (showHome) Modifier.dashboardAtmosphere(current) { homeScroll.value } else Modifier,
        containerColor = if (showHome) Color.Transparent else Ink,
        topBar = {
            if (s.connected && !showHome) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 13.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    CompactIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Назад", { back() })
                    Text(if (tab == "forecast") "Деталі дня" else "Історія", Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (tab == "history") {
                        CompactIconButton(Icons.Default.CalendarToday, "Обрати день", { open("forecast") })
                        CompactIconButton(Icons.Outlined.Info, "Деталі статистики", { statisticsDetails = true })
                    }
                }
            }
        }
    ) { insets ->
        saved.SaveableStateProvider(tab) {
            val scroll = if (showHome) homeScroll else rememberScrollState()
            PullToRefreshBox(isRefreshing = s.loading, onRefresh = {
                model?.refresh()
                if (tab == "changes") {
                    model?.refreshChanges()
                    model?.refreshStability()
                }
            }, modifier = Modifier.fillMaxSize().padding(insets)) {
                Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = if (showHome) 18.dp else 16.dp),
                    horizontalAlignment = if (showHome) Alignment.CenterHorizontally else Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!s.connected) {
                        Spacer(Modifier.height(14.dp))
                        s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        Pairing(s, model)
                    } else {
                        if (tab in listOf("history", "changes")) {
                            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CompactFilter(tab == "history", "Статистика") { tab = "history" }
                                CompactFilter(tab == "changes", "Зміни графіка") { tab = "changes" }
                            }
                        }
                        when (tab) {
                            "today" -> DashboardHome(s, model, current, now,
                                onDay = { date -> model?.selectDate(date); open("forecast") },
                                onHistory = { open("history") },
                                onChanges = { id ->
                                    open("changes")
                                    id?.takeIf(String::isNotBlank)?.let { model?.loadChange(it) }
                                }, onPalette = onPalette)
                            "changes" -> ChangesPage(s, model)
                            "history" -> PlannerHistory(s, model) { date -> model?.selectDate(date); open("forecast") }
                            "forecast" -> ForecastPage(s, model)
                        }
                        if (s.offline || s.error != null) SyncStrip(s) { model?.refresh() }
                        if (showHome && devices.size > 1) {
                            Row(Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                devices.forEach { item ->
                                    val id = item.getString("device_id")
                                    FilterChip(s.deviceId == id, onClick = { model?.selectDevice(id) }, label = { Text(id) })
                                }
                            }
                        }
                        if (showHome && s.error?.contains("Під’єднайся знову") == true) {
                            TextButton(onClick = { reconnect = true }) { Text("Під’єднатись знову") }
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                }
                if (statisticsDetails && tab == "history") AnalyticsDetails(s, model) { statisticsDetails = false }
            }
        }
    }
    if (reconnect) {
        AlertDialog(onDismissRequest = { reconnect = false }, title = { Text("Під’єднатись знову") },
            text = { Text("Підготуй новий код підключення. Збережений кеш буде очищено.") },
            confirmButton = { TextButton(onClick = { reconnect = false; model?.disconnect() }) { Text("Продовжити") } },
            dismissButton = { TextButton(onClick = { reconnect = false }) { Text("Назад") } }
        )
    }
}
@Composable fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp),color=SurfaceColor) { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp),content=content) }
}
@Composable fun Pairing(s: ViewerState,model: ViewerModel?) {
    var origin by rememberSaveable { mutableStateOf(s.server) };var code by rememberSaveable { mutableStateOf("") }
    Panel {
        Icon(Icons.Default.ElectricalServices,"",tint=Blue,modifier=Modifier.size(42.dp))
        Text("Твоя розетка. Твої дані.",style=MaterialTheme.typography.titleLarge)
        Text("Введи код від свого сервера. Він діє 10 хв.",color=Muted)
        OutlinedTextField(value=origin,onValueChange={origin=it},label={Text("Адреса сервера")},placeholder={Text("https://…workers.dev")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri),singleLine=true,modifier=Modifier.fillMaxWidth())
        OutlinedTextField(value=code,onValueChange={code=it},label={Text("Одноразовий код")},visualTransformation=PasswordVisualTransformation(),singleLine=true,modifier=Modifier.fillMaxWidth())
        Button(onClick={model?.pair(origin.trim(),code)},enabled=!s.loading,modifier=Modifier.fillMaxWidth()) { Text("Під’єднатись") }
        Text("Тут будуть стан світла й твоя історія.",style=MaterialTheme.typography.bodySmall,color=Muted)
    }
}
@Composable fun TodayPage(s: ViewerState,model: ViewerModel?,onChanges: ()->Unit={}) {CockpitToday(s,model,onChanges,{})}
@Composable fun ForecastPage(s: ViewerState,model: ViewerModel?) {DayScreen(s,model)}
@Composable fun TimeLabels(data: JSONObject) {EnergyAxis(data)}
@Composable fun TimeLane(day: JSONObject,items: List<JSONObject>,planned: Boolean) {EnergyTrack(day,items,planned)}
@Composable fun DayStats(data: JSONObject?) {
    ExpandablePanel("Підсумок дня") { DayStatsContent(data) }
}
@Composable fun Metric(label: String,value: String,tint: Color=Color.Unspecified) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) { Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium,color=Muted);Text(value,color=if(tint==Color.Unspecified)MaterialTheme.colorScheme.onSurface else tint,fontWeight=FontWeight.SemiBold,modifier=Modifier.widthIn(max=150.dp)) }
}
@Composable fun HistoryPage(s: ViewerState,model: ViewerModel?) {CockpitAnalytics(s,model)}
@Composable fun DurationChart(days: List<JSONObject>,onSelect: (String)->Unit) {
    val peak=days.maxOfOrNull {it.nullableNumber("actual_outage_minutes")?:0.0}?.coerceAtLeast(60.0)?:60.0
    val muted = Muted
    val online = PowerOn
    val outage = PowerOff
    val selected = MaterialTheme.colorScheme.onSurface
    val missing=days.filter {it.nullableNumber("actual_outage_minutes")==null}
    var showMissing by rememberSaveable {mutableStateOf(false)}
    var showAll by rememberSaveable {mutableStateOf(false)}
    var chosen by rememberSaveable(days.map {it.optString("date_local")}.joinToString()) {mutableIntStateOf(days.lastIndex.coerceAtLeast(0))}
    Panel {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {Text("По днях",style=MaterialTheme.typography.titleMedium);Text("0 — ${minutes(peak)}",style=MaterialTheme.typography.labelSmall,color=Muted)}
        Canvas(Modifier.fillMaxWidth().height(110.dp).semantics {contentDescription=days.joinToString("; "){"${dayLabel(it.optString("date_local"))}: ${it.nullableNumber("actual_outage_minutes")?.let {v->minutes(v)}?:"Без даних"}"}}.pointerInput(days.toString()) {
            detectTapGestures {pos->chosen=(pos.x/size.width*days.size).toInt().coerceIn(0,days.lastIndex)}
        }) {
            val cell=size.width/days.size.coerceAtLeast(1);val bar=(cell*.64f).coerceAtLeast(2f)
            days.forEachIndexed {i,d->
                val value=d.nullableNumber("actual_outage_minutes");val x=cell*i+(cell-bar)/2
                if(value==null) {
                    drawRect(muted.copy(alpha=.22f),Offset(x,0f),Size(bar,size.height),style=androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
                    var y=0f;while(y<size.height){drawLine(muted.copy(alpha=.2f),Offset(x,y),Offset(x+bar,(y-6.dp.toPx()).coerceAtLeast(0f)),1.dp.toPx());y+=10.dp.toPx()}
                } else {
                    val h=if(value==0.0)2.dp.toPx() else (value/peak*size.height).toFloat().coerceIn(2.dp.toPx(),size.height)
                    drawRect(if(value==0.0)online else outage,Offset(x,size.height-h),Size(bar,h))
                }
                if(i==chosen)drawLine(selected,Offset(x,size.height+3.dp.toPx()),Offset(x+bar,size.height+3.dp.toPx()),2.dp.toPx())
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            listOfNotNull(days.firstOrNull(),days.getOrNull(days.size/2),days.lastOrNull()).distinctBy {it.optString("date_local")}.forEach {Text(LocalDate.parse(it.getString("date_local")).format(DateTimeFormatter.ofPattern("dd.MM")),style=MaterialTheme.typography.labelSmall,color=Muted)}
        }
        days.getOrNull(chosen.coerceIn(0,days.lastIndex.coerceAtLeast(0)))?.let {d->
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                Column {Text(dayLabel(d.getString("date_local")),fontWeight=FontWeight.SemiBold);Text(if(d.nullableNumber("actual_outage_minutes")==null)"Без даних" else minutes(d.nullableNumber("actual_outage_minutes")),color=if(d.nullableNumber("actual_outage_minutes")==null)Muted else Amber)}
                TextButton(onClick={onSelect(d.getString("date_local"))}) {Text("Деталі дня");Icon(Icons.Default.ChevronRight,null,Modifier.size(16.dp))}
            }
        }
        Text("Натисни стовпчик, щоб обрати день",style=MaterialTheme.typography.bodySmall,color=Muted)
        TextButton(onClick={showAll=!showAll},modifier=Modifier.fillMaxWidth()) {Text(if(showAll)"Згорнути дні" else "Усі дні",Modifier.weight(1f));Icon(if(showAll)Icons.Default.ExpandLess else Icons.Default.ExpandMore,null)}
        if(showAll)days.filter {it.nullableNumber("actual_outage_minutes")!=null}.forEach {DayDurationRow(it,peak,onSelect)}
        if(missing.isNotEmpty()) {
            TextButton(onClick={showMissing=!showMissing},modifier=Modifier.fillMaxWidth()) {Text("Без даних · ${missing.size} днів",Modifier.weight(1f));Icon(if(showMissing)Icons.Default.ExpandLess else Icons.Default.ExpandMore,null)}
            if(showMissing){Text("За ці дні датчик не має записів.",color=Muted,style=MaterialTheme.typography.bodySmall);missing.forEach {DayDurationRow(it,peak,onSelect)}}
        }
    }
}
@Composable private fun DayDurationRow(d: JSONObject,peak: Double,onSelect: (String)->Unit) {
    val amount=d.nullableNumber("actual_outage_minutes")
    Column(Modifier.fillMaxWidth().clickable { onSelect(d.getString("date_local")) }.padding(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text(dayLabel(d.optString("date_local")),style=MaterialTheme.typography.bodyMedium)
            Text(if(amount==null)"Без даних" else minutes(amount),color=if(amount==null)Muted else Amber,style=MaterialTheme.typography.bodyMedium,fontWeight=FontWeight.SemiBold)
        }
        if(amount!=null)Box(Modifier.fillMaxWidth().height(7.dp).background(ChartSurface,RoundedCornerShape(4.dp))) {
            if(amount>0)Box(Modifier.fillMaxWidth((amount/peak).toFloat().coerceIn(0f,1f)).fillMaxHeight().background(Amber,RoundedCornerShape(4.dp)))
        }
    }
}
@Composable fun AlertsPage(s: ViewerState,model: ViewerModel?) {
    val context=LocalContext.current
    val allowed=PushNotifications.enabled(context)
    Panel { Text(if(allowed)s.pushStatus else "Сповіщення вимкнені в Android",style=MaterialTheme.typography.titleMedium,color=if(allowed)Blue else Amber)
        if(Build.VERSION.SDK_INT>=33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) Button(onClick={ (context as? ComponentActivity)?.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),71) }){Text("Дозволити сповіщення")}
        else if(!allowed)TextButton(onClick={context.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,context.packageName))}){Text("Відкрити дозволи Android")} }
    Panel {
        Text("Перевір, чи долітають",style=MaterialTheme.typography.titleMedium)
        Button(onClick={model?.testPush()},enabled=allowed&&PushSupport.available(context)&&!s.offline&&!s.pushBusy) {Text(if(s.pushBusy)"Перевіряю…" else "Тестовий push")}
        s.pushTestStatus?.let {Text(it,color=Muted,style=MaterialTheme.typography.bodySmall)}
    }
    ReminderSettings()
    ChangeThreshold(s.scheduleThreshold,!s.offline){model?.threshold(it)}
    Panel {
        listOf("power_off" to "Світло зникло","power_on" to "Світло з’явилося","planned_start" to "За годину до відключення","planned_end" to "За годину й перед поверненням","schedule" to "Графік змінився","sensor" to "Датчик втратив зв’язок").forEach { (key,label)->Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) { Text(label,Modifier.weight(1f));Switch(checked=(s.preferences[key]?:true) && (if(key.startsWith("power_"))s.preferences["power"]?:true else true),onCheckedChange={model?.preference(key,it);if(key.startsWith("power_")&&it&&s.preferences["power"]==false)model?.preference("power",true)},enabled=s.preferences.isNotEmpty()&&!s.offline) } }
        Text("Push — за актуальним планом. Офлайн-нагадування — за збереженим.",style=MaterialTheme.typography.bodySmall,color=Muted)
    }
    ExpandablePanel("Як це працює") {
        Text("Push потребують Google Play. Без них дані все одно оновлюються.",color=Muted,style=MaterialTheme.typography.bodySmall)
        Text("Відключення і повернення — з датчика. Нагадування — за графіком.",color=Muted,style=MaterialTheme.typography.bodySmall)
    }
}
@Composable fun SettingsPage(s: ViewerState,model: ViewerModel?) {
    LocationSettings(s,model)
    val context=LocalContext.current
    val device=s.status?.optJSONArray("devices")?.objects()?.find { it.optString("device_id")==s.deviceId }
    ExpandablePanel("Діагностика") {Text("Sensor: ${s.deviceId.ifBlank { "ще немає" }}",color=Muted);Text("Останній апдейт: ${s.syncedAt?.let { localTime(it,true) } ?: "—"}",color=Muted);Text("Графік: ${scheduleLabel(s.status?.optJSONObject("schedule")?.optString("state") ?: "UNAVAILABLE")}",color=Muted);Text("API v1 · Viewer ${BuildConfig.VERSION_NAME}",color=Muted)
        s.sessionExpires?.let { Text("Сесія до ${localTime(it,true)}",color=Muted) }
        device?.let { Text("Апдейт: ${localTime(it.optString("last_observed_at"),true)}\nБатарея: ${if(it.isNull("battery_percent"))"—" else "${it.optInt("battery_percent")}%"}",color=Muted) }
        TextButton(onClick={context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,model?.repository?.diagnostic()?:""),"Діагностика Power Watch"))}) { Text("Поділитись діагностикою") } }
    ExpandablePanel("Приватність") {Text("Ключ і адреса зашифровані на телефоні. У діагностиці їх немає.",color=Muted);OutlinedButton(onClick={model?.disconnect()}) { Text("Вийти й очистити кеш") } }
}
@Preview(widthDp=360,showBackground=true)
@Preview(widthDp=360,fontScale=1.6f,showBackground=true)
@Composable fun EmptyPreview() { PowerTheme { ViewerScreen(ViewerState(),null) } }

