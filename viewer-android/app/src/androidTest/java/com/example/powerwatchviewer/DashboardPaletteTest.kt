package com.example.powerwatchviewer

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.junit4.createComposeRule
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

            val pressed = "document.querySelector('.palettes button[aria-pressed=true]')"
            waitStudio("document.querySelectorAll('.palettes button').length === 5")
            assertEquals("Персик і нефрит", studioEval("$pressed.getAttribute('aria-label')"))
            for ((name, storedKey) in listOf(
                "Бурштин і лід" to "amber_ice",
                "Лимон і лаванда" to "lemon_lavender",
                "Персик і нефрит" to "peach_jade",
                "Троянда й сапфір" to "rose_sapphire",
                "Мʼята й корал" to "mint_coral"
            )) {
                val button = "document.querySelector('.palettes button[aria-label=\"$name\"]')"
                assertEquals("false", studioEval("$button.getAttribute('aria-pressed')"))
                studioEval("$button.scrollIntoView()")
                waitStudio("$button.getBoundingClientRect().bottom <= innerHeight + 1")
                studioEval("$button.click()")
                compose.waitUntil(5_000) { preferences.getString(preferenceKey, null) == storedKey }
                compose.waitForIdle()
                waitStudio("$button.getAttribute('aria-pressed') === 'true'")
                assertEquals("1", studioEval("document.querySelectorAll('.palettes button[aria-pressed=true]').length"))
                assertEquals(storedKey, preferences.getString(preferenceKey, null))
            }
            studioEval("window.wasFirstViewer = true")
            compose.runOnIdle { instance.intValue++ }
            compose.waitForIdle()
            waitStudio("!window.wasFirstViewer && !!$pressed")
            assertEquals("Мʼята й корал", studioEval("$pressed.getAttribute('aria-label')"))
        } finally {
            preferences.edit().putString(preferenceKey, previous).commit()
        }
    }
}
