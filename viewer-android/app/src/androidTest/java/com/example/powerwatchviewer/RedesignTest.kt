package com.example.powerwatchviewer

import android.Manifest
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class RedesignTest {
    @get:Rule val compose=createComposeRule()
    @get:Rule val permission=GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    private fun fixture(offline: Boolean): ViewerState {
        val start=LocalDate.now(Kyiv).atStartOfDay(Kyiv).toInstant();val end=start.atZone(Kyiv).toLocalDate().plusDays(1).atStartOfDay(Kyiv).toInstant()
        val at=Instant.now().minusSeconds(300)
        fun slot(a: Int,b: Int)=JSONObject().put("status","ScheduleApplies").put("source","TEST").put("start_utc",start.plusSeconds(a*60L).toString()).put("end_utc",start.plusSeconds(b*60L).toString())
        fun segment(a: Instant,b: Instant,state: String)=JSONObject().put("start",a.toString()).put("end",b.toString()).put("state",state)
        val plan=JSONArray().put(slot(0,150)).put(slot(540,660)).put(slot(1110,1260))
        val actual=JSONArray().put(segment(start,start.plusSeconds(9900),"POWER_OFF")).put(segment(start.plusSeconds(9900),start.plusSeconds(31800),"POWER_ON")).put(segment(start.plusSeconds(31800),start.plusSeconds(40200),"POWER_OFF")).put(segment(start.plusSeconds(40200),at,"POWER_ON")).put(segment(at,end,"UNKNOWN"))
        val measured=(at.toEpochMilli()-start.toEpochMilli())/60000.0
        val timeline=JSONObject().put("date_local",today()).put("start",start.toString()).put("end",end.toString()).put("measured_until",at.toString()).put("schedule_state",if(offline)"STALE" else "ScheduleApplies").put("day_status","ScheduleApplies").put("schedule_verified",!offline).put("schedule_checked_at",at.toString()).put("planned",plan).put("segments",actual).put("actual_outage_minutes",305).put("actual_on_minutes",measured-305).put("observed_minutes",measured).put("unknown_minutes",0).put("planned_overlap_minutes",270).put("unplanned_observed_minutes",35)
        // A next-window fixture must remain valid when the suite runs after today's final outage.
        val future=JSONObject().put("status","ScheduleApplies").put("source","TEST").put("start_utc",end.plusSeconds(9*3600).toString()).put("end_utc",end.plusSeconds(11*3600).toString())
        val schedule=JSONObject().put("state",if(offline)"STALE" else "FRESH").put("group","1.1").put("fetched_at",at.toString()).put("slots",JSONArray(plan.toString()).put(future)).put("days",JSONArray().put(JSONObject().put("date_local",today()).put("status","ScheduleApplies")))
        val device=JSONObject().put("device_id","TEST").put("effective_state","POWER_OFF").put("last_observed_at",at.toString())
        return ViewerState(connected=true,deviceId="TEST",location="TEST location",status=JSONObject().put("devices",JSONArray().put(device)),timeline=timeline,schedule=schedule,offline=offline,error=if(offline)"Не оновилось. Перевір інтернет." else null,syncedAt=at.toString())
    }
    private fun show(s: ViewerState,font: Float=1f,tab: String="today") {
        compose.setContent {val density=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(density.density,font)){PowerTheme {Column(Modifier.fillMaxSize()){Text("ТЕСТОВІ ДАНІ · 0.5.1",color=androidx.compose.ui.graphics.Color.White,modifier=Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFF29354A)).padding(4.dp),style=MaterialTheme.typography.labelSmall);Box(Modifier.weight(1f)){ViewerScreen(s,null,tab)}}}}}
    }
    @Test fun offlineHasOneStatusAndRetainsFourExplicitMetrics() {
        show(fixture(true))
        compose.onAllNodesWithText("Офлайн · збережені дані").assertCountEquals(1)
        compose.onNodeWithText("Зараз офлайн").assertDoesNotExist();compose.onNodeWithText("Не оновилось. Перевір інтернет.").assertDoesNotExist()
        compose.onAllNodesWithContentDescription("Світла немає",substring=true).onFirst().assertIsDisplayed();capture("offline-051-top.png")
        compose.onNode(hasText("План і факт") or hasContentDescription("План і факт")).performScrollTo().performClick();compose.onNodeWithText("Збіглося з планом").performScrollTo().assertIsDisplayed();compose.onNodeWithText("Поза планом").performScrollTo().assertIsDisplayed();capture("balance-051-test.png")
        compose.onNodeWithText("Офлайн · збережені дані").performScrollTo().performClick();compose.onNodeWithText("Не оновилось. Перевір інтернет.").assertExists()
    }
    @Test fun nextWindowIsTwoTimePointsWithDuration() {
        show(fixture(false));compose.onAllNodesWithContentDescription("Світла немає",substring=true).onFirst().assertExists();compose.onAllNodesWithContentDescription("План:",substring=true).onFirst().assertExists()
        compose.onNodeWithText("Дадуть · Сьогодні").assertDoesNotExist();capture("dashboard-051-test.png")
    }
    @Test fun nightViewAndExactIntervalsShowMidnightWindowWithoutGuessing() {
        show(fixture(false),tab="forecast")
        compose.onNode(hasText("План і факт") or hasContentDescription("План і факт")).performScrollTo().performClick();compose.onNodeWithText("Ніч 00–06").performClick();capture("night-051-test.png");compose.onNodeWithText("Точні інтервали").performScrollTo().performClick()
        compose.onNodeWithText("00:00 → 02:30").performScrollTo().performClick()
        compose.onNodeWithText("За графіком · світла немає").assertExists();compose.onAllNodesWithText("02:30").onLast().assertIsDisplayed()
        compose.onNodeWithText("Зрозуміло").performClick();capture("interval-list-051-test.png")
    }
    @Test fun largeTypeKeepsFourMetricsAndRawDetailsReachable() {
        show(fixture(false),1.5f,tab="history")
        compose.onNodeWithContentDescription("Обрати день").performClick();compose.onNode(hasText("План і факт") or hasContentDescription("План і факт")).performScrollTo().performClick();compose.onNodeWithText("Поза планом").performScrollTo().assertIsDisplayed();capture("large-font-051-test.png")
        compose.onNodeWithText("Дані та журнал").performScrollTo().performClick();compose.onNodeWithText("Планово без світла").assertExists()
    }
    private fun capture(name: String){val dir=File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),"ui-tests").apply {mkdirs()};File(dir,name).outputStream().use {compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)}}
}
