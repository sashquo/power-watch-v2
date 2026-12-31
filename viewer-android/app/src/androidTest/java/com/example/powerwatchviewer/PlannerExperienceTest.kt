package com.example.powerwatchviewer

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.powerwatchviewer.StudioFixtures.revision
import com.example.powerwatchviewer.StudioFixtures.scenario
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray

class PlannerExperienceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun readingsAreOnHomeWithoutAnArchiveOrLegacyStatistics() {
        compose.showStudio(scenario())
        assertTrue(studioText(".eta").contains("Вимкнуть через"))
        assertEquals("30 хв", studioText(".eta b"))
        studioExcludes("TEST private location", "Аналітика", "POWER WATCH", "Налаштування", "Історія", "Статистика")
        compose.onNodeWithContentDescription("Оновити").assertDoesNotExist()
        compose.onNodeWithContentDescription("Деталі статистики").assertDoesNotExist()
        revealStudio(".sensor-readings")
        assertEquals("Дані сенсора", studioText(".sensor-readings h2"))
        revealStudio(".eta")
    }

    @Test fun tapsKeepBothPublishedDaysInlineWithoutOpeningASheet() {
        compose.showStudio(scenario(), width = 360)
        studioExcludes("Найближчі години", "Деталі дня")
        studioCount(".dial[role=button],.upcoming[role=button],.upcoming [role=button]", 0)
        studioCount(".plan-day", 2)
        for (selector in listOf(".dial",".ev:first-child",".ev:last-child",".plan-day")) {
            revealStudio(selector)
            studioGesture(selector)
            compose.waitForIdle()
            compose.onNodeWithText("Сьогодні").assertDoesNotExist()
            compose.onNodeWithText("Завтра").assertDoesNotExist()
        }
        assertTrue(studioText(".plan-day").contains("15:00–17:00"))
        assertTrue(studioText(".plan-day:last-child").contains("01:00–03:00"))
        studioEval("window.scrollTo(0,0)")
        waitStudio("scrollY === 0")
        studioGesture(".dial", slide = -155)
        waitStudio("scrollY > 0")
    }

    @Test fun outageShowsARealRestorationWithoutTheSourcesMenu() {
        compose.showStudio(scenario(off = true, until = 1002), width = 400)
        assertTrue(studioText(".eta").contains("Буде через"))
        assertEquals("2 год 12 хв", studioText(".eta b"))
        assertEquals("Відновлення", studioText(".ev .k"))
        assertEquals("16:42", studioText(".ev .t"))
        assertEquals("Вимкнення", studioText(".ev:last-child .k"))
        assertFalse(studioText(".events").contains("через"))
        studioCapture("v17-restoration")
        compose.onNodeWithContentDescription("Джерела та актуальність").assertDoesNotExist()
    }

    @Test fun summaryShowsMeasuredAndPlannedTotalsForElapsedHoursOnly() {
        compose.showStudio(scenario(off = true))
        revealStudio(".stats")
        studioCount(".stats .summary", 2)
        assertEquals("Зі світлом", studioText(".summary h3"))
        assertEquals("Без світла", studioText(".summary:last-child h3"))
        assertEquals("13 год", studioText(".summary strong"))
        assertEquals("1 год 30 хв", studioText(".summary:last-child strong"))
        assertTrue(studioText(".summary:last-child p").contains("1 год 30 хв"))
        studioExcludes("Разом за добу", "Без даних сенсора", "Доба ·")
        compose.onNodeWithContentDescription("Відкрити план і факт").assertDoesNotExist()
        studioCapture("v17-totals")
    }

    @Test fun narrowLargeFontKeepsPrimaryActionsReachable() {
        compose.showStudio(scenario(), width = 320, font = 1.5f)
        assertEquals("Світло є", studioText(".status"))
        assertEquals("Вимкнення", studioText(".ev .k"))
        studioExcludes("Налаштування", "Історія", "Статистика")
        studioCapture("v17-narrow-home")
        revealStudio(".sensor-readings")
        revealStudio(".stats")
        studioCount(".stats .summary", 2)
        studioCapture("v17-narrow-totals")
    }

    @Test fun scheduleChangeCardsDistinguishFirstPublicationIncreaseAndDecrease() {
        val base = scenario()
        base.schedule!!.put("slots", JSONArray().put(StudioFixtures.slot(450, 690))
            .put(StudioFixtures.slot(180, 360)).put(StudioFixtures.slot(1980, 2160)))
        val updates = mutableStateOf(listOf(revision(60, offset = -1), revision(null, offset = 1)))
        compose.setContent { ViewerScreen(base.copy(changes = updates.value), null, now = StudioFixtures.now) }
        waitStudio("document.querySelectorAll('.plan-day').length===2")
        studioCount(".chg", 0)
        assertEquals("Сьогодні", studioText(".plan-day strong"))
        assertEquals("Завтра", studioText(".plan-day:last-child strong"))
        assertEquals("09:00–12:00", studioText(".plan-day:last-child .periods"))
        assertEquals("03:00–06:00", studioText(".periods b"))
        assertEquals("07:30–11:30", studioText(".periods b:nth-child(2)"))
        studioCount(".plan-track", 0)
        assertEquals("true", studioEval("[...document.querySelectorAll('.plan-day')].every(d=>getComputedStyle(d).borderBottomWidth==='0px')"))
        studioCount(".events .ev", 2)
        studioExcludes("Вчора", "Усі")
        revealStudio(".plan-day")
        studioCapture("v17-schedule")

        compose.runOnIdle { updates.value = listOf(revision(30), revision(null, offset = 1)) }
        compose.waitForIdle()
        waitStudio("document.querySelectorAll('.ch').length===1")
        assertEquals("+30 хв", studioText(".ch .diff"))
        compose.runOnIdle { updates.value = listOf(revision(30), revision(-45, offset = 1)) }
        compose.waitForIdle()
        waitStudio("document.querySelectorAll('.ch').length===2")
        assertEquals("Завтра · −45 хв", studioText(".ch:last-child .diff"))
        assertEquals("Дані сенсора", studioText(".sensor-readings h2"))
        revealStudio(".chg")
        studioCapture("v17-revisions")
    }

    @Test fun homeOffersReconnectOnlyAfterSessionFailure() {
        compose.showStudio(scenario().copy(error = "Код або підключення вже не діють. Під’єднайся знову."))
        compose.onNodeWithText("Під’єднатись знову").assertIsDisplayed().performClick()
        compose.onNodeWithText("Продовжити").assertIsDisplayed()
        compose.onNodeWithText("Назад").performClick()
        compose.onNodeWithText("Продовжити").assertDoesNotExist()
    }
}
