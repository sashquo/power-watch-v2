package com.example.powerwatchviewer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

@Composable fun ViewerScreen(s: ViewerState,model: ViewerModel?,initialTab: String="today",navigationRequest: Long=0,navigationChange: String?=null) {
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
            ViewerContent(s, model, initialTab, navigationRequest, navigationChange) { selected ->
                palette = selected
                appearance.edit().putString("accent-palette", selected.key).apply()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ViewerContent(
    s: ViewerState, model: ViewerModel?, initialTab: String, navigationRequest: Long,
    navigationChange: String?, onPalette: (DashboardPalette) -> Unit
) {
    val context=LocalContext.current
    LaunchedEffect(s.connected) {
        val prefs=context.getSharedPreferences("push-runtime",0)
        if(model!=null&&s.connected&&PushSupport.available(context)&&Build.VERSION.SDK_INT>=33&&context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED&&!prefs.getBoolean("asked",false)) {
            prefs.edit().putBoolean("asked",true).apply();(context as? ComponentActivity)?.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),71)
        }
    }
    val requestedPage = when (initialTab) {
        "history" -> "history"
        "changes" -> "changes"
        else -> "today"
    }
    var page by rememberSaveable { mutableStateOf(requestedPage) }
    var openedChange by rememberSaveable { mutableStateOf<String?>(null) }
    val saved=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    fun back() {
        openedChange = null
        model?.closeChange()
        page = "today"
    }
    fun openChanges(id: String?) {
        model?.closeChange()
        openedChange = id
        page = "changes"
        id?.let { model?.loadChange(it) }
    }
    BackHandler(s.connected && page != "today") { back() }
    LaunchedEffect(page) {
        if (page == "changes") model?.refreshChanges()
    }
    val homeScroll = rememberScrollState()
    LaunchedEffect(initialTab, navigationRequest) {
        if (navigationRequest > 0) {
            if (requestedPage == "changes") openChanges(navigationChange)
            else {
                back()
                homeScroll.scrollTo(0)
            }
        }
    }
    val showHome = s.connected && page == "today"
    val now = liveClock()
    val devices = s.status?.optJSONArray("devices")?.objects().orEmpty()
    val device = devices.find { it.optString("device_id") == s.deviceId }
    val current = effectiveState(device, now)
    var reconnect by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        modifier = if (showHome) Modifier.dashboardAtmosphere(current) { homeScroll.value } else Modifier,
        containerColor = if (showHome) Color.Transparent else Ink,
        topBar = {
            if (s.connected && !showHome) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 13.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    CompactIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Назад", { back() })
                    Text(if (page == "changes") "Зміни графіка" else "Історія сенсора", Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    ) { insets ->
        saved.SaveableStateProvider(page) {
            val scroll = if (showHome) homeScroll else rememberScrollState()
            PullToRefreshBox(isRefreshing = s.loading, onRefresh = {
                model?.refresh()
            }, modifier = Modifier.fillMaxSize().padding(insets)) {
                Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = if (showHome) 18.dp else 16.dp),
                    horizontalAlignment = if (showHome) Alignment.CenterHorizontally else Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!s.connected) {
                        Spacer(Modifier.height(14.dp))
                        s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        Pairing(s, model)
                    } else {
                        when (page) {
                            "today" -> DashboardHome(s, model, current, now,
                                onHistory = { page = "history" }, onChanges = ::openChanges, onPalette = onPalette)
                            "changes" -> ChangesPage(s, model, openedChange) { openedChange = null }
                            "history" -> SensorHistoryPage(s, model)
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

@Composable
private fun SensorHistoryPage(s: ViewerState, model: ViewerModel?) {
    val transitions = remember(s.events, s.deviceId) {
        s.events.filter {
            it.optString("device_id") == s.deviceId && it.optString("kind") == "transition" &&
                it.optString("state") in listOf("POWER_ON", "POWER_OFF") && timestamp(it.optString("observed_at")) != null
        }.sortedByDescending { timestamp(it.optString("observed_at")) }
    }
    if (transitions.isEmpty()) {
        Text("Немає збережених перемикань", color = DashboardMuted, fontFamily = DashboardMono, fontSize = 11.sp)
    }
    for (transition in transitions) {
        val state = transition.getString("state")
        val color = dashboardColor(state)
        val shape = RoundedCornerShape(14.dp)
        Row(
            Modifier.fillMaxWidth().clip(shape).background(DashboardPanel).border(1.dp, DashboardLine, shape)
                .heightIn(min = 52.dp).padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(32.dp).background(color.copy(alpha = .12f), RoundedCornerShape(9.dp)),
                contentAlignment = Alignment.Center) {
                DashboardPowerIcon(state, color, Modifier.size(16.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(powerLabel(state), color = DashboardText, fontFamily = DashboardMono, fontSize = 11.sp)
                Text(localTime(transition.getString("observed_at"), date = true), color = DashboardMuted,
                    fontFamily = DashboardMono, fontSize = 10.sp)
            }
        }
    }
    if (s.cursor != null) {
        TextButton(onClick = { model?.moreEvents() }, enabled = !s.offline) {
            Text("Раніші апдейти", color = DashboardMuted, fontFamily = DashboardMono, fontSize = 11.sp)
        }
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
@Composable fun Metric(label: String,value: String,tint: Color=Color.Unspecified) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) { Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium,color=Muted);Text(value,color=if(tint==Color.Unspecified)MaterialTheme.colorScheme.onSurface else tint,fontWeight=FontWeight.SemiBold,modifier=Modifier.widthIn(max=150.dp)) }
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

