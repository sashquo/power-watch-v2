package com.example.powerwatchviewer

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.powerwatchviewer.StudioFixtures.revision
import com.example.powerwatchviewer.StudioFixtures.scenario
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import android.Manifest
import android.app.NotificationManager
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID

class IntelligenceTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val permission = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

    @Test fun linkedCurrentChangeOpensDetailsOverDashboard() {
        val change = revision(-30)
        compose.showStudio(scenario().copy(changes = listOf(change)), changeId = change.getString("id"))
        compose.onNodeWithText("Зміна графіка").assertExists()
        compose.onNodeWithText("Було").assertExists()
        compose.onNodeWithText("Стало").assertExists()
        compose.onNode(hasText("Увесь день") and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasText("Змінені години") and hasClickAction()).assertExists()
        compose.onNodeWithContentDescription("Джерела зміни").assertDoesNotExist()
        compose.onNodeWithText("Закрити").performScrollTo().performClick()
        compose.onNodeWithText("Зміна графіка").assertDoesNotExist()
        revealStudio(".upcoming")
        assertCompactSchedule()
    }

    @Test fun homeShowsSensorSectionWithoutAnArchiveOrSettingsMenu() {
        compose.showStudio(scenario())
        compose.onNodeWithContentDescription("Інші розділи").assertDoesNotExist()
        compose.onNodeWithContentDescription("Налаштування").assertDoesNotExist()
        revealStudio(".sensor-readings")
        assertEquals("Дані сенсора", studioText(".sensor-readings h2"))
        studioExcludes("Історія", "Статистика", "Енергосистема")
    }

    @Test fun largeFontsKeepScheduleWithinDashboard() {
        compose.showStudio(scenario().copy(changes = listOf(revision(-30))), font = 1.5f)
        revealStudio(".upcoming")
        assertCompactSchedule()
        revealStudio(".chg")
        assertEquals("−30 хв", studioText(".ch .diff"))
        studioExcludes("Період", "Усі")
        studioCapture("v17-changes-large")
    }

    @Test fun savedHistorySurvivesRestartGenericCacheEvictionAndGroupSwitching() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        val now = System.currentTimeMillis()
        try {
            val repo = localFixture(c, now + 7_200_000, now + 14_400_000)
            fun write(delta: Int) {
                val change = revision(delta).put("group", BuildConfig.DEFAULT_GROUP)
                repo.rememberChanges(JSONObject().put("changes", JSONArray().put(change)))
            }
            write(30)
            repeat(110) { repo.save("/TEST-cache-$it", JSONObject().put("TEST", it)) }
            assertEquals(1, Repository(c).changeHistory().size)
            write(-45)
            assertEquals(2, Repository(c).changeHistory().size)
            repo.selectGroup("2.1")
            assertTrue(repo.changeHistory().isEmpty())
            repo.selectGroup(BuildConfig.DEFAULT_GROUP)
            assertEquals(2, repo.changeHistory().size)
        } finally {
            Repository(c).selectGroup("default")
            clearLocalFixture(c)
        }
    }

    @Test fun notificationForOldCachedChangeReturnsToDashboardWithoutOpeningArchive() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val c = inst.targetContext
        val now = System.currentTimeMillis()
        val event = "TEST-link-${UUID.randomUUID()}"
        val offset = java.time.temporal.ChronoUnit.DAYS.between(StudioFixtures.date, LocalDate.now(Kyiv).minusDays(30))
        val old = revision(60, offset.toInt()).put("group", BuildConfig.DEFAULT_GROUP)
        val manager = c.getSystemService(NotificationManager::class.java)
        try {
            val repo = localFixture(c, now + 7_200_000, now + 14_400_000)
            LocationStore(c).save(BuildConfig.DEFAULT_GROUP, "TEST", "TEST")
            repo.rememberChanges(JSONObject().put("changes", JSONArray().put(old)))
            assertTrue(PushNotifications.show(c, mapOf("event_id" to event, "title" to "TEST",
                "body" to "TEST", "screen" to "forecast", "change_id" to old.getString("id"))))
            compose.waitUntil(5_000) { manager.activeNotifications.any { it.tag == event } }
            manager.activeNotifications.single { it.tag == event }.notification.contentIntent.send()
            // Advance Compose frames as the Activity restores its cache, then check its WebView.
            compose.waitUntil(15_000) {
                studioEval("document.querySelector('.status')?.textContent") == "Світло є"
            }
            compose.onNodeWithText("Зміна графіка").assertDoesNotExist()
            studioExcludes("Архів графіка", "Зміни графіка")
            assertEquals(old.getString("id"), repo.changeHistory().single().getString("id"))
        } finally {
            manager.cancel(event, 0)
            inst.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>().forEach { it.finish() }
            }
            c.getSharedPreferences("push-seen", 0).edit().remove(event).commit()
            clearLocalFixture(c)
            Repository(c).vault.remove("location")
        }
    }
}
