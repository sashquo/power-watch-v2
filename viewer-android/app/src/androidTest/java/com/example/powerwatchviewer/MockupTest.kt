package com.example.powerwatchviewer

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.powerwatchviewer.StudioFixtures.revision
import com.example.powerwatchviewer.StudioFixtures.scenario
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MockupTest {
    @get:Rule val compose = createComposeRule()
    private fun fixture() = scenario(off = true, repeated = true, until = 885)
        .copy(changes = listOf(revision(15), revision(null)))

    @Test fun homeShowsAllCurrentDaySensorMeasurementsAndNoHistoryRoute() {
        compose.showStudio(fixture())
        assertTrue(studioText(".eta").contains("Буде через"))
        assertEquals("Світла немає", studioText(".status"))
        assertEquals("Дані сенсора", studioText(".sensor-readings h2"))
        studioCount(".row[role=button]", 6)
        for (label in listOf("Зі світлом", "Без світла")) {
            assertEquals("3", studioEval("Array.from(document.querySelectorAll('.row small')).filter(n=>n.textContent==='$label').length"))
        }
        studioCount(".stats", 1)
        studioExcludes("TEST private location", "Історія", "7 днів", "Джерела та актуальність")
        studioCapture("v17-six-intervals")
        revealStudio(".sensor-readings")
    }

    @Test fun revisionShowsBeforeAndAfterOnDashboardWithoutArchive() {
        compose.showStudio(fixture())
        revealStudio(".chg")
        studioCount(".ch[role=button]", 1)
        assertEquals("19:00–23:00", studioText(".ch s"))
        assertEquals("18:45–23:00", studioText(".ch .nw"))
        assertEquals("+15 хв", studioText(".ch .diff"))
        studioExcludes("Усі", "Архів графіка")
        studioCapture("v17-revision")
    }

    @Test fun firstPublicationKeepsUpcomingEventsWithoutARevisionCard() {
        compose.showStudio(fixture().copy(changes = listOf(revision(null, offset = 1))))
        revealStudio(".upcoming")
        assertCompactSchedule()
        assertEquals("14:45", studioText(".ev .t"))
        assertEquals("20:00", studioText(".ev:last-child .t"))
        studioCount(".chg", 0)
        studioExcludes("Зміни графіка", "Стало")
        studioCapture("v17-first-publication")
    }

    @Test fun unavailableSensorKeepsMeasuredPastButDoesNotClaimACurrentInterval() {
        compose.showStudio(scenario(off = true, repeated = true, observed = 871))
        assertEquals("Немає даних", studioText(".status"))
        studioCount(".row.active", 0)
        studioCount(".row", 6)
        studioCount(".eta b", 0)
        assertEquals("Відновлення", studioText(".ev .k"))
        studioCapture("v17-future-observation")
    }

    @Test fun narrowLargeFontKeepsControlsAndMeasuredDetailsUsable() {
        compose.showStudio(fixture(), width = 320, font = 1.5f)
        val row = ".sensor-readings .row:last-child"
        revealStudio(row)
        assertTrue(studioEval("document.querySelector('$row').getBoundingClientRect().height").toDouble() >= 48)
        studioCount(".dial[role=button]", 0)
        assertEquals("Відновлення", studioText(".ev .k"))
        studioCapture("v17-narrow-detail")
        assertEquals("true", studioEval("document.querySelector('.chg').scrollWidth<=document.querySelector('.chg').clientWidth+1"))
        tapStudio(row)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Зрозуміло").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("00:00 — 03:00").assertExists()
        compose.onNodeWithText("Зрозуміло").assertIsDisplayed().performClick()
        revealStudio(".upcoming")
        assertCompactSchedule()
        studioExcludes("Історія", "Статистика", "Усі", "Період", "Архів графіка")
    }
}
