package com.example.powerwatchviewer
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.asAndroidBitmap
import android.graphics.Bitmap
import java.io.File
import java.time.LocalDate
@RunWith(AndroidJUnit4::class)
class ViewerUiTest {
    @get:Rule val compose=createComposeRule()
    @get:Rule val permission=androidx.test.rule.GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)
    @Test fun emptyStateShowsPairingAndNavigation() {
        compose.setContent { PowerTheme { ViewerScreen(ViewerState(),null) } }
        compose.onNodeWithText("Підключення до Power Watch").assertIsDisplayed()
        compose.onNodeWithText("Під’єднатись").assertExists()
        compose.onNodeWithText("Зараз").assertDoesNotExist()
    }
    @Test fun lostTelemetryShowsUnknownAndUnavailablePlan() {
        compose.setContent { PowerTheme { ViewerScreen(ViewerState(connected=true),null) } }
        waitStudio()
        assertEquals("Немає даних", studioEval("document.querySelector('.status').textContent"))
        assertEquals("Очікуємо на графік", studioEval("document.querySelector('.eta').textContent"))
        assertEquals("—", studioEval("document.querySelector('.battery strong').textContent"))
        assertEquals("2", studioEval("document.querySelectorAll('.events .ev').length"))
        assertCompactSchedule()
        assertEquals("—,—", studioEval("Array.from(document.querySelectorAll('.events .ev .t'),e=>e.textContent.trim()).join(',')"))
        assertEquals("0", studioEval("document.querySelectorAll('.stats,.row,.chg,.instrument').length"))
    }
    @Test fun sameDashboardKeepsRingAndCardsWithoutDuplicateRowsWhenScheduleChanges() {
        val date = LocalDate.of(2026, 12, 8)
        fun at(hour: Int, minute: Int = 0) = date.atStartOfDay(Kyiv).plusHours(hour.toLong())
            .plusMinutes(minute.toLong()).toInstant()
        val now = at(14, 30).toEpochMilli()
        fun plan(d: LocalDate, status: String) = JSONObject().put("date_local", d.toString()).put("status", status)
        fun slot(start: Int, end: Int) = JSONObject().put("status", "ScheduleApplies")
            .put("start_utc", at(start).toString()).put("end_utc", at(end).toString())
        fun payload(emergency: Boolean, saved: Boolean = false): String {
            val status = if (emergency) "EmergencyShutdowns" else "ScheduleApplies"
            val plans = JSONArray().put(plan(date, status)).put(plan(date.plusDays(1), status))
            val slots = if (emergency) JSONArray() else JSONArray().put(slot(13, 16)).put(slot(20, 23)).put(slot(27, 30))
            val schedule = JSONObject().put("state", if (saved) "STALE" else "FRESH")
                .put("fetched_at", at(if (saved) 12 else 14, 25).toString())
                .put("days", plans).put("slots", slots).put("group", "test")
            val state = ViewerState(connected = true, schedule = schedule, group = "test",
                status = JSONObject().put("sensor_schedule_group", "test").put("primary_device_id", "ecoflow-usb"))
            val ac = projectAcDay(JSONObject().put("api_version", 1).put("date_local", date.toString())
                .put("from", at(0).toString()).put("as_of", at(14, 30).toString())
                .put("periods", JSONArray("[[0,60,false],[60,360,true],[361,780,true],[780,799,false],[800,870,false]]")),
                at(14, 30))
            return studioDay(state, now, acPresent = false, acDay = ac).put("palette", 0)
                .put("energy", JSONObject().put("fresh", false).put("items", JSONArray())).toString()
        }
        val data = mutableStateOf(payload(emergency = true))
        compose.setContent { StudioDashboard(data.value, 0, {}, {}) }
        val clocks = "Array.from(document.querySelectorAll('.events .ev .t'),e=>e.textContent.trim()).join(',')"
        waitStudio("($clocks)==='—,—'")
        assertCompactSchedule()
        studioCount(".dial path[stroke-dasharray]", 0)
        assertEquals("1",studioEval("document.body.innerText.split('Екстрені відключення').length-1"))
        assertEquals("0",studioEval("document.querySelectorAll('.supply').length"))
        assertEquals("Світла немає", studioEval("document.querySelector('.status').textContent"))
        assertEquals("Мережа", studioEval("document.querySelector('.sensor-readings h2').textContent"))
        assertEquals("Без світла,Зі світлом,Без світла",
            studioEval("Array.from(document.querySelectorAll('.row .hidden-state'),n=>n.textContent).join(',')"))
        assertEquals("2", studioEval("document.querySelectorAll('.row .bar i').length"))
        assertEquals("13:00 — зараз", studioEval("document.querySelector('.row.active .iv').textContent.trim()"))
        assertEquals("false", studioEval("document.body.innerText.includes('AC EcoFlow')"))
        assertEquals("Екстрені відключення", studioEval("document.querySelector('.eta').textContent"))
        assertEquals("0",studioEval("document.querySelectorAll('summary,.simulator').length"))
        val savedPlan = payload(emergency = false, saved = true)
        assertEquals(listOf("16:00","20:00"),JSONObject(savedPlan).getJSONArray("events").objects().map { it.getString("time") })
        compose.runOnIdle { data.value = savedPlan }
        compose.waitForIdle()
        waitStudio("($clocks)==='16:00,20:00'")
        assertCompactSchedule()
        assertEquals("true", studioEval("!!document.querySelector('.dial path[stroke-dasharray]')"))
        assertEquals("Збережено", studioText(".ev .s"))
        studioExcludes("Сьогодні", "13:00–16:00", "03:00–06:00")
        assertFalse(studioEval("document.querySelector('.eta').textContent").contains("Буде через"))
        compose.runOnIdle { data.value = payload(emergency = false) }
        compose.waitForIdle()
        waitStudio("document.querySelector('.eta').textContent.includes('Буде через')")
        assertEquals("16:00,20:00", studioEval(clocks))
        assertCompactSchedule()
        studioCount(".events .s", 0)
        compose.runOnIdle { data.value = payload(emergency = true) }
        compose.waitForIdle()
        waitStudio("($clocks)==='—,—'")
        assertCompactSchedule()
        studioCount(".dial path[stroke-dasharray]", 0)
        val emergency = JSONObject(payload(emergency = true)).apply {
            put("days",JSONObject(savedPlan).getJSONArray("days").apply {
                getJSONObject(0).put("status","EmergencyShutdowns")
            })
            put("events",JSONObject(savedPlan).getJSONArray("events").apply {
                objects().forEach { it.put("approximate", true) }
            })
        }
        compose.runOnIdle { data.value = emergency.toString() }
        compose.waitForIdle()
        waitStudio("($clocks)==='16:00,20:00'")
        assertTrue(studioEval("document.querySelector('.events').innerText").contains("Орієнтовно"))
        assertEquals("Екстрені відключення",studioEval("document.querySelector('.eta').textContent"))
        assertEquals("true",studioEval("document.documentElement.scrollWidth<=innerWidth"))
        studioCapture("reference-plan")
        assertCompactSchedule()
    }
    @Test fun repeatedPowerNotificationsReturnToTheTopOfHome() {
        val request=mutableLongStateOf(1L)
        compose.setContent {
            Box(Modifier.fillMaxWidth().height(360.dp)) {
                ViewerScreen(ViewerState(connected=true), null, navigationRequest=request.longValue)
            }
        }
        waitStudio()
        repeat(2) {
            studioEval("document.querySelector('.palettes').scrollIntoView()")
            waitStudio("window.scrollY > 0")
            compose.runOnIdle { request.longValue++ }
            compose.waitForIdle()
            waitStudio("window.scrollY === 0 && document.querySelector('.status').getBoundingClientRect().top >= 0")
        }
    }
    @Test fun keystoreAndOfflineCacheSurviveRepositoryRecreation() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val repo=Repository(context);val secret="test-only-credential"
        repo.vault.put("test",secret);assertEquals(secret,Repository(context).vault.get("test"))
        assertFalse(context.getSharedPreferences("secure",0).getString("test","")!!.contains(secret))
        repo.save("/test",JSONObject().put("state","UNKNOWN"))
        assertEquals("UNKNOWN",Repository(context).cached("/test")?.getString("state"))
        repo.vault.remove("test")
    }
    @Test fun largeFontEmptyScreenRemainsUsable() {
        compose.setContent { val d=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(d.density,1.6f)) { PowerTheme { ViewerScreen(ViewerState(),null) } } }
        compose.onNodeWithText("Адреса сервера").assertExists()
        compose.onNodeWithText("Під’єднатись").performScrollTo().assertIsDisplayed()
        capture("large-font-pairing.png")
    }
    @Test fun locationAndScopedCachePersistWithoutExposingAddressInDiagnostics() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val store=LocationStore(context);val old=store.value()
        try {
            store.save("3.1","TEST private street","TEST house")
            assertTrue(LocationStore(context).label().contains("TEST private street"))
            val repo=Repository(context);assertFalse(repo.diagnostic().contains("TEST private street"))
            repo.save("/scope-test",JSONObject().put("value","old"));assertNotNull(repo.cached("/scope-test"))
            repo.selectGroup("TEST-selection");assertNull(repo.cached("/scope-test"))
            repo.save("/scope-test",JSONObject().put("value","stale"),group="other");assertNull(repo.cached("/scope-test"))
        } finally {store.save(old.optString("group"),old.optString("street"),old.optString("house"));Repository(context).selectGroup("default")}
    }
    @Test fun redesignedDashboardAndLargeFontKeepMetricsReachable() {
        compose.setContent { val d=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(d.density,1.6f)) { PowerTheme { ViewerScreen(ViewerState(connected=true,location="TEST location"),null) } } }
        waitStudio()
        assertEquals("Немає даних", studioEval("document.querySelector('.status').textContent"))
        assertEquals("Очікуємо на графік", studioEval("document.querySelector('.eta').textContent"))
        assertEquals("5", studioEval("document.querySelectorAll('.palettes button').length"))
        assertEquals("true", studioEval("document.documentElement.scrollWidth <= innerWidth"))
        val text = studioEval("document.querySelector('.app').innerText")
        listOf("TEST location", "Історія", "Статистика", "Налаштування").forEach { assertFalse(text.contains(it)) }
        studioEval("document.querySelector('footer').scrollIntoView()")
        waitStudio("document.querySelector('footer').getBoundingClientRect().bottom <= innerHeight + 1")
        studioCapture("v17-readings-large")
    }
    @Test fun plannedFixtureShowsNextOutageCountdownOnHome() {
        val now = java.time.Instant.now()
        val day = now.atZone(Kyiv).toLocalDate()
        val midnight = day.plusDays(1).atStartOfDay(Kyiv).toInstant()
        val from = now.plusSeconds(1800)
        val to = now.plusSeconds(7200)
        val slot = JSONObject().put("status", "ScheduleApplies")
            .put("start_utc", from.toString()).put("end_utc", to.toString())
        fun dayPlan(date: LocalDate, hasOutage: Boolean) = JSONObject()
            .put("date_local", date.toString()).put("status", if (hasOutage) "ScheduleApplies" else "NoOutages")
        val days = JSONArray().put(dayPlan(day, from < midnight)).put(dayPlan(day.plusDays(1), to > midnight))
        val timeline = JSONObject().put("date_local", day.toString()).put("segments", JSONArray().put(JSONObject()
            .put("start", day.atStartOfDay(Kyiv).toInstant().toString()).put("end", now.toString()).put("state", "POWER_ON")))
        val device = JSONObject().put("device_id", "TEST").put("effective_state", "POWER_ON").put("last_observed_at", now.toString())
        val state = ViewerState(connected = true, deviceId = "TEST", group = "test", timeline = timeline,
            status = JSONObject().put("sensor_schedule_group", "test").put("devices", JSONArray().put(device)),
            schedule = JSONObject().put("state", "FRESH").put("fetched_at", now.toString())
                .put("days", days).put("slots", JSONArray().put(slot)))
        compose.setContent {
            PowerTheme {
                Column(Modifier.fillMaxSize().statusBarsPadding()) {
                    Text("ТЕСТОВІ ДАНІ · UI test", color=androidx.compose.ui.graphics.Color.White,
                        modifier=Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFF49305E)).padding(4.dp),
                        style=androidx.compose.material3.MaterialTheme.typography.labelSmall)
                    Box(Modifier.weight(1f)) { ViewerScreen(state, null) }
                }
            }
        }
        waitStudio()
        assertEquals("Світло є", studioEval("document.querySelector('.status').textContent"))
        assertEquals("30 хв", studioEval("document.querySelector('.eta b').textContent"))
        assertTrue(studioEval("document.querySelector('.eta').textContent").contains("Вимкнуть через"))
        assertEquals(localTime(from.toString()), studioEval("document.querySelector('.events .t').textContent"))
        assertEquals("2", studioEval("document.querySelectorAll('.stats .summary').length"))
        studioEval("document.querySelector('.stats').scrollIntoView()")
        waitStudio("document.querySelector('.stats').getBoundingClientRect().top < innerHeight")
        studioCapture("v17-summary-test")
        studioEval("window.scrollTo(0,0)")
        waitStudio("window.scrollY === 0")
        studioCapture("v17-top-test")
    }
    private fun capture(name: String) {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val folder=File(context.getExternalFilesDir(null),"ui-tests").apply { mkdirs() }
        File(folder,name).outputStream().use { compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it) }
    }
}
