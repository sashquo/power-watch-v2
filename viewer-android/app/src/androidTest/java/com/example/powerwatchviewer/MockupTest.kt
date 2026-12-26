package com.example.powerwatchviewer

import android.Manifest
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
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
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate

class MockupTest {
    @get:Rule val compose=createComposeRule()
    @get:Rule val permission=GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    private fun fixture(): ViewerState {
        val now=System.currentTimeMillis();val date=LocalDate.now(Kyiv);val start=date.atStartOfDay(Kyiv).toInstant().toEpochMilli();val end=date.plusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()
        fun iso(n: Long)=Instant.ofEpochMilli(n).toString()
        val seen=(now-2000).coerceAtLeast(start)
        val bounds=(0..6).map { start+(seen-start)*it/6 }
        val off=bounds[5]
        val deadline=minOf(end,now+15*60000)
        fun segment(a: Long,b: Long,state: String)=JSONObject().put("start",iso(a)).put("end",iso(b)).put("state",state)
        fun slot(a: Long,b: Long)=JSONObject().put("start_utc",iso(a)).put("end_utc",iso(b)).put("status","ScheduleApplies")
        val slots=JSONArray().put(slot(off,deadline))
        val measured=bounds.zipWithNext().mapIndexed { index,(a,b) ->
            segment(a,b,if(index%2==0) "POWER_ON" else "POWER_OFF")
        }
        val day=JSONObject().put("date_local",date.toString()).put("start",iso(start)).put("end",iso(end)).put("day_status","ScheduleApplies").put("schedule_state","ScheduleApplies").put("schedule_verified",true).put("schedule_checked_at",iso(now)).put("planned",slots)
            .put("segments",JSONArray(measured).put(segment(seen,end,"UNKNOWN")))
            .put("observed_minutes",(seen-start)/60000.0).put("unknown_minutes",(end-seen)/60000.0)
        val device=JSONObject().put("device_id","TEST").put("effective_state","POWER_OFF").put("last_observed_at",iso(seen)).put("last_transition_at",iso(off))
        val dates=JSONArray();for(n in -1..2)dates.put(JSONObject().put("date_local",date.plusDays(n.toLong()).toString()).put("status","ScheduleApplies"))
        val before=JSONObject().put("status","ScheduleApplies").put("slots",JSONArray().put(slot(off,now)))
        val after=JSONObject().put("status","ScheduleApplies").put("slots",slots)
        val delta=(deadline-now)/60000.0
        val publication=JSONObject().put("id","TEST-published").put("group","TEST").put("source","TEST").put("detected_at",iso(start+(now-start)/3)).put("days",JSONArray().put(JSONObject().put("date_local",date.toString()).put("after",before).put("changes",JSONArray().put(JSONObject().put("type","published")))))
        val change=JSONObject().put("id","TEST-shift").put("group","TEST").put("source","TEST").put("detected_at",iso(start+(now-start)*2/3)).put("days",JSONArray().put(JSONObject().put("date_local",date.toString()).put("before",before).put("after",after).put("comparable",true).put("delta_minutes",delta).put("changes",JSONArray().put(JSONObject().put("type","shift").put("end_delta_minutes",15).put("duration_delta_minutes",delta).put("before",before.getJSONArray("slots")).put("after",slots)))))
        val currentSlots=JSONArray(slots.toString()).put(slot(end+3_600_000,end+10_800_000))
        return ViewerState(connected=true,deviceId="TEST",group="TEST",location="TEST · Локація",status=JSONObject().put("sensor_schedule_group","TEST").put("devices",JSONArray().put(device)),timeline=day,schedule=JSONObject().put("state","FRESH").put("fetched_at",iso(now)).put("days",dates).put("slots",currentSlots),changes=listOf(change,publication),scheduleThreshold=0)
    }
    private fun show(s: ViewerState,width: Int=393,font: Float=1f) {
        compose.setContent {val d=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(d.density,font)){PowerTheme {Column(Modifier.requiredWidth(width.dp).fillMaxHeight()){Text("TEST · ${BuildConfig.VERSION_NAME} · ДЕМО",Modifier.fillMaxWidth().background(Color(0xFF29354A)),color=Color.White);Box(Modifier.weight(1f)){ViewerScreen(s,null)}}}}}
    }
    @Test fun homeShowsAllCurrentDaySensorMeasurementsAndNoHistoryRoute() {
        show(fixture());compose.onNodeWithText("TEST · Локація").assertDoesNotExist()
        compose.onNodeWithText("До відновлення за графіком").assertExists()
        compose.onNodeWithText("Світла немає").assertIsDisplayed()
        compose.onNodeWithText("Підсумок дня").assertExists()
        compose.onAllNodesWithContentDescription("Факт: Світла немає",substring=true).assertCountEquals(3)
        compose.onAllNodesWithContentDescription("Факт: Світло є",substring=true).assertCountEquals(3)
        capture("091-main-393-test.png")
        compose.onNodeWithText("Дані сенсора").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Історія").assertDoesNotExist()
        compose.onNodeWithText("Історія сенсора").assertDoesNotExist()
        compose.onNodeWithText("7 днів").assertDoesNotExist()
        compose.onNodeWithContentDescription("Джерела та актуальність").assertDoesNotExist()
    }
    @Test fun revisionShowsBeforeAndAfterOnDashboardWithoutArchive() {
        show(fixture())
        compose.onNodeWithText("Зміни графіка").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Було").onLast().performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Стало").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Усі").assertDoesNotExist()
        compose.onNodeWithContentDescription("Деталі зміни").assertDoesNotExist()
        compose.onNodeWithText("Архів графіка").assertDoesNotExist()
        capture("dashboard-revision-393-test.png")
    }
    @Test fun firstPublicationOnlyAppearsInSchedule() {
        val s=fixture()
        show(s.copy(changes=s.changes.filter {it.optString("id")=="TEST-published"}))
        compose.onNodeWithText("Графік").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Завтра").onLast().performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("01:00–03:00").assertExists()
        compose.onNodeWithText("Зміни графіка").assertDoesNotExist()
        compose.onNodeWithText("Стало").assertDoesNotExist()
        capture("dashboard-first-publication-test.png")
    }
    @Test fun unavailableSensorKeepsMeasuredPastButDoesNotClaimACurrentInterval() {
        val s=fixture();s.status!!.getJSONArray("devices").getJSONObject(0).put("last_observed_at",Instant.now().plusSeconds(60).toString())
        show(s);compose.onNodeWithText("Немає даних").assertExists();compose.onNodeWithText("–зараз",substring=true).assertDoesNotExist()
        compose.onNodeWithText("До відновлення за графіком").assertDoesNotExist();compose.onNodeWithText("Відновлення").assertExists()
        capture("090-unknown-393-test.png")
        compose.onAllNodesWithContentDescription("Факт: Світла немає",substring=true).onFirst().assertExists()
    }
    @Test fun narrowLargeFontKeepsControlsAndMeasuredDetailsUsable() {
        show(fixture(),width=320,font=1.5f)
        val interval=compose.onAllNodes(hasContentDescription("Факт: Світла немає",substring=true)).onLast()
        val button=interval.performScrollTo().fetchSemanticsNode().boundsInRoot
        val density=InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        assertTrue(button.height>=48*density-.5)
        compose.onNodeWithContentDescription("Добовий циферблат",substring=true).assertExists()
        compose.onNodeWithText("Відновлення").assertExists()
        capture("091-main-320-large-test.png")
        interval.performClick()
        compose.onNodeWithText("Зрозуміло").assertIsDisplayed()
        compose.onNodeWithText("Зрозуміло").performClick()
        compose.onNodeWithText("Графік").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Історія").assertDoesNotExist()
        compose.onNodeWithText("Статистика").assertDoesNotExist()
        compose.onNodeWithText("Усі").assertDoesNotExist()
        compose.onNodeWithText("Період").assertDoesNotExist()
        compose.onNodeWithText("Архів графіка").assertDoesNotExist()
    }
    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(500);compose.waitForIdle();val i=InstrumentationRegistry.getInstrumentation();i.waitForIdleSync();i.uiAutomation.waitForIdle(100,2000);android.os.SystemClock.sleep(500)
        val folder=File(i.targetContext.getExternalFilesDir(null),"ui-tests").apply {mkdirs()}
        val bitmap=if(compose.onAllNodes(isRoot()).fetchSemanticsNodes().size>1)i.uiAutomation.takeScreenshot() else compose.onRoot().captureToImage().asAndroidBitmap()
        File(folder,name).outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
    }
}
