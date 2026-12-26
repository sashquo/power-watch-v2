package com.example.powerwatchviewer
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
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
        compose.onNodeWithText("Немає даних").assertIsDisplayed()
        compose.onNodeWithText("Стан не підтверджено").assertExists()
        compose.onNodeWithText("Графік очікується").assertExists()
    }
    @Test fun historyShowsOnlyTransitionsFromTheSelectedSensor() {
        val now = java.time.Instant.now()
        fun reading(device: String, kind: String, power: String, at: java.time.Instant) =
            JSONObject().put("device_id", device).put("kind", kind).put("state", power).put("observed_at", at.toString())
        val history = listOf(
            reading("A", "transition", "POWER_OFF", now.minusSeconds(60)),
            reading("A", "heartbeat", "POWER_ON", now.minusSeconds(30)),
            reading("B", "transition", "POWER_ON", now)
        )
        compose.setContent { ViewerScreen(ViewerState(connected = true, deviceId = "A", events = history), null) }
        compose.onNodeWithText("Історія").performScrollTo().performClick()
        compose.onNodeWithText("Історія сенсора").assertIsDisplayed()
        compose.onNodeWithText("Світла немає").assertIsDisplayed()
        compose.onNodeWithText("Світло є").assertDoesNotExist()
        compose.onNodeWithText("Статистика").assertDoesNotExist()
    }
    @Test fun repeatedNotificationToSameScreenChangesCurrentTab() {
        val request=mutableLongStateOf(1L)
        compose.setContent { PowerTheme { ViewerScreen(ViewerState(connected=true),null,"today",request.longValue) } }
        compose.onNodeWithText("Історія").performScrollTo().performClick()
        compose.onNodeWithText("Історія сенсора").assertIsDisplayed()
        compose.runOnIdle { request.longValue++ }
        compose.onNodeWithText("Немає даних").assertExists()
        compose.onNodeWithText("Історія").performScrollTo().performClick()
        compose.onNodeWithText("Історія сенсора").assertIsDisplayed()
        compose.onNodeWithText("Статистика").assertDoesNotExist()
        compose.runOnIdle { request.longValue++ }
        compose.onNodeWithText("Немає даних").assertExists()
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
        compose.onNodeWithText("Немає даних").assertExists()
        compose.onNodeWithText("Стан не підтверджено").assertExists()
        compose.onNodeWithContentDescription("Налаштування").assertDoesNotExist()
        compose.onNodeWithText("Історія").performScrollTo().performClick()
        compose.onNodeWithText("Історія сенсора").assertIsDisplayed()
        compose.onNodeWithText("Статистика").assertDoesNotExist()
        capture("sensor-history-large.png")
    }
    @Test fun plannedFixtureShowsNextOutageCountdownOnHome() {
        val now=java.time.Instant.now();val day=LocalDate.now(Kyiv)
        val start=day.atStartOfDay(Kyiv).toInstant();val end=day.plusDays(1).atStartOfDay(Kyiv).toInstant()
        val slot=JSONObject().put("status","ScheduleApplies").put("source","YASNO").put("start_utc",now.plusSeconds(1800).toString()).put("end_utc",now.plusSeconds(7200).toString())
        val t=JSONObject().put("date_local",today()).put("start",start.toString()).put("end",end.toString()).put("schedule_state","ScheduleApplies").put("planned",org.json.JSONArray().put(slot)).put("segments",org.json.JSONArray().put(JSONObject().put("start",start.toString()).put("end",now.toString()).put("state","POWER_ON").put("confidence","inferred")).put(JSONObject().put("start",now.toString()).put("end",end.toString()).put("state","UNKNOWN").put("confidence","unknown")))
        t.put("schedule_checked_at",now.toString()).put("schedule_fetched_at",now.toString()).put("schedule_verified",true)
        val device=JSONObject().put("device_id","TEST").put("effective_state","POWER_ON").put("last_observed_at",now.toString())
        val s=ViewerState(connected=true,deviceId="TEST",location="TEST location",status=JSONObject().put("devices",org.json.JSONArray().put(device)),timeline=t,schedule=JSONObject().put("state","FRESH").put("fetched_at",now.toString()).put("days",org.json.JSONArray().put(JSONObject().put("date_local",today()).put("status","ScheduleApplies")).put(JSONObject().put("date_local",day.plusDays(1).toString()).put("status","ScheduleApplies"))).put("slots",org.json.JSONArray().put(slot)))
        compose.setContent { PowerTheme { Column(Modifier.fillMaxSize()) { Text("ТЕСТОВІ ДАНІ · UI test",color=androidx.compose.ui.graphics.Color.White,modifier=Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFF49305E)).padding(4.dp),style=androidx.compose.material3.MaterialTheme.typography.labelSmall);Box(Modifier.weight(1f)){ViewerScreen(s,null)} } } }
        compose.onAllNodesWithContentDescription("Світло є",substring=true).onFirst().assertExists()
        compose.onNodeWithText("30 хв").assertIsDisplayed();compose.onNodeWithText("До вимкнення за графіком").assertExists()
        compose.onNodeWithText("Підсумок дня").performScrollTo().assertIsDisplayed()
        capture("dashboard-032-test.png")
        compose.onAllNodesWithContentDescription("Світло є",substring=true).onFirst().performScrollTo()
        capture("dashboard-032-top-test.png")
    }
    private fun capture(name: String) {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val folder=File(context.getExternalFilesDir(null),"ui-tests").apply { mkdirs() }
        File(folder,name).outputStream().use { compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it) }
    }
}

