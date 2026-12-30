package com.example.powerwatchviewer

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.powerwatchviewer.StudioFixtures.revision
import com.example.powerwatchviewer.StudioFixtures.scenario
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DaylightTest {
    @get:Rule val compose = createComposeRule()

    @Test fun scheduleRendersBeforeTheSensorTimelineArrives() {
        compose.showStudio(scenario(off = true, until = 885).copy(timeline = null))
        studioCount(".dial", 1)
        studioCount(".sensor-readings", 0)
        assertEquals("14:45", studioText(".events .t"))
        assertEquals("—", studioText(".summary strong"))
    }

    @Test fun overdueMainShowsTheDelayAndKeepsMeasuredDetailsAccessible() {
        compose.showStudio(scenario(off = true, until = 869))
        assertTrue(studioText(".eta").contains("Затримка"))
        assertEquals("1 хв", studioText(".eta b"))
        studioExcludes("TEST private location", "Твій день", "Найближча ніч", "≥")
        studioCapture("v17-late")
        tapStudio(".row.active")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Зрозуміло").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("13:00 — зараз").assertExists()
        compose.onNodeWithText("Виміряно 1 год 30 хв").assertExists()
        compose.onNodeWithText("Зрозуміло").assertIsDisplayed()
        compose.onNodeWithContentDescription("Точний час і джерела").assertDoesNotExist()
    }

    @Test fun newPlannedOutageReplacesTheOverdueRestorationOnTheMainDial() {
        val state = scenario(off = true, until = 865)
        state.schedule!!.getJSONArray("slots").put(1, StudioFixtures.slot(869, 900))
        compose.showStudio(state)
        assertTrue(studioText(".eta").contains("Буде через"))
        assertEquals("30 хв", studioText(".eta b"))
        studioExcludes("Затримка", "За графіком о")
    }

    @Test fun unavailableSensorDoesNotClaimOverdueOrCurrentMeasuredInterval() {
        compose.showStudio(scenario(off = true, observed = 854, until = 869))
        assertEquals("Немає даних", studioText(".status"))
        studioCount(".row.active", 0)
        studioCount(".eta b", 0)
        studioExcludes("Затримка", "зараз")
        studioCapture("v17-unknown")
    }

    @Test fun changeShowsExactAffectedHoursAboveBeforeAndAfterTracks() {
        compose.showStudio(scenario().copy(changes = listOf(revision(30, finish = 1440))), width = 480)
        assertEquals("19:00–24:00", studioText(".ch s"))
        assertEquals("18:30–24:00", studioText(".ch .nw"))
        assertEquals("+30 хв", studioText(".ch .diff"))
        studioExcludes("Нові години")
        tapStudio(".ch")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Стало").fetchSemanticsNodes().isNotEmpty() }
        val edit = compose.onNodeWithText("18:30–19:00", substring = true).fetchSemanticsNode()
        val before = compose.onNodeWithText("Було").fetchSemanticsNode()
        assertTrue(edit.positionInRoot.y < before.positionInRoot.y)
        compose.onNodeWithContentDescription("Джерела зміни").assertDoesNotExist()
        studioCapture("v17-revision-window")
    }

    @Test fun narrowLargeFontKeepsCurrentHoursAndDetailsReachable() {
        compose.showStudio(scenario(off = true, until = 885), width = 320, font = 1.5f)
        assertEquals("15 хв", studioText(".eta b"))
        studioCapture("v17-narrow-late")
        tapStudio(".row.active")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Зрозуміло").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Зрозуміло").assertIsDisplayed().performClick()
        compose.onNodeWithText("Зрозуміло").assertDoesNotExist()
        revealStudio(".stats")
    }
}
