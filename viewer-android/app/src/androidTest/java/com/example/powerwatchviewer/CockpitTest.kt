package com.example.powerwatchviewer

import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.powerwatchviewer.StudioFixtures.revision
import com.example.powerwatchviewer.StudioFixtures.scenario
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CockpitTest {
    @get:Rule val compose = createComposeRule()

    @Test fun mainKeepsMeasuredIntervalsWithoutHistoryOrAnalyticsNavigation() {
        compose.showStudio(scenario())
        studioExcludes("Аналітика", "Інші розділи", "Більше про цей день", "Історія", "Статистика", "Налаштування")
        studioCount(".row.active", 1)
        studioCapture("v17-readings")
        revealStudio(".sensor-readings")
        assertEquals("Дані сенсора", studioText(".sensor-readings h2"))
    }

    @Test fun compactOffAndLargeTypeKeepTimelineAndControlsReachable() {
        compose.showStudio(scenario(off = true), width = 320, font = 1.5f)
        assertEquals("Світла немає", studioText(".status"))
        studioCount(".dial[role=button] svg[aria-label]", 1)
        studioCapture("v17-off-compact")
        assertEquals("true", studioEval("""Array.from(document.querySelectorAll('.ev .t,.ev .k')).every(n=>
            n.scrollWidth<=n.clientWidth+1 && n.getBoundingClientRect().height<1.55*parseFloat(getComputedStyle(n).fontSize)*1.5)"""))
        revealStudio(".stats")
        studioCount(".stats .summary", 2)
        studioExcludes("Точні інтервали")
    }

    @Test fun confirmedRevisionAppearsOnDashboardWithoutAnArchiveRoute() {
        compose.showStudio(scenario().copy(changes = listOf(revision(120))), width = 480)
        studioCount(".plan-day", 2)
        revealStudio(".chg")
        assertEquals("19:00–23:00", studioText(".ch s"))
        assertEquals("17:00–23:00", studioText(".ch .nw"))
        assertEquals("+2 год", studioText(".ch .diff"))
        studioExcludes("Архів графіка", "Усі")
        studioCapture("v17-change-wide")
    }

    @Test fun offlineUnknownNeverDisplaysDirectionalCountdown() {
        compose.showStudio(scenario(stale = true, observed = 810).copy(offline = true))
        assertEquals("Немає даних", studioText(".status"))
        studioCount(".eta b", 0)
        compose.onNodeWithText("Офлайн · збережені дані").assertExists()
        studioCapture("v17-unknown-offline")
    }

    @Test fun staleHeroHasNoContradictorySavedForecast() {
        compose.showStudio(scenario(off = true, stale = true, until = 900))
        assertEquals("Світла немає", studioText(".status"))
        assertEquals("Збережений графік", studioText(".eta"))
        studioCount(".eta b", 0)
        assertEquals("15:00", studioText(".ev .t"))
        assertEquals("Збережено", studioText(".ev .s"))
        studioCapture("v17-stale-clock")
    }
}
