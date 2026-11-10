package com.example.powerwatchviewer

import android.Manifest
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate

class CockpitTest {
    @get:Rule val compose=createComposeRule()
    @get:Rule val permission=GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    private fun fixture(state: String="POWER_ON",stale: Boolean=false): ViewerState {
        val now=Instant.now();val date=LocalDate.now(Kyiv);val start=date.atStartOfDay(Kyiv).toInstant();val end=date.plusDays(1).atStartOfDay(Kyiv).toInstant()
        fun slot(a: Instant,b: Instant)=JSONObject().put("start_utc",a.toString()).put("end_utc",b.toString()).put("status","ScheduleApplies")
        val plan=JSONArray().put(slot(start,start.plusSeconds(6300))).put(slot(start.plusSeconds(39600),start.plusSeconds(73800)))
        val schedule=JSONObject().put("state",if(stale)"STALE" else "FRESH").put("fetched_at",now.toString()).put("days",JSONArray().put(JSONObject().put("date_local",date.toString()).put("status","ScheduleApplies")).put(JSONObject().put("date_local",date.plusDays(1).toString()).put("status","ScheduleApplies"))).put("slots",JSONArray(plan.toString()).put(slot(end.plusSeconds(3600),end.plusSeconds(10800))))
        val actual=JSONArray().put(JSONObject().put("start",start.toString()).put("end",now.minusSeconds(60).toString()).put("state","POWER_ON")).put(JSONObject().put("start",now.minusSeconds(60).toString()).put("end",end.toString()).put("state","UNKNOWN"))
        val day=JSONObject().put("date_local",date.toString()).put("start",start.toString()).put("end",end.toString()).put("planned",plan).put("segments",actual).put("day_status","ScheduleApplies").put("schedule_state",if(stale)"STALE" else "ScheduleApplies").put("schedule_verified",!stale).put("schedule_checked_at",now.toString()).put("observed_minutes",60).put("actual_outage_minutes",0).put("unknown_minutes",5)
        val before=JSONObject().put("status","ScheduleApplies").put("slots",JSONArray().put(slot(start.plusSeconds(39600),start.plusSeconds(66600))))
        val after=JSONObject().put("status","ScheduleApplies").put("slots",JSONArray().put(slot(start.plusSeconds(39600),start.plusSeconds(73800))))
        val change=JSONObject().put("id","TEST-update4").put("detected_at",now.toString()).put("days",JSONArray().put(JSONObject().put("date_local",date.toString()).put("comparable",true).put("delta_minutes",120).put("before",before).put("after",after).put("changes",JSONArray().put(JSONObject().put("type","shift").put("end_delta_minutes",120))).put("added_off",JSONArray().put(slot(start.plusSeconds(66600),start.plusSeconds(73800))))))
        val device=JSONObject().put("device_id","TEST").put("effective_state",state).put("last_observed_at",now.minusSeconds(if(stale)3600 else 60).toString())
        return ViewerState(connected=true,deviceId="TEST",status=JSONObject().put("devices",JSONArray().put(device)),location="TEST · Київ",timeline=day,schedule=schedule,changes=listOf(change),analytics=JSONObject().put("days",JSONArray().put(day)).put("totals",JSONObject().put("actual_outage_minutes",0)),offline=stale)
    }
    private fun show(s: ViewerState=fixture(),tab: String="today",width: Int=393,font: Float=1f) {compose.setContent {val d=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(d.density,font)){PowerTheme {Column(Modifier.requiredWidth(width.dp).fillMaxHeight()){Text("TEST · 0.9.0 · ДЕМО",modifier=Modifier.fillMaxWidth().background(Color(0xFF39465B)),color=Color.White,style=MaterialTheme.typography.labelSmall);Box(Modifier.weight(1f)){ViewerScreen(s,null,tab)}}}}}}
    @Test fun mainHasThreeDestinationsAndSettingsRetainsPush() {
        show();compose.onNodeWithText("Зараз").assertIsDisplayed();compose.onNodeWithText("Зміни").assertIsDisplayed();compose.onNodeWithText("Аналітика").assertIsDisplayed()
        compose.onNodeWithContentDescription("Інші розділи").assertDoesNotExist();compose.onNodeWithText("Більше про цей день").assertDoesNotExist()
        capture("090-regression-main-393-test.png")
        compose.onNodeWithContentDescription("Налаштування").performClick();compose.onNodeWithText("Сповіщення").performClick();compose.onNodeWithText("Тестовий push").assertExists();compose.onNodeWithContentDescription("Назад").performClick();compose.onNodeWithText("Адреса та черга").assertExists()
    }
    @Test fun compactOffAndLargeTypeKeepTimelineAndControlsReachable() {
        show(fixture("POWER_OFF"),width=320,font=1.5f);compose.onAllNodesWithText("Світла немає").onFirst().assertIsDisplayed();capture("090-regression-off-320-large-test.png")
        compose.onNodeWithContentDescription("Обрати день").performClick();compose.onNodeWithText("План і факт").performScrollTo().performClick();compose.onNodeWithText("Ніч 00–06").performScrollTo().performClick();capture("090-regression-night-320-test.png")
        compose.onNodeWithText("Точні інтервали").performScrollTo().performClick();compose.onNodeWithText("00:00 → 01:45").performScrollTo().assertIsDisplayed();capture("090-regression-exact-intervals-test.png")
        compose.onNodeWithText("00:00 → 01:45").performClick();compose.onNodeWithText("За графіком · світла немає").assertIsDisplayed();capture("090-regression-interval-details-test.png")
    }
    @Test fun changeShowsImpactAndBeforeAfterWithoutHiddenMenu() {
        show(tab="changes",width=480);compose.onAllNodesWithText("+2 год 0 хв").onLast().assertExists();compose.onNodeWithText("Було").assertDoesNotExist();compose.onNodeWithText("Стало").assertDoesNotExist();capture("090-regression-changes-480-test.png")
        compose.onNodeWithContentDescription("Деталі зміни").performScrollTo().performClick();compose.onNodeWithText("Було").assertExists();compose.onNodeWithText("Стало").assertExists();capture("090-regression-change-details-test.png")
    }
    @Test fun offlineUnknownNeverDisplaysDirectionalCountdown() {
        show(fixture(stale=true));compose.onAllNodesWithText("Поки невідомо").onFirst().assertIsDisplayed();compose.onNodeWithText("До відключення за графіком").assertDoesNotExist();compose.onNodeWithText("Офлайн · збережені дані").assertExists();capture("090-regression-unknown-offline-test.png")
    }
    @Test fun analyticsKeepsDailyTracksAndDetailedJournal() {
        show(tab="history");compose.onNodeWithContentDescription("Деталі статистики").assertExists();compose.onNodeWithContentDescription("Обрати день").performClick();compose.onNodeWithText("Дані та журнал").performScrollTo().performClick();compose.onNodeWithText("Планово без світла").assertExists();capture("090-regression-analytics-details-test.png")
    }
    @Test fun shortOutageHasReadableExternalBoundsAndDetails() {
        val s=fixture();val day=JSONObject(s.timeline.toString());val start=Instant.parse(day.getString("start"))
        day.put("planned",JSONArray().put(JSONObject().put("start_utc",start.plusSeconds(900).toString()).put("end_utc",start.plusSeconds(1800).toString()).put("status","ScheduleApplies")))
        show(s.copy(timeline=day),width=320,font=1.5f)
        compose.onNodeWithContentDescription("Обрати день").performClick();compose.onNodeWithText("План і факт").performScrollTo().performClick();compose.onNodeWithText("24 год").performScrollTo().performClick()
        compose.onNodeWithText("Лише відключення").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Показати всі інтервали").performScrollTo().performClick()
        compose.onNodeWithText("00:15").performScrollTo().assertIsDisplayed();capture("090-regression-short-window-test.png")
        compose.onNodeWithContentDescription("План: Світла немає, 00:15–00:30").performScrollTo().performClick();compose.onNodeWithText("За графіком · світла немає").assertIsDisplayed();capture("090-regression-short-detail-test.png")
    }
    @Test fun historicalActualStatisticsAreVisibleWithoutOpeningDetails() {
        val s=fixture();val date=LocalDate.now(Kyiv).minusDays(1)
        val day=JSONObject(s.timeline.toString()).put("date_local",date.toString()).put("start",date.atStartOfDay(Kyiv).toInstant().toString()).put("end",date.plusDays(1).atStartOfDay(Kyiv).toInstant().toString()).put("actual_on_minutes",60).put("actual_outage_minutes",105).put("observed_minutes",165).put("unknown_minutes",1275).put("outage_count",1).put("longest_outage_minutes",105)
        show(s.copy(analytics=JSONObject().put("days",JSONArray().put(day)).put("totals",JSONObject().put("actual_outage_minutes",105)),timeline=day,selectedDate=date.toString()),tab="history")
        compose.onAllNodesWithText("≥1:45").onLast().performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Неповні вимірювання").assertExists()
        capture("090-regression-daily-statistics-test.png");compose.onNodeWithText("Вчора").performScrollTo().performClick();compose.onNodeWithText("Фактично").assertExists();compose.onNodeWithText("Без даних · 21 год 15 хв").assertExists()
    }
    @Test fun staleHeroHasNoContradictorySavedForecast() {
        val s=fixture("POWER_OFF",stale=true);val now=Instant.now();val end=now.plusSeconds(1800)
        s.status!!.getJSONArray("devices").getJSONObject(0).put("last_observed_at",now.toString())
        s.schedule!!.put("slots",JSONArray().put(JSONObject().put("status","ScheduleApplies").put("start_utc",now.minusSeconds(600).toString()).put("end_utc",end.toString())))
        show(s);compose.onNodeWithText("Час повернення невідомий").assertExists()
        compose.onNodeWithText("Збережений план · "+friendlyTime(end.toString())).assertDoesNotExist()
        capture("090-regression-stale-hero-test.png")
        compose.onNodeWithContentDescription("Джерела та актуальність").performClick();compose.onNodeWithText("Лише збережений графік").assertExists();capture("090-regression-sources-test.png")
    }
    @Test fun calendarUsesTheSharedDayScreen() {
        show();compose.onNodeWithContentDescription("Обрати день").performClick()
        capture("090-regression-day-story-test.png")
        compose.onNodeWithText("Сьогодні").performClick();compose.onNodeWithText("Обрати").assertIsDisplayed();compose.onNodeWithText("Назад").performClick()
        compose.onNodeWithText("Перебіг дня").assertExists()
    }
    @Test fun sevenDayAnalyticsLabelsMissingDataAndComparesOnlyCompleteDays() {
        val s=fixture();val date=LocalDate.now(Kyiv)
        fun measured(d: LocalDate,off: Int?): JSONObject {
            val start=d.atStartOfDay(Kyiv).toInstant();val end=d.plusDays(1).atStartOfDay(Kyiv).toInstant()
            val duration=(end.toEpochMilli()-start.toEpochMilli())/60000
            return JSONObject().put("date_local",d.toString()).put("start",start.toString()).put("end",end.toString())
                .put("actual_outage_minutes",off?:JSONObject.NULL).put("actual_on_minutes",off?.let {duration-it}?:JSONObject.NULL)
                .put("observed_minutes",if(off==null)0 else duration).put("unknown_minutes",if(off==null)duration else 0)
        }
        val days=JSONArray();for(offset in 6 downTo 0)days.put(measured(date.minusDays(offset.toLong()),if(offset==0)null else (6-offset)*30))
        val previous=JSONArray();for(offset in 13 downTo 7)previous.put(measured(date.minusDays(offset.toLong()),60))
        show(s.copy(analytics=JSONObject().put("days",days).put("totals",JSONObject().put("actual_outage_minutes",450)),previousAnalytics=JSONObject().put("days",previous)),tab="history",width=393)
        compose.onNodeWithText("+15 хв / день").assertExists()
        compose.onNodeWithText("0–24 год").assertExists()
        compose.onNodeWithContentDescription("Сьогодні: факт —, графік —").assertExists()
        compose.onAllNodesWithText("Графік").onFirst().assertExists()
        capture("090-regression-week-trend-test.png")
    }
    private fun capture(name: String){
        compose.waitForIdle()
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.waitForIdle(100,2000)
        android.os.SystemClock.sleep(300) // Allow the separate Android window to reach the compositor.
        val dir=File(instrumentation.targetContext.getExternalFilesDir(null),"ui-tests").apply{mkdirs()}
        // A modal has its own Android window; capture the compositor so QA sees it too.
        val bitmap=if(compose.onAllNodes(isRoot()).fetchSemanticsNodes().size>1)instrumentation.uiAutomation.takeScreenshot() else compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir,name).outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
    }
}

