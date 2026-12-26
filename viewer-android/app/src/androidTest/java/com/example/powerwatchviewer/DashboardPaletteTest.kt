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

            val ice = compose.onNodeWithContentDescription("Лід і бурштин")
            val mint = compose.onNodeWithContentDescription("Мʼята й корал")
            ice.performScrollTo().assertIsDisplayed().assertIsSelected()
            mint.assertIsNotSelected()
            for ((name, storedKey) in listOf(
                "Лимон і малина" to "lemon_lavender",
                "Нефрит і персик" to "peach_jade",
                "Сапфір і троянда" to "rose_sapphire"
            )) {
                val swatch = compose.onNodeWithContentDescription(name)
                swatch.assertIsDisplayed().assertIsNotSelected().performClick().assertIsSelected()
                assertEquals(storedKey, preferences.getString(preferenceKey, null))
            }

            mint.performClick().assertIsSelected()
            ice.assertIsNotSelected()
            assertEquals("mint_coral", preferences.getString(preferenceKey, null))

            compose.runOnIdle { instance.intValue++ }
            mint.performScrollTo().assertIsDisplayed().assertIsSelected()
            ice.assertIsNotSelected()
        } finally {
            preferences.edit().putString(preferenceKey, previous).commit()
        }
    }
}
