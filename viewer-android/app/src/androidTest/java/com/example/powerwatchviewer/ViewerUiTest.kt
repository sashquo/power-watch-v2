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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
    @Test fun dailyChartTapSelectsTheCorrectDayAndOpensItsDetails() {
        var selected:String?=null
        val days=(2 downTo 0).map {offset->JSONObject().put("date_local",LocalDate.now(Kyiv).minusDays(offset.toLong()).toString()).put("actual_outage_minutes",if(offset==1)60 else 0)}
        compose.setContent {PowerTheme {androidx.compose.material3.Surface(color=Ink) {Column {DurationChart(days) {selected=it}}}}}
        compose.onNode(hasContentDescription("Вчора",substring=true)).performTouchInput {click(androidx.compose.ui.geometry.Offset(width*.5f,height*.5f))}
        compose.onNodeWithText("1 год 0 хв").assertExists()
        compose.onNodeWithText("Деталі дня").performClick()
        compose.runOnIdle {assertEquals(LocalDate.now(Kyiv).minusDays(1).toString(),selected)}
    }
    @Test fun forecastNavigationStartsWithTodayEvenAfterAnotherDayWasSelected() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val model=ViewerModel(context.applicationContext as android.app.Application)
        model.selectDate(LocalDate.now(Kyiv).plusDays(1).toString())
        val days=org.json.JSONArray().put(JSONObject().put("date_local",today())).put(JSONObject().put("date_local",LocalDate.now(Kyiv).plusDays(1).toString()))
        compose.setContent {val state by model.state.collectAsState();PowerTheme {ViewerScreen(state.copy(connected=true,schedule=JSONObject().put("days",days)),model,"history")}}
        compose.onNodeWithContentDescription("Назад").performClick();compose.onNode(hasText("План і факт") or hasContentDescription("План і факт")).performScrollTo().performClick()
        compose.runOnIdle {assertEquals(today(),model.state.value.selectedDate)}
        compose.onNodeWithText("Сьогодні").assertIsDisplayed()
    }
    @Test fun intervalDetailsUseBottomSheetWithHumanTimesAndKeepUnknownHonest() {
        val day=LocalDate.now(Kyiv).minusDays(1);val start=day.atTime(9,0).atZone(Kyiv).toInstant();val end=start.plusSeconds(7200)
        val data=JSONObject().put("date_local",day.toString()).put("schedule_state","ScheduleApplies")
        val item=JSONObject().put("state","POWER_OFF").put("start",start.toString()).put("end",end.toString())
        compose.setContent {PowerTheme {androidx.compose.material3.Surface(color=Ink,contentColor=androidx.compose.ui.graphics.Color.White) {Column(Modifier.fillMaxSize()) {Text("ТЕСТОВІ ДАНІ · UI test",color=androidx.compose.ui.graphics.Color.White,modifier=Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFF49305E)).padding(4.dp));IntervalDetails(data,item,false,{})}}}}
        compose.onNodeWithText("Світла немає").assertExists();compose.onAllNodesWithText("09:00").onFirst().assertExists();compose.onAllNodesWithText("11:00").onFirst().assertExists()
        compose.mainClock.advanceTimeBy(1200);compose.waitForIdle()
        compose.onNodeWithText("2 год 0 хв").assertIsDisplayed();compose.onNodeWithText("Зрозуміло").assertIsDisplayed()
        val folder=File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),"ui-tests").apply {mkdirs()}
        File(folder,"interval-sheet-032-test.png").outputStream().use {compose.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)}
    }
    @Test fun comparisonShowsSignedMinuteDifferencesAndKeepsDurationDetailsAccessible() {
        val at=LocalDate.now(Kyiv).atTime(9,0).atZone(Kyiv).toInstant()
        val w=JSONObject().put("id","TEST").put("status","complete").put("planned_start",at.toString()).put("planned_end",at.plusSeconds(7200).toString()).put("actual_start",at.plusSeconds(420).toString()).put("actual_end",at.plusSeconds(6900).toString()).put("start_delta_minutes",7).put("end_delta_minutes",-5).put("duration_delta_minutes",-12).put("measured_minutes",108)
        val data=JSONObject().put("comparison",JSONObject().put("basis","current").put("windows",org.json.JSONArray().put(w)))
        compose.setContent {PowerTheme {androidx.compose.material3.Surface(color=Ink,contentColor=androidx.compose.ui.graphics.Color.White) {Column(Modifier.fillMaxSize().padding(16.dp)) {Text("ТЕСТОВІ ДАНІ · UI test",color=androidx.compose.ui.graphics.Color.White,modifier=Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFF49305E)).padding(4.dp),style=androidx.compose.material3.MaterialTheme.typography.labelSmall);PlanComparison(data)}}}}
        compose.onNodeWithText("Вимкнули на 7 хв пізніше").assertExists();compose.onNodeWithText("Дали на 5 хв раніше").assertExists()
        capture("comparison-032-test.png")
        compose.onNodeWithText("Тривалість і деталі").performClick();compose.onNodeWithText("1 год 48 хв").assertExists()
    }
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
    @Test fun repeatedNotificationToSameScreenChangesCurrentTab() {
        val request=mutableLongStateOf(1L)
        compose.setContent { PowerTheme { ViewerScreen(ViewerState(connected=true),null,"today",request.longValue) } }
        compose.onNodeWithContentDescription("Налаштування").performClick();compose.onNodeWithText("Історія").performScrollTo().performClick()
        compose.onNodeWithText("Без світла").assertExists()
        compose.runOnIdle { request.longValue++ }
        compose.onNodeWithText("Немає даних").assertExists()
        compose.onNodeWithContentDescription("Налаштування").performClick()
        compose.onNodeWithText("Приватність і сесія").performScrollTo().assertExists()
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
    @Test fun timelineAndStatisticsRenderFromExplicitTestFixture() {
        val start=LocalDate.now(Kyiv).atStartOfDay(Kyiv).toInstant();val end=LocalDate.now(Kyiv).plusDays(1).atStartOfDay(Kyiv).toInstant()
        val t=JSONObject().put("date_local",today()).put("start",start.toString()).put("end",end.toString()).put("schedule_state","UNAVAILABLE")
            .put("segments",org.json.JSONArray().put(JSONObject().put("start",start.toString()).put("end",start.plusSeconds(3600).toString()).put("state","POWER_OFF").put("confidence","inferred")).put(JSONObject().put("start",start.plusSeconds(3600).toString()).put("end",end.toString()).put("state","UNKNOWN").put("confidence","unknown")))
            .put("actual_outage_minutes",60).put("observed_minutes",60).put("unknown_minutes",120).put("outage_count",1).put("longest_outage_minutes",60)
        compose.setContent { PowerTheme { Column(Modifier.fillMaxSize()) { Text("ТЕСТОВІ ДАНІ · UI test",color=androidx.compose.ui.graphics.Color.White,modifier=Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFF49305E)).padding(4.dp),style=androidx.compose.material3.MaterialTheme.typography.labelSmall);Box(Modifier.weight(1f)){ViewerScreen(ViewerState(connected=true,timeline=t),null)} } } }
        compose.onNodeWithContentDescription("Налаштування").performClick();compose.onNodeWithText("Історія").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Обрати день").performClick();compose.onNodeWithText("Дані та журнал").performScrollTo().performClick()
        compose.onNodeWithText("Найдовший запис").assertExists()
        compose.onNodeWithText("Без даних не означає без світла.").assertExists()
        capture("test-timeline.png")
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
        compose.onNodeWithContentDescription("Налаштування").performClick()
        compose.onNodeWithText("Адреса та черга").performScrollTo().performClick()
        compose.onNodeWithText("Змінити адресу").performScrollTo().performClick()
        compose.onNodeWithText("Вулиця в Києві").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Обрати чергу вручну").performScrollTo().performClick()
        compose.onNodeWithText("Зберегти чергу").performScrollTo().assertIsDisplayed()
        capture("large-font-location.png")
    }
    @Test fun plannedFixtureShowsNextOutageCountdownAndSeparateLanes() {
        val now=java.time.Instant.now();val day=LocalDate.now(Kyiv)
        val start=day.atStartOfDay(Kyiv).toInstant();val end=day.plusDays(1).atStartOfDay(Kyiv).toInstant()
        val slot=JSONObject().put("status","ScheduleApplies").put("source","YASNO").put("start_utc",now.plusSeconds(1800).toString()).put("end_utc",now.plusSeconds(7200).toString())
        val t=JSONObject().put("date_local",today()).put("start",start.toString()).put("end",end.toString()).put("schedule_state","ScheduleApplies").put("planned",org.json.JSONArray().put(slot)).put("segments",org.json.JSONArray().put(JSONObject().put("start",start.toString()).put("end",now.toString()).put("state","POWER_ON").put("confidence","inferred")).put(JSONObject().put("start",now.toString()).put("end",end.toString()).put("state","UNKNOWN").put("confidence","unknown")))
        t.put("schedule_checked_at",now.toString()).put("schedule_fetched_at",now.toString()).put("schedule_verified",true)
        val device=JSONObject().put("device_id","TEST").put("effective_state","POWER_ON").put("last_observed_at",now.toString())
        val s=ViewerState(connected=true,deviceId="TEST",location="TEST location",status=JSONObject().put("devices",org.json.JSONArray().put(device)),timeline=t,schedule=JSONObject().put("state","FRESH").put("fetched_at",now.toString()).put("days",org.json.JSONArray().put(JSONObject().put("date_local",today()).put("status","ScheduleApplies")).put(JSONObject().put("date_local",day.plusDays(1).toString()).put("status","ScheduleApplies"))).put("slots",org.json.JSONArray().put(slot)))
        compose.setContent { PowerTheme { Column(Modifier.fillMaxSize()) { Text("ТЕСТОВІ ДАНІ · UI test",color=androidx.compose.ui.graphics.Color.White,modifier=Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFF49305E)).padding(4.dp),style=androidx.compose.material3.MaterialTheme.typography.labelSmall);Box(Modifier.weight(1f)){ViewerScreen(s,null)} } } }
        compose.onAllNodesWithContentDescription("Світло є",substring=true).onFirst().assertExists()
        compose.onNodeWithText("30 хв").assertIsDisplayed();compose.onNodeWithText("До вимкнення").assertExists()
        compose.onNodeWithContentDescription("План і факт").performScrollTo().assertIsDisplayed()
        capture("dashboard-032-test.png")
        compose.onAllNodesWithContentDescription("Світло є",substring=true).onFirst().performScrollTo()
        capture("dashboard-032-top-test.png")
    }
    @Test fun historyKeepsMissingDaysAndCoverageBehindExplicitControls() {
        val days=org.json.JSONArray()
        for(offset in 6 downTo 0) days.put(JSONObject().put("date_local",LocalDate.now(Kyiv).minusDays(offset.toLong()).toString()).put("actual_outage_minutes",if(offset>1) JSONObject.NULL else 0).put("observed_minutes",if(offset>1) 0 else 60))
        val analytics=JSONObject().put("days",days).put("totals",JSONObject().put("actual_outage_minutes",0).put("unknown_minutes",5000).put("observed_minutes",120).put("outage_count",0))
        compose.setContent { PowerTheme { Column(Modifier.fillMaxSize()) { Text("ТЕСТОВІ ДАНІ · UI test",color=androidx.compose.ui.graphics.Color.White,modifier=Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFF49305E)).padding(4.dp),style=androidx.compose.material3.MaterialTheme.typography.labelSmall);Box(Modifier.weight(1f)){ViewerScreen(ViewerState(connected=true,analytics=analytics),null,"history")} } } }
        compose.onNodeWithText("0 хв").assertExists();compose.onNodeWithText("Неповні вимірювання").assertExists()
        capture("history-032-test.png")
        for(offset in 6 downTo 2)compose.onNodeWithContentDescription(dayLabel(LocalDate.now(Kyiv).minusDays(offset.toLong()).toString())+": факт —, графік —").assertExists()
        compose.onNodeWithContentDescription("Деталі статистики").performClick()
        compose.onNodeWithText("Час без даних").assertExists()
    }
    private fun capture(name: String) {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val folder=File(context.getExternalFilesDir(null),"ui-tests").apply { mkdirs() }
        File(folder,name).outputStream().use { compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it) }
    }
}

