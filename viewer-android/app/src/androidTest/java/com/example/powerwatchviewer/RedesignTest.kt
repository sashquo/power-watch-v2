package com.example.powerwatchviewer

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.powerwatchviewer.StudioFixtures.scenario
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RedesignTest {
    @get:Rule val compose = createComposeRule()

    @Test fun offlineHasOneStatusAndRetainsMeasuredTotalsWithoutUnverifiedForecast() {
        val failure = "Не вдалося оновити. Перевір інтернет."
        compose.showStudio(scenario(off = true, stale = true).copy(offline = true, error = failure))
        compose.onAllNodesWithText("Офлайн · збережені дані").assertCountEquals(1)
        compose.onNodeWithText("Зараз офлайн").assertDoesNotExist()
        compose.onNodeWithText(failure).assertDoesNotExist()
        assertEquals("Світла немає", studioText(".status"))
        studioCapture("v17-offline")
        revealStudio(".stats")
        studioCount(".summary strong", 2)
        studioCount(".summary p", 0)
        studioCount(".eta b", 0)
        compose.onNodeWithText("Офлайн · збережені дані").performClick()
        compose.onNodeWithText(failure).assertExists()
    }

    @Test fun plannedWindowsAreRepresentedOnTheDayDial() {
        compose.showStudio(scenario(off = true))
        assertEquals("Світла немає", studioText(".status"))
        studioCount(".dial svg path[stroke-dasharray]", 4)
        studioCount(".dial svg path:not([stroke-dasharray])", 2)
        studioExcludes("Дадуть · Сьогодні")
        studioCapture("v17-plan-dial")
    }
}
