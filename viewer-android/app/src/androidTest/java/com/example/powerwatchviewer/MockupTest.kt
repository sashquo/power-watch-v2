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
        val seen=(now-2000).coerceAtLeast(start);val one=start+(seen-start)*3/10;val two=start+(seen-start)*6/10;val off=start+(seen-start)*8/10;val deadline=now+15*60000
        fun segment(a: Long,b: Long,state: String)=JSONObject().put("start",iso(a)).put("end",iso(b)).put("state",state)
        fun slot(a: Long,b: Long)=JSONObject().put("start_utc",iso(a)).put("end_utc",iso(b)).put("status","ScheduleApplies")
        val slots=JSONArray().put(slot(off,deadline))
        val day=JSONObject().put("date_local",date.toString()).put("start",iso(start)).put("end",iso(end)).put("day_status","ScheduleApplies").put("schedule_state","ScheduleApplies").put("schedule_verified",true).put("schedule_checked_at",iso(now)).put("planned",slots)
            .put("segments",JSONArray().put(segment(start,one,"POWER_ON")).put(segment(one,two,"POWER_OFF")).put(segment(two,off,"POWER_ON")).put(segment(off,seen,"POWER_OFF")).put(segment(seen,end,"UNKNOWN")))
            .put("actual_outage_minutes",(two-one+seen-off)/60000.0).put("actual_on_minutes",(one-start+off-two)/60000.0).put("observed_minutes",(seen-start)/60000.0).put("unknown_minutes",(end-seen)/60000.0)
        val device=JSONObject().put("device_id","TEST").put("effective_state","POWER_OFF").put("last_observed_at",iso(seen)).put("last_transition_at",iso(off))
        val dates=JSONArray();for(n in -1..2)dates.put(JSONObject().put("date_local",date.plusDays(n.toLong()).toString()).put("status","ScheduleApplies"))
        val before=JSONObject().put("status","ScheduleApplies").put("slots",JSONArray().put(slot(off,now)))
        val after=JSONObject().put("status","ScheduleApplies").put("slots",slots)
        val delta=(minOf(end,deadline)-now)/60000.0
        val publication=JSONObject().put("id","TEST-published").put("source","TEST").put("detected_at",iso(start+(now-start)/3)).put("days",JSONArray().put(JSONObject().put("date_local",date.toString()).put("after",before).put("changes",JSONArray().put(JSONObject().put("type","published")))))
        val change=JSONObject().put("id","TEST-shift").put("source","TEST").put("detected_at",iso(start+(now-start)*2/3)).put("days",JSONArray().put(JSONObject().put("date_local",date.toString()).put("before",before).put("after",after).put("comparable",true).put("delta_minutes",delta).put("changes",JSONArray().put(JSONObject().put("type","shift").put("end_delta_minutes",15).put("duration_delta_minutes",delta).put("before",before.getJSONArray("slots")).put("after",slots)))))
        val days=JSONArray();var total=0.0
        for(n in 6 downTo 0) {
            val d=date.minusDays(n.toLong());val a=d.atStartOfDay(Kyiv).toInstant();val b=d.plusDays(1).atStartOfDay(Kyiv).toInstant();val length=(b.toEpochMilli()-a.toEpochMilli())/60000.0
            val amount=if(n==0)day.getDouble("actual_outage_minutes") else listOf(0,825,968,883,789,405,734)[n].toDouble();total+=amount
            val unknown=if(n==0)day.getDouble("unknown_minutes") else if(n==2)60.0 else 0.0
            days.put(JSONObject().put("date_local",d.toString()).put("start",a.toString()).put("end",b.toString()).put("actual_outage_minutes",amount).put("observed_minutes",length-unknown).put("unknown_minutes",unknown).put("planned_outage_minutes",listOf(1020,990,570,900,990,990,900)[n]))
        }
        return ViewerState(connected=true,deviceId="TEST",group="TEST",location="TEST · Локація",status=JSONObject().put("sensor_schedule_group","TEST").put("devices",JSONArray().put(device)),timeline=day,schedule=JSONObject().put("state","FRESH").put("fetched_at",iso(now)).put("days",dates).put("slots",slots),changes=listOf(change,publication),scheduleThreshold=0,analytics=JSONObject().put("days",days).put("totals",JSONObject().put("actual_outage_minutes",total)))
    }
    private fun show(s: ViewerState,tab: String="today",width: Int=393,font: Float=1f) {
        compose.setContent {val d=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(d.density,font)){PowerTheme {Column(Modifier.requiredWidth(width.dp).fillMaxHeight()){Text("TEST · ${BuildConfig.VERSION_NAME} · ДЕМО",Modifier.fillMaxWidth().background(Color(0xFF29354A)),color=Color.White);Box(Modifier.weight(1f)){ViewerScreen(s,null,tab)}}}}}
    }
    @Test fun mainKeepsHistorySeparateFromFutureAndAllSourcesAccessible() {
        show(fixture());compose.onNodeWithText("TEST · Локація").assertIsDisplayed()
        compose.onNodeWithContentDescription("Прогрес до планової зміни").assertExists()
        compose.onNodeWithText("Дані сенсора ·",substring=true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Факт за день").assertExists()
        compose.onAllNodesWithText("За графіком").onFirst().assertIsDisplayed();compose.onNodeWithText("–зараз",substring=true).assertDoesNotExist()
        capture("091-main-393-test.png")
        compose.onNodeWithContentDescription("Історія").performClick();compose.onNodeWithText("7 днів").assertExists()
        compose.onNodeWithContentDescription("Назад").performClick();compose.onNodeWithContentDescription("Джерела та актуальність").performScrollTo().performClick()
        compose.onNodeWithText("Черга").assertExists();compose.onAllNodesWithText("TEST",useUnmergedTree=true).onFirst().assertExists()
        compose.onNodeWithText("Перевірка джерела").assertExists();capture("090-sources-test.png")
    }
    @Test fun groupedChangesOpenGraphicDetailsAndKeepFullSourceMetadata() {
        show(fixture(),"changes");compose.onNodeWithText("2 оновл.").assertExists();compose.onNodeWithText("Новий графік").assertExists()
        compose.onNodeWithText("Перший підтверджений план").assertDoesNotExist();capture("090-changes-393-test.png")
        compose.onAllNodesWithContentDescription("Деталі зміни").onFirst().performClick()
        compose.onNodeWithText("Було").assertExists();compose.onNodeWithText("Стало").assertExists()
        capture("100-change-focus.png")
        compose.onNodeWithText("Увесь день").performClick();compose.onNodeWithText("Змінені години").assertExists();capture("091-change-detail-test.png")
        compose.onNodeWithContentDescription("Джерела зміни").performClick();compose.onNodeWithText("Джерело").assertExists()
    }
    @Test fun firstPublicationHasItsOwnExplanationAndOnlyTheNewPlan() {
        val s=fixture()
        show(s.copy(changes=s.changes.filter {it.optString("id")=="TEST-published"}),"changes")
        compose.onNodeWithContentDescription("Деталі зміни").performClick()
        compose.onNodeWithText("Перший графік на цей день").assertIsDisplayed()
        compose.onNodeWithText("Стало").assertExists()
        compose.onNodeWithText("Було",substring=true).assertDoesNotExist()
        capture("091-first-publication-test.png")
    }
    @Test fun dayComparisonShowsTheEvidenceStripAndKeepsExactIntervals() {
        show(fixture())
        compose.onNodeWithText("План і факт").performScrollTo().performClick()
        compose.onNodeWithText("План і факт").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Факт у вікнах планових відключень").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Підсумок до зараз").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Без даних у вікнах плану").performScrollTo().assertIsDisplayed()
        capture("091-comparison-test.png")
        compose.onNodeWithText("Показати всі інтервали").performScrollTo().performClick()
        compose.onNodeWithText("Точні інтервали").performScrollTo().assertIsDisplayed()
    }
    @Test fun pairedAnalyticsRevealsOlderDaysAndDayDetailsWithoutLosingCoverage() {
        show(fixture(),"history");compose.onNodeWithText("0–24 год").assertExists();compose.onNodeWithContentDescription("Вчора: факт",substring=true).assertExists()
        compose.onNodeWithText("По днях").assertExists();capture("090-analytics-393-test.png")
        compose.onNodeWithText("Показати більше").performScrollTo().performClick()
        compose.onAllNodesWithText(dayLabel(LocalDate.now(Kyiv).minusDays(6).toString())).onLast().performScrollTo().assertIsDisplayed()
        capture("090-analytics-expanded-test.png")
        compose.onNodeWithContentDescription("Деталі статистики").performClick();compose.onNodeWithText("Час без даних").assertExists()
    }
    @Test fun unavailableSensorKeepsMeasuredPastButDoesNotClaimACurrentInterval() {
        val s=fixture();s.status!!.getJSONArray("devices").getJSONObject(0).put("last_observed_at",Instant.now().plusSeconds(60).toString())
        show(s);compose.onNodeWithText("Поки невідомо").assertExists();compose.onNodeWithText("–зараз",substring=true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Прогрес до планової зміни").assertDoesNotExist();compose.onNodeWithText("Чекаємо свіжі дані Sensor").assertExists()
        capture("090-unknown-393-test.png")
        compose.onNodeWithText("План і факт").performScrollTo().performClick();compose.onNodeWithText("Перебіг дня").assertExists()
    }
    @Test fun narrowLargeFontKeepsControlsAndMeasuredDetailsUsable() {
        val automation=InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.executeShellCommand("wm size 840x2300").close();android.os.SystemClock.sleep(500)
        try {
            show(fixture(),width=320,font=1.5f)
            val button=compose.onNodeWithContentDescription("Налаштування").fetchSemanticsNode().boundsInRoot
            val density=InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
            assertTrue(button.width>=48*density-.5);assertTrue(button.height>=48*density-.5)
            compose.onAllNodesWithText("За графіком").onFirst().assertExists()
            compose.onNodeWithContentDescription("Джерела та актуальність").assertExists()
            capture("091-main-320-large-test.png")
            compose.onNodeWithContentDescription("Факт за день").performScrollTo().performClick()
            compose.onNodeWithText("Перебіг дня").performClick()
            compose.onAllNodes(hasContentDescription("Факт: Світла немає",substring=true)).onLast().performScrollTo().performClick()
            compose.onNodeWithText("Зрозуміло").performScrollTo().assertIsDisplayed();capture("090-details-320-large-test.png")
            compose.onNodeWithText("Зрозуміло").performClick();compose.onNodeWithContentDescription("Назад").performClick()
            compose.onNodeWithContentDescription("Історія").performClick();compose.onNodeWithText("Без світла").assertExists()
            compose.onNodeWithContentDescription("Сьогодні: факт",substring=true).performScrollTo().assertIsDisplayed()
            capture("090-analytics-320-large-test.png")
            compose.onNodeWithText("Зміни графіка").performClick();compose.onNodeWithText("Період").assertExists();capture("090-changes-320-large-test.png")
        }finally{automation.executeShellCommand("wm size 1440x2560").close()}
    }
    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(500);compose.waitForIdle();val i=InstrumentationRegistry.getInstrumentation();i.waitForIdleSync();i.uiAutomation.waitForIdle(100,2000);android.os.SystemClock.sleep(500)
        val folder=File(i.targetContext.getExternalFilesDir(null),"ui-tests").apply {mkdirs()}
        val bitmap=if(compose.onAllNodes(isRoot()).fetchSemanticsNodes().size>1)i.uiAutomation.takeScreenshot() else compose.onRoot().captureToImage().asAndroidBitmap()
        File(folder,name).outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
    }
}
