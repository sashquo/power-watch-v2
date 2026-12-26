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
        val change=JSONObject().put("id","TEST-update4").put("group","TEST").put("detected_at",now.toString()).put("days",JSONArray().put(JSONObject().put("date_local",date.toString()).put("comparable",true).put("delta_minutes",120).put("before",before).put("after",after).put("changes",JSONArray().put(JSONObject().put("type","shift").put("end_delta_minutes",120))).put("added_off",JSONArray().put(slot(start.plusSeconds(66600),start.plusSeconds(73800))))))
        val device=JSONObject().put("device_id","TEST").put("effective_state",state).put("last_observed_at",now.minusSeconds(if(stale)3600 else 60).toString())
        return ViewerState(connected=true,deviceId="TEST",group="TEST",status=JSONObject().put("devices",JSONArray().put(device)),location="TEST · Київ",timeline=day,schedule=schedule,changes=listOf(change),offline=stale)
    }
    private fun show(s: ViewerState=fixture(),width: Int=393,font: Float=1f) {compose.setContent {val d=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(d.density,font)){PowerTheme {Column(Modifier.requiredWidth(width.dp).fillMaxHeight()){Text("TEST · ${BuildConfig.VERSION_NAME} · ДЕМО",modifier=Modifier.fillMaxWidth().background(Color(0xFF39465B)),color=Color.White,style=MaterialTheme.typography.labelSmall);Box(Modifier.weight(1f)){ViewerScreen(s,null)}}}}}}
    @Test fun mainKeepsMeasuredIntervalsWithoutHistoryOrAnalyticsNavigation() {
        show();compose.onNodeWithContentDescription("Налаштування").assertDoesNotExist();compose.onNodeWithText("Зміни").assertDoesNotExist();compose.onNodeWithText("Аналітика").assertDoesNotExist()
        compose.onNodeWithContentDescription("Інші розділи").assertDoesNotExist();compose.onNodeWithText("Більше про цей день").assertDoesNotExist()
        capture("090-regression-main-393-test.png")
        compose.onNodeWithText("Дані сенсора").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Історія").assertDoesNotExist()
        compose.onNodeWithText("Історія сенсора").assertDoesNotExist()
        compose.onNodeWithText("Статистика").assertDoesNotExist()
    }
    @Test fun compactOffAndLargeTypeKeepTimelineAndControlsReachable() {
        show(fixture("POWER_OFF"),width=320,font=1.5f);compose.onNodeWithText("Світла немає").assertIsDisplayed();capture("090-regression-off-320-large-test.png")
        compose.onNodeWithContentDescription("Добовий циферблат", substring = true).assertExists()
        compose.onNodeWithText("Підсумок дня").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Точні інтервали").assertDoesNotExist()
    }
    @Test fun confirmedRevisionAppearsOnDashboardWithoutAnArchiveRoute() {
        show(width=480)
        compose.onNodeWithText("Графік").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Зміни графіка").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Більше без світла").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("+2 год 0 хв").assertExists()
        compose.onNodeWithText("Усі").assertDoesNotExist()
        compose.onNodeWithText("Архів графіка").assertDoesNotExist()
        compose.onNodeWithText("Стало").performScrollTo().assertIsDisplayed()
        capture("dashboard-change-480-test.png")
    }
    @Test fun offlineUnknownNeverDisplaysDirectionalCountdown() {
        show(fixture(stale=true));compose.onNodeWithText("Немає даних").assertIsDisplayed();compose.onNodeWithText("До вимкнення за графіком").assertDoesNotExist();compose.onNodeWithText("Офлайн · збережені дані").assertExists();capture("090-regression-unknown-offline-test.png")
    }
    @Test fun staleHeroHasNoContradictorySavedForecast() {
        val s=fixture("POWER_OFF",stale=true);val now=Instant.now();val end=now.plusSeconds(1800)
        s.status!!.getJSONArray("devices").getJSONObject(0).put("last_observed_at",now.toString())
        s.schedule!!.put("slots",JSONArray().put(JSONObject().put("status","ScheduleApplies").put("start_utc",now.minusSeconds(600).toString()).put("end_utc",end.toString())))
        show(s);compose.onNodeWithText("Світла немає").assertIsDisplayed();compose.onNodeWithText("До відновлення за графіком").assertDoesNotExist()
        compose.onNodeWithText("Збережений план · "+friendlyTime(end.toString())).assertDoesNotExist()
        capture("090-regression-stale-hero-test.png")
        compose.onAllNodesWithText("Збережений графік").onFirst().performScrollTo().assertIsDisplayed()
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

