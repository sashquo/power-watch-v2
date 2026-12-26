package com.example.powerwatchviewer

import android.Manifest
import android.app.NotificationManager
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private fun testChange(date: String=today(),shift: Int=60,id: String="TEST-change"): JSONObject {
    val start=LocalDate.parse(date).atStartOfDay(Kyiv).toInstant()
    fun slot(a: Int,b: Int)=JSONObject().put("start_utc",start.plusSeconds(a*60L).toString()).put("end_utc",start.plusSeconds(b*60L).toString())
    val old=JSONArray().put(slot(1200,1380));val newer=JSONArray().put(slot(1200+shift,1380+shift/2))
    val day=JSONObject().put("date_local",date).put("before",JSONObject().put("status","ScheduleApplies").put("slots",old)).put("after",JSONObject().put("status","ScheduleApplies").put("slots",newer)).put("delta_minutes",-shift/2).put("comparable",true).put("added_off",JSONArray().put(slot(1380,1380+shift/2))).put("removed_off",JSONArray().put(slot(1200,1200+shift))).put("changes",JSONArray().put(JSONObject().put("type","shift").put("before",old).put("after",newer).put("start_delta_minutes",shift).put("end_delta_minutes",shift/2).put("duration_delta_minutes",-shift/2)))
    return JSONObject().put("id",id).put("detected_at",start.plusSeconds(9*3600).toString()).put("published_at",JSONObject.NULL).put("source","TEST").put("days",JSONArray().put(day))
}
@RunWith(AndroidJUnit4::class)
class IntelligenceTest {
    @get:Rule val compose=createComposeRule()
    @get:Rule val permission=GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    private fun show(s: ViewerState,tab: String,font: Float=1f) {compose.setContent {val d=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(d.density,font)){PowerTheme{Column(Modifier.fillMaxSize()){Text("ТЕСТОВІ ДАНІ · 0.5.1",color=Color.White,modifier=Modifier.fillMaxWidth().background(Color(0xFF29354A)).padding(4.dp));Box(Modifier.weight(1f)){ViewerScreen(s,null,tab)}}}}}}
    @Test fun changesHaveSharedLanesDetailsAndCollapsedMinorChanges() {
        show(ViewerState(connected=true,location="TEST",changes=listOf(testChange(),testChange(shift=5,id="TEST-small"))),"changes")
        compose.onNodeWithText("Було").assertDoesNotExist();compose.onNodeWithText("Стало").assertDoesNotExist()
        capture("changes-051-test.png");compose.onNodeWithText("Незначні зміни · 1").performScrollTo().performClick();compose.onNodeWithText("Було").assertDoesNotExist()
        compose.onAllNodesWithContentDescription("Деталі зміни").onFirst().performScrollTo().performClick()
        compose.onAllNodesWithText("20:00–23:00  →  21:00–23:30").onLast().assertIsDisplayed()
        compose.onNodeWithContentDescription("Джерела зміни").assertDoesNotExist()
        compose.onNodeWithText("Закрити").performScrollTo().performClick()
    }
    @Test fun homeHasHistoryWithoutASettingsMenu() {
        show(ViewerState(connected=true,location="TEST"),"today")
        compose.onNodeWithContentDescription("Інші розділи").assertDoesNotExist()
        compose.onNodeWithContentDescription("Налаштування").assertDoesNotExist()
        compose.onNodeWithText("Історія").performScrollTo().performClick()
        compose.onNodeWithText("Історія сенсора").assertIsDisplayed()
        compose.onNodeWithText("Статистика").assertDoesNotExist()
        compose.onNodeWithText("Енергосистема").assertDoesNotExist()
    }
    @Test fun largeFontsAndDateRangeRemainUsable() {
        show(ViewerState(connected=true,location="TEST",changes=listOf(testChange())),"changes",1.5f)
        compose.onNodeWithText("Період").performClick();compose.onNodeWithText("Обрати").assertIsDisplayed();compose.onNodeWithText("Назад").performClick()
        compose.onNode(hasText("Сьогодні") and isSelectable()).performClick();compose.onNodeWithContentDescription("Деталі зміни").performScrollTo().assertExists();capture("changes-051-large-test.png")
    }
    @Test fun savedHistorySurvivesRestartGenericCacheEvictionAndGroupSwitching() {
        val c=InstrumentationRegistry.getInstrumentation().targetContext;val now=System.currentTimeMillis()
        try{val repo=localFixture(c,now+7200000,now+14400000);repo.rememberChanges(JSONObject().put("changes",JSONArray().put(testChange())))
            repeat(110){repo.save("/TEST-cache-$it",JSONObject().put("TEST",it))};assertEquals(1,Repository(c).changeHistory().size)
            repo.rememberChanges(JSONObject().put("changes",JSONArray().put(testChange(id="TEST-new"))));assertEquals(2,Repository(c).changeHistory().size)
            repo.selectGroup("2.1");assertTrue(repo.changeHistory().isEmpty());repo.selectGroup(BuildConfig.DEFAULT_GROUP);assertEquals(2,repo.changeHistory().size)
        }finally{clearLocalFixture(c)}
    }
    @Test fun notificationOpensExactCachedChangeOutsideCurrentDateFilter() {
        val c=InstrumentationRegistry.getInstrumentation().targetContext;val now=System.currentTimeMillis();val event="TEST-link-${UUID.randomUUID()}";val old=testChange(LocalDate.parse(today()).minusDays(30).toString(),id="TEST-old-change")
        val manager=c.getSystemService(NotificationManager::class.java)
        try{val repo=localFixture(c,now+7200000,now+14400000);LocationStore(c).save(BuildConfig.DEFAULT_GROUP,"TEST","TEST");repo.rememberChanges(JSONObject().put("changes",JSONArray().put(old)))
            assertTrue(PushNotifications.show(c,mapOf("event_id" to event,"title" to "TEST","body" to "TEST","screen" to "forecast","change_id" to old.getString("id"))))
            manager.activeNotifications.single{it.tag==event}.notification.contentIntent.send()
            compose.waitUntil(12000){compose.onAllNodesWithText("Зміна графіка").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithText("Було").assertExists()
            compose.onNodeWithText("Стало").assertExists()
            compose.onNodeWithContentDescription("Джерела зміни").assertDoesNotExist()
        }finally{manager.cancel(event,0);InstrumentationRegistry.getInstrumentation().runOnMainSync {ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().forEach {it.finish()}};c.getSharedPreferences("push-seen",0).edit().remove(event).commit();clearLocalFixture(c);Repository(c).vault.remove("location")}
    }
    private fun capture(name: String){val dir=File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),"ui-tests").apply{mkdirs()};File(dir,name).outputStream().use{compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)}}
}
