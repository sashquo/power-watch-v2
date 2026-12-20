package com.example.powerwatchviewer

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.Instant

class DashboardPaletteTest {
    @get:Rule val compose = createComposeRule()

    @Test fun footerPalettesSwitchAndRemainSelectedWhenHomeRemounts() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("viewer-appearance", 0)
        val preferenceKey = "accent-palette"
        val previous = preferences.getString(preferenceKey, null)
        preferences.edit().remove(preferenceKey).commit()

        try {
            val instance = mutableIntStateOf(0)
            val reading = JSONObject().put("device_id", "TEST").put("effective_state", "POWER_ON")
                .put("last_known_state", "POWER_ON").put("last_observed_at", Instant.now().toString())
            val state = ViewerState(
                connected = true,
                deviceId = "TEST",
                status = JSONObject().put("devices", JSONArray().put(reading))
            )
            compose.setContent { key(instance.intValue) { ViewerScreen(state, null) } }

            val amber = compose.onNodeWithContentDescription("Бурштин і лід")
            val mint = compose.onNodeWithContentDescription("Мʼята й корал")
            amber.performScrollTo().assertIsDisplayed().assertIsSelected()
            mint.assertIsNotSelected()
            for (name in listOf("Лимон і лаванда", "Персик і нефрит", "Троянда й сапфір")) {
                compose.onNodeWithContentDescription(name).assertIsDisplayed().assertIsNotSelected()
            }

            mint.performClick().assertIsSelected()
            amber.assertIsNotSelected()
            assertEquals("mint_coral", preferences.getString(preferenceKey, null))

            compose.runOnIdle { instance.intValue++ }
            mint.performScrollTo().assertIsDisplayed().assertIsSelected()
            amber.assertIsNotSelected()
        } finally {
            preferences.edit().putString(preferenceKey, previous).commit()
        }
    }
}
