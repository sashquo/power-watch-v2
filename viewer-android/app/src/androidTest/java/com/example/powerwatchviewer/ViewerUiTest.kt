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
        compose.onNodeWithText("Твоя розетка. Твої дані.").assertIsDisplayed()
        compose.onNodeWithText("Під’єднатись").assertExists()
        compose.onNodeWithText("Зараз").assertDoesNotExist()
    }
    @Test fun lostTelemetryShowsUnknownAndUnavailablePlan() {
        compose.setContent { PowerTheme { ViewerScreen(ViewerState(connected=true),null) } }
        waitStudio()
        assertEquals("Немає даних", studioEval("document.querySelector('.status').textContent"))
        assertEquals("Графік недоступний", studioEval("document.querySelector('.eta').textContent"))
        assertEquals("—", studioEval("document.querySelector('.battery strong').textContent"))
        assertEquals("0", studioEval("document.querySelectorAll('.events,.stats,.row,.chg,.instrument').length"))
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
        assertEquals("Графік недоступний", studioEval("document.querySelector('.eta').textContent"))
        assertEquals("5", studioEval("document.querySelectorAll('.palettes button').length"))
        assertEquals("true", studioEval("document.documentElement.scrollWidth <= innerWidth"))
        val text = studioEval("document.querySelector('.app').innerText")
        listOf("TEST location", "Історія", "Статистика", "Налаштування").forEach { assertFalse(text.contains(it)) }
        studioEval("document.querySelector('footer').scrollIntoView()")
        waitStudio("document.querySelector('footer').getBoundingClientRect().bottom <= innerHeight + 1")
        capture("v17-readings-large.png")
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
                Column(Modifier.fillMaxSize()) {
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
        capture("v17-summary-test.png")
        studioEval("window.scrollTo(0,0)")
        waitStudio("window.scrollY === 0")
        capture("v17-top-test.png")
    }
    private fun capture(name: String) {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val folder=File(context.getExternalFilesDir(null),"ui-tests").apply { mkdirs() }
        File(folder,name).outputStream().use { compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it) }
    }
}
