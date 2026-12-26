package com.example.powerwatchviewer

import android.Manifest
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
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
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate

class DaylightTest {
    @get:Rule val compose=createComposeRule()
    @get:Rule val permission=GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    private fun scenario(late: Boolean=true): ViewerState {
        val now=System.currentTimeMillis();val date=LocalDate.now(Kyiv);val start=date.atStartOfDay(Kyiv).toInstant().toEpochMilli();val end=date.plusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()
        val off=maxOf(start+60000,now-90*60000);val observed=now-1000;val deadline=now+if(late)-60000 else 15*60000
        fun iso(n: Long)=Instant.ofEpochMilli(n).toString()
        fun segment(a: Long,b: Long,state: String)=JSONObject().put("start",iso(a)).put("end",iso(b)).put("state",state)
        fun slot(a: Long,b: Long)=JSONObject().put("start_utc",iso(a)).put("end_utc",iso(b)).put("status","ScheduleApplies")
        val plan=JSONArray().put(slot(off+60000,deadline)).put(slot(now+3*3600000,now+5*3600000))
        val day=JSONObject().put("date_local",date.toString()).put("start",iso(start)).put("end",iso(end)).put("day_status","ScheduleApplies").put("schedule_state","ScheduleApplies").put("schedule_verified",true).put("schedule_checked_at",iso(now)).put("planned",plan)
            .put("segments",JSONArray().put(segment(start,off,"POWER_ON")).put(segment(off,observed,"POWER_OFF")).put(segment(observed,end,"UNKNOWN")))
            .put("actual_on_minutes",(off-start)/60000.0).put("actual_outage_minutes",(observed-off)/60000.0).put("observed_minutes",(observed-start)/60000.0).put("unknown_minutes",1).put("planned_outage_minutes",210)
        val device=JSONObject().put("device_id","TEST").put("last_known_state","POWER_OFF").put("effective_state","POWER_OFF").put("last_observed_at",iso(observed)).put("last_transition_at",iso(off))
        val days=JSONArray();for(n in -1..1)days.put(JSONObject().put("date_local",date.plusDays(n.toLong()).toString()).put("status","ScheduleApplies"))
        return ViewerState(connected=true,deviceId="TEST",location="TEST private location",group="37.1",status=JSONObject().put("sensor_schedule_group","37.1").put("devices",JSONArray().put(device)),timeline=day,schedule=JSONObject().put("group","37.1").put("state","FRESH").put("fetched_at",iso(now)).put("days",days).put("slots",plan))
    }
    private fun show(s: ViewerState,tab: String="today",width: Int=393,font: Float=1f) {
        compose.setContent {val d=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(d.density,font)){PowerTheme {Column(Modifier.requiredWidth(width.dp).fillMaxHeight()){Text("TEST · 0.9.0 · ДЕМО",Modifier.fillMaxWidth().background(Color(0xFF29354A)),color=Color.White);Box(Modifier.weight(1f)){ViewerScreen(s,null,tab)}}}}}
    }
    @Test fun scheduleRendersBeforeTheSensorTimelineArrives() {
        show(scenario(late=false).copy(timeline=null))
        compose.onNodeWithContentDescription("Добовий циферблат", substring=true).assertExists()
        compose.onNodeWithText("Сьогодні ще немає вимірювань").assertExists()
    }

    @Test fun previousGroupArchiveOpensSeparatelyFromChanges() {
        show(scenario().copy(group="38.1"),tab="changes")
        compose.onNodeWithText("Архів графіка").performScrollTo().performClick()
        compose.onAllNodesWithText("Архів графіка").onLast().assertIsDisplayed()
    }

    @Test fun overdueMainShowsTheSignedDelayAndKeepsMeasuredDetailsAccessible() {
        show(scenario());compose.onNodeWithText("Затримка").assertIsDisplayed();compose.onNodeWithText("−1 хв").assertExists()
        compose.onNodeWithText("За графіком о",substring=true).assertExists()
        compose.onNodeWithText("TEST private location").assertDoesNotExist();compose.onNodeWithText("Твій день").assertDoesNotExist();compose.onNodeWithText("Найближча ніч").assertDoesNotExist()
        compose.onNodeWithText("–зараз",substring=true).assertDoesNotExist();compose.onNodeWithText("≥",substring=true).assertDoesNotExist()
        capture("090-regression-main-late-393-test.png")
        compose.onNode(hasText("План і факт") or hasContentDescription("План і факт")).performScrollTo().performClick()
        compose.onNodeWithText("Перебіг дня").performClick()
        compose.onNodeWithText("–зараз",substring=true).assertExists();compose.onNode(hasContentDescription("Факт: Світло є",substring=true)).assertExists()
        compose.onNode(hasContentDescription("Факт: Світла немає",substring=true)).performScrollTo().performClick()
        compose.onAllNodesWithText("Графік").onLast().assertIsDisplayed();compose.onAllNodesWithText("Факт").onLast().assertIsDisplayed();capture("090-regression-actual-graphic-test.png")
        compose.onNodeWithContentDescription("Точний час і джерела").performClick();compose.onNodeWithText("Кінець ще не підтверджено").assertExists()
    }
    @Test fun newPlannedOutageReplacesTheOverdueRestorationOnTheMainDial() {
        val state = scenario()
        val now = Instant.now()
        val slot = state.schedule!!.getJSONArray("slots").getJSONObject(1)
        slot.put("start_utc",now.minusSeconds(30).toString())
        slot.put("end_utc",now.plusSeconds(30*60).toString())
        show(state)
        compose.onNodeWithText("До відновлення за графіком").assertIsDisplayed()
        compose.onNodeWithText("30 хв").assertExists()
        compose.onNodeWithText("Затримка").assertDoesNotExist()
        compose.onNodeWithText("За графіком о",substring=true).assertDoesNotExist()
    }
    @Test fun unavailableSensorDoesNotClaimOverdueOrCurrentMeasuredInterval() {
        val s=scenario();s.status!!.getJSONArray("devices").getJSONObject(0).put("last_observed_at",Instant.now().minusSeconds(16*60).toString())
        show(s);compose.onNodeWithText("Немає даних").assertExists();compose.onNodeWithText("−1 хв").assertDoesNotExist();compose.onNodeWithText("–зараз",substring=true).assertDoesNotExist();capture("090-regression-unknown-test.png")
    }
    @Test fun changeUsesStruckOldBoundaryAndGraphicBeforeAfterWithMetadataOnDemand() {
        val date=LocalDate.now(Kyiv);val start=date.atStartOfDay(Kyiv).toInstant()
        fun slot(min: Int)=JSONObject().put("start_utc",start.plusSeconds(min*60L).toString()).put("end_utc",date.plusDays(1).atStartOfDay(Kyiv).toInstant().toString())
        val before=JSONArray().put(slot(19*60));val after=JSONArray().put(slot(18*60+30))
        val d=JSONObject().put("date_local",date.toString()).put("comparable",true).put("delta_minutes",30).put("before",JSONObject().put("status","ScheduleApplies").put("slots",before)).put("after",JSONObject().put("status","ScheduleApplies").put("slots",after)).put("changes",JSONArray().put(JSONObject().put("type","shift").put("start_delta_minutes",-30).put("duration_delta_minutes",30).put("before",before).put("after",after)))
        val c=JSONObject().put("id","TEST-080").put("source","TEST").put("detected_at",Instant.now().toString()).put("days",JSONArray().put(d))
        show(scenario().copy(changes=listOf(c)),tab="changes",width=480)
        compose.onNodeWithText("19:00  →  18:30").assertExists();compose.onAllNodesWithText("+30 хв").onLast().assertExists();compose.onNodeWithText("Нові години",substring=true).assertDoesNotExist();capture("090-regression-changes-480-test.png")
        compose.onNodeWithContentDescription("Деталі зміни").performClick();compose.onNodeWithText("Було").assertExists();compose.onNodeWithText("Стало").assertExists();capture("090-regression-before-after-test.png")
        compose.onNodeWithContentDescription("Джерела зміни").performClick();compose.onNodeWithText("Джерело").assertExists()
    }
    @Test fun analyticsHasPairedBarsSharedScaleAndTwoTracksForEachDate() {
        val s=scenario();val days=JSONArray();val today=LocalDate.now(Kyiv);var total=0.0
        for(n in 6 downTo 0){val date=today.minusDays(n.toLong());val a=date.atStartOfDay(Kyiv).toInstant();val b=date.plusDays(1).atStartOfDay(Kyiv).toInstant();val length=(b.toEpochMilli()-a.toEpochMilli())/60000.0
            val off=if(n==0)(System.currentTimeMillis()-a.toEpochMilli())/60000*.45 else 240.0+n*55;total+=off
            days.put(JSONObject().put("date_local",date.toString()).put("start",a.toString()).put("end",b.toString()).put("actual_outage_minutes",off).put("actual_on_minutes",if(n==0)0 else length-off).put("observed_minutes",if(n==0)off else length).put("unknown_minutes",if(n==0)5 else 0).put("planned_outage_minutes",if(n==3)JSONObject.NULL else 300+n*40))
        }
        show(s.copy(analytics=JSONObject().put("days",days).put("totals",JSONObject().put("actual_outage_minutes",total))),tab="history")
        compose.onNodeWithText("0–24 год").assertExists();compose.onAllNodesWithText("Графік").onFirst().assertExists();compose.onNode(hasContentDescription("Вчора: факт",substring=true)).assertExists()
        capture("090-regression-analytics-393-test.png")
        compose.onNodeWithContentDescription("Деталі статистики").performClick();compose.onNodeWithText("Час без даних").assertExists()
    }
    @Test fun narrowLargeFontKeepsCurrentHoursAndDetailsReachable() {
        val automation=InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.executeShellCommand("wm size 840x2300").close();android.os.SystemClock.sleep(500)
        try {
            show(scenario(false),width=320,font=1.5f);compose.onNodeWithText("15 хв").assertIsDisplayed();capture("090-regression-main-320-large-test.png")
            compose.onNode(hasText("План і факт") or hasContentDescription("План і факт")).performScrollTo().performClick()
            compose.onNodeWithText("Перебіг дня").performClick()
            compose.onNode(hasContentDescription("Факт: Світла немає",substring=true)).performScrollTo().performClick();compose.onNodeWithText("Зрозуміло").performScrollTo().assertIsDisplayed();capture("090-regression-details-320-large-test.png")
            compose.onNodeWithText("Зрозуміло").performClick()
            compose.onAllNodes(hasContentDescription("Графік: Світло є",substring=true)).onFirst().performScrollTo().performClick()
            compose.onNode(hasContentDescription("Графік: Світло є",substring=true) and !hasClickAction()).assertExists()
        }finally{automation.executeShellCommand("wm size 1440x2560").close()}
    }
    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(500);compose.waitForIdle();val i=InstrumentationRegistry.getInstrumentation();i.waitForIdleSync();i.uiAutomation.waitForIdle(100,2000);android.os.SystemClock.sleep(500)
        val folder=File(i.targetContext.getExternalFilesDir(null),"ui-tests").apply {mkdirs()}
        val bmp=if(compose.onAllNodes(isRoot()).fetchSemanticsNodes().size>1)i.uiAutomation.takeScreenshot() else compose.onRoot().captureToImage().asAndroidBitmap()
        File(folder,name).outputStream().use {bmp.compress(Bitmap.CompressFormat.PNG,100,it)}
    }
}
