package com.example.powerwatchviewer

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

@Composable
private fun liveClock(): Long {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                // Wake on the boundary so the Kyiv date advances without waiting an extra interval.
                delay(15_000L - now % 15_000L)
            }
        }
    }
    return now
}

@Composable fun ViewerScreen(
    s: ViewerState, model: ViewerModel?, navigationRequest: Long = 0, navigationChange: String? = null,
    // A status or schedule response can arrive between 15-second clock ticks.
    now: Long = remember(liveClock(), s) { System.currentTimeMillis() }
) {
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
            ViewerContent(s, model, navigationRequest, navigationChange, now) { selected ->
                palette = selected
                appearance.edit().putString("accent-palette", selected.key).apply()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ViewerContent(
    s: ViewerState, model: ViewerModel?, navigationRequest: Long,
    navigationChange: String?, now: Long, onPalette: (DashboardPalette) -> Unit
) {
    val context=LocalContext.current
    LaunchedEffect(s.connected) {
        val prefs=context.getSharedPreferences("push-runtime",0)
        if(model!=null&&s.connected&&(LocalReminders.enabled(context)||PushSupport.available(context))&&Build.VERSION.SDK_INT>=33&&context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED&&!prefs.getBoolean("asked",false)) {
            prefs.edit().putBoolean("asked",true).apply();(context as? ComponentActivity)?.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),71)
        }
    }
    var openedChange by rememberSaveable { mutableStateOf<String?>(null) }
    var returnToTop by remember { mutableLongStateOf(0L) }
    LaunchedEffect(navigationRequest, navigationChange) {
        if (navigationRequest > 0) {
            openedChange = navigationChange
            if (navigationChange == null) returnToTop = navigationRequest
        }
    }
    LaunchedEffect(openedChange, s.connected, s.group) {
        val id = openedChange
        if (id == null) model?.closeChange()
        else if (s.connected) model?.loadChange(id)
    }
    val date = Instant.ofEpochMilli(now).atZone(Kyiv).toLocalDate()
    val devices = s.status?.optJSONArray("devices")?.objects().orEmpty()
    val device = devices.find { it.optString("device_id") == s.deviceId }
    var reconnect by rememberSaveable { mutableStateOf(false) }
    var radiusOpen by rememberSaveable { mutableStateOf(false) }
    var selected by remember(s.deviceId, date) { mutableStateOf<Long?>(null) }
    LaunchedEffect(navigationRequest) {
        if (navigationRequest > 0L) { radiusOpen = false; selected = null }
    }
    LaunchedEffect(openedChange, s.missingChangeId, s.changeDetail) {
        if (openedChange?.startsWith("grouped-") == true && s.changeDetail == null &&
            s.missingChangeId == openedChange) {
            openedChange = null
            returnToTop = navigationRequest
        }
    }
    val palette = LocalDashboardPalette.current
    Scaffold(containerColor = if (s.connected) Color(0xff06070a) else Ink) { insets ->
        if (!s.connected) {
            Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Spacer(Modifier.height(14.dp))
                s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Pairing(s, model)
                Spacer(Modifier.height(20.dp))
            }
        } else {
            LaunchedEffect(date) { model?.selectDate(date.toString()) }
            var refreshKey by remember { mutableLongStateOf(0L) }
            val energy = rememberStudioEnergy(model?.repository, s, refreshKey)
            // The dashboard clock ticks every 15 s. Compare live HID readings against
            // the current instant so a new sample is not mistaken for future data.
            val acPresent = remember(energy, now) { studioAcInput(energy, System.currentTimeMillis()) }
            val usbTime = (energy.opt("observedAtMs") as? Number)?.toLong()
            // Once the rapid feed is newer, its individual timestamps do
            // not change source precedence or require rebuilding the plan.
            val statusTime = remember(s.status) { timestamp(primaryGridDevice(s.status)?.optString("last_observed_at")) }
            val order = if (usbTime != null && statusTime != null) usbTime.compareTo(statusTime) else null
            val acDay = energy.optJSONObject("acDay")
            val hasUsb = energy.optBoolean("observed")
            val dashboard = remember(s, now, acPresent, acDay, hasUsb, order) {
                studioDay(s, now, acPresent, acDay, hasUsb, usbTime)
            }
            val data = remember(dashboard, palette, energy) {
                // Fast watt updates must not recompute the entire plan or mutate a remembered model.
                JSONObject(dashboard, dashboard.keys().asSequence().toList().toTypedArray())
                    .put("palette", palette.ordinal).put("energy", energy).toString()
            }
            Column(Modifier.fillMaxSize().padding(insets)) {
                if (s.offline || s.error != null) SyncStrip(s) { model?.refresh() }
                if (s.error?.contains("Під’єднайся знову") == true) {
                    TextButton(onClick = { reconnect = true }) { Text("Під’єднатись знову") }
                }
                Box(Modifier.weight(1f)) {
                    StudioDashboard(data, returnToTop, onAction = { route ->
                        val value = route.substringAfter('/')
                        when (route.substringBefore('/')) {
                            "palette" -> DashboardPalette.entries.getOrNull(value.toInt())?.let(onPalette)
                            "sensor" -> selected = value.toLongOrNull()
                            "change" -> openedChange = value
                            "radius" -> radiusOpen = true
                        }
                    }, refresh = { refreshKey++; model?.refresh() })
                    if (s.loading && s.status == null && s.schedule == null && s.timeline == null && !hasUsb && acDay == null)
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = palette.light)
                }
            }
            selected?.let { start ->
                val day = dashboardDay(homePlanDay(s.schedule, date, now, s.timeline), s.timeline, device, now)
                day.actual.firstOrNull { it.start == start }?.let {
                    DashboardObservation(day, it) { selected = null }
                }
            }
            if (radiusOpen) {
                ModalBottomSheet(onDismissRequest = { radiusOpen = false }, containerColor = DashboardBackground) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SyncActions(s.scheduleChecking, s.scheduleFeedback,
                            dashboard.opt("scheduleTime") as? String) { model?.checkSchedule() }
                        if (devices.size > 1 && s.status?.isNull("primary_device_id") == true) {
                            Row(Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                devices.forEach { item ->
                                    val id = item.getString("device_id")
                                    FilterChip(s.deviceId == id, onClick = { model?.selectDevice(id); radiusOpen = false },
                                        label = { Text(id) })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    val change = remember(openedChange, s.changeDetail, s.changes, s.connected, s.group, date) {
        if (!s.connected) null else openedChange?.let { id ->
            val entry = s.changeDetail?.takeIf { it.optString("id") == id }
                ?: s.changes.firstOrNull { it.optString("id") == id }
            entry?.takeIf { matchesViewerGroup(it, s.group) }?.let {
                val dates = setOf(date.toString(), date.plusDays(1).toString())
                val days = it.optJSONArray("days")?.objects().orEmpty().filter { day -> day.optString("date_local") in dates }
                if (days.isEmpty()) null else JSONObject(it.toString()).put("days", JSONArray(days))
            }
        }
    }
    change?.let {
        ChangeGraphicSheet(it) {
            openedChange = null
            model?.closeChange()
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
internal fun SyncActions(checking: Boolean, feedback: String?, checkedAt: String?, onCheck: () -> Unit) {
    RadiusSettings()
    // Checking the schedule also works when Garmin sync is switched off.
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.widthIn(max = 440.dp).fillMaxWidth().background(DashboardPanel, shape)
            .border(1.dp, DashboardLine, shape).padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onCheck, enabled = !checking) {
                Text(if (checking) "Перевіряю…" else "Перевірити графік",
                    color = dashboardColor("POWER_ON"), fontFamily = DashboardMono)
            }
            Spacer(Modifier.weight(1f))
            checkedAt?.let { Text(it, color = DashboardMuted, fontFamily = DashboardMono, fontSize = 12.sp) }
        }
        feedback?.let {
            Text(it, Modifier.padding(start = 8.dp, bottom = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
                color = DashboardText, fontFamily = DashboardMono, fontSize = 12.sp)
        }
    }
}

@Composable
private fun RadiusSettings() {
    val app = LocalContext.current.applicationContext
    val prefs = remember(app) { RadiusSync.prefs(app) }
    var enabled by remember(prefs) { mutableStateOf(prefs.getBoolean("enabled", false)) }
    var status by remember(prefs) { mutableStateOf(prefs.getString("status", null)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            enabled = prefs.getBoolean("enabled", false)
            status = prefs.getString("status", null)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.widthIn(max = 440.dp).fillMaxWidth().background(DashboardPanel, shape)
            .border(1.dp, DashboardLine, shape).padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Світло й графік для Radius", Modifier.weight(1f), color = DashboardText,
                fontFamily = DashboardDisplay, fontSize = 13.sp)
            Switch(
                checked = enabled,
                modifier = Modifier.semantics { contentDescription = "Світло й графік для Radius" },
                onCheckedChange = { value ->
                    if (value) prefs.edit().putBoolean("enabled", true).apply()
                    else RadiusSync.reset(app)
                }
            )
        }
        if (enabled) {
            status?.let {
                Text(it, color = DashboardMuted, fontFamily = DashboardMono, fontSize = 11.sp)
            }
            TextButton(onClick = { RadiusSync.enqueue(app, manual = true) }) {
                Text("Надіслати зараз", color = dashboardColor("POWER_ON"), fontFamily = DashboardMono)
            }
        }
    }
}

@Composable fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp),color=SurfaceColor) { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp),content=content) }
}
@Composable fun Pairing(s: ViewerState,model: ViewerModel?) {
    var origin by remember { mutableStateOf(s.server) }
    var code by remember { mutableStateOf("") }
    Panel {
        Icon(Icons.Default.ElectricalServices,null,tint=Blue,modifier=Modifier.size(42.dp))
        Text("Підключення до Power Watch",style=MaterialTheme.typography.titleLarge)
        Text("Введи одноразовий код. Він діє 10 хв.",color=Muted)
        OutlinedTextField(value=origin,onValueChange={origin=it},label={Text("Адреса сервера")},placeholder={Text("https://…workers.dev")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri),singleLine=true,modifier=Modifier.fillMaxWidth())
        OutlinedTextField(value=code,onValueChange={code=it},label={Text("Одноразовий код")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),visualTransformation=PasswordVisualTransformation(),singleLine=true,modifier=Modifier.fillMaxWidth())
        Button(onClick={model?.pair(origin.trim(),code)},enabled=!s.loading,modifier=Modifier.fillMaxWidth()) { Text("Під’єднатись") }
    }
}
@Composable fun AlertsPage(s: ViewerState,model: ViewerModel?) {
    val context=LocalContext.current
    val allowed=PushNotifications.enabled(context)
    Panel { Text(if(allowed)s.pushStatus else "Сповіщення вимкнені в Android",style=MaterialTheme.typography.titleMedium,color=if(allowed)Blue else Amber)
        if(Build.VERSION.SDK_INT>=33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) Button(onClick={ (context as? ComponentActivity)?.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),71) }){Text("Дозволити сповіщення")}
        else if(!allowed)TextButton(onClick={context.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,context.packageName))}){Text("Відкрити дозволи Android")} }
    Panel {
        Text("Перевірка сповіщень",style=MaterialTheme.typography.titleMedium)
        Button(onClick={model?.testPush()},enabled=allowed&&PushSupport.available(context)&&!s.offline&&!s.pushBusy) {Text(if(s.pushBusy)"Перевіряю…" else "Тестовий push")}
        s.pushTestStatus?.let {Text(it,color=Muted,style=MaterialTheme.typography.bodySmall)}
    }
    ReminderSettings()
    ChangeThreshold(s.scheduleThreshold,!s.offline){model?.threshold(it)}
    Panel {
        listOf("power_off" to "Світло зникло","power_on" to "Світло з’явилося","planned_start" to "За годину до відключення","planned_end" to "За годину й перед поверненням","schedule" to "Графік змінився","sensor" to "Датчик втратив зв’язок").forEach { (key,label)->Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) { Text(label,Modifier.weight(1f));Switch(checked=(s.preferences[key]?:true) && (if(key.startsWith("power_"))s.preferences["power"]?:true else true),onCheckedChange={model?.preference(key,it);if(key.startsWith("power_")&&it&&s.preferences["power"]==false)model?.preference("power",true)},enabled=s.preferences.isNotEmpty()&&!s.offline) } }
        Text("Для нагадування потрібні свіжі дані про стан мережі.",style=MaterialTheme.typography.bodySmall,color=Muted)
    }
    ExpandablePanel("Як це працює") {
        Text("Push потребують Google Play. Без них дані все одно оновлюються.",color=Muted,style=MaterialTheme.typography.bodySmall)
        Text("Нагадування діють лише для підтвердженого графіка.",color=Muted,style=MaterialTheme.typography.bodySmall)
    }
}
@Composable fun SettingsPage(s: ViewerState,model: ViewerModel?) {
    LocationSettings(s,model)
    val context=LocalContext.current
    val device=s.status?.optJSONArray("devices")?.objects()?.find { it.optString("device_id")==s.deviceId }
    ExpandablePanel("Діагностика") {Text("Sensor: ${s.deviceId.ifBlank { "ще немає" }}",color=Muted);Text("Останнє оновлення: ${s.syncedAt?.let { localTime(it,true) } ?: "—"}",color=Muted);Text("Графік: ${scheduleLabel(s.status?.optJSONObject("schedule")?.optString("state") ?: "UNAVAILABLE")}",color=Muted);Text("API v1 · Viewer ${BuildConfig.VERSION_NAME}",color=Muted)
        s.sessionExpires?.let { Text("Сесія до ${localTime(it,true)}",color=Muted) }
        device?.let { Text("Оновлено: ${localTime(it.optString("last_observed_at"),true)}\nБатарея: ${if(it.isNull("battery_percent"))"—" else "${it.optInt("battery_percent")}%"}",color=Muted) }
        TextButton(onClick={context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,model?.repository?.diagnostic()?:""),"Діагностика Power Watch"))}) { Text("Поділитись діагностикою") } }
    ExpandablePanel("Приватність") {Text("Ключ і адреса зашифровані на телефоні. У діагностиці їх немає.",color=Muted);OutlinedButton(onClick={model?.disconnect()}) { Text("Вийти й очистити кеш") } }
}
@Preview(widthDp=360,showBackground=true)
@Preview(widthDp=360,fontScale=1.6f,showBackground=true)
@Composable fun EmptyPreview() { PowerTheme { ViewerScreen(ViewerState(),null) } }
