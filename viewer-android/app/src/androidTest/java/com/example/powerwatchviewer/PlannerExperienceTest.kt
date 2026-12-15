package com.example.powerwatchviewer

import android.Manifest
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate

class PlannerExperienceTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val permission = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

    private fun fixture(off: Boolean = false): ViewerState {
        val now = System.currentTimeMillis()
        val date = LocalDate.now(Kyiv)
        val start = date.atStartOfDay(Kyiv).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()
        fun iso(at: Long) = Instant.ofEpochMilli(at).toString()
        fun segment(a: Long, b: Long, state: String) = JSONObject().put("start", iso(a)).put("end", iso(b)).put("state", state)
        val slots = JSONArray()
        var cursor = if (off) maxOf(start, now - 100 * 60000) else now + 30 * 60000
        val finish = now + (if (off) 132 else 150) * 60000
        val transition = if (off) maxOf(start, now - 65 * 60000) else start
        while (cursor < finish) {
            val day = Instant.ofEpochMilli(cursor).atZone(Kyiv).toLocalDate()
            val boundary = minOf(finish, day.plusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli())
            slots.put(JSONObject().put("date_local", day.toString()).put("status", "ScheduleApplies")
                .put("start_utc", iso(cursor)).put("end_utc", iso(boundary)))
            cursor = boundary
        }
        val days = JSONArray()
        for (n in 0..1) {
            val selected = date.plusDays(n.toLong()).toString()
            days.put(JSONObject().put("date_local", selected).put("status",
                if (slots.objects().any { it.optString("date_local") == selected }) "ScheduleApplies" else "NoOutages"))
        }
        val observed = now - 1000
        val state = if (off) "POWER_OFF" else "POWER_ON"
        val device = JSONObject().put("device_id", "TEST").put("effective_state", state)
            .put("last_known_state", state).put("last_observed_at", iso(observed)).put("last_transition_at", iso(transition))
        val actual = JSONArray()
        if (off) actual.put(segment(start, transition, "POWER_ON"))
        actual.put(segment(transition, observed, state)).put(segment(observed, end, "UNKNOWN"))
        val timeline = JSONObject().put("date_local", date.toString()).put("start", iso(start)).put("end", iso(end))
            .put("day_status", days.getJSONObject(0).getString("status")).put("schedule_state", "ScheduleApplies")
            .put("schedule_verified", true).put("schedule_checked_at", iso(now)).put("plan_basis", "current").put("planned", slots)
            .put("segments", actual)
            .put("actual_outage_minutes", if (off) (observed - transition) / 60000.0 else 0.0)
            .put("actual_on_minutes", ((if (off) transition else observed) - start) / 60000.0)
            .put("observed_minutes", (observed - start) / 60000.0).put("unknown_minutes", 1)
        return ViewerState(connected = true, group = "TEST", location = "TEST · Локація", deviceId = "TEST",
            status = JSONObject().put("sensor_schedule_group", "TEST").put("devices", JSONArray().put(device)),
            schedule = JSONObject().put("group", "TEST").put("state", "FRESH").put("fetched_at", iso(now)).put("days", days).put("slots", slots),
            timeline = timeline)
    }

    private fun show(width: Int = 393, font: Float = 1f) {
        val s = fixture()
        render(s, width, font)
    }

    private fun render(s: ViewerState, width: Int, font: Float, instance: () -> Int = { 0 }) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, font)) {
                PowerTheme {
                    Column(Modifier.requiredWidth(width.dp).fillMaxHeight()) {
                        Text("TEST · ${BuildConfig.VERSION_NAME} · ДЕМО", Modifier.fillMaxWidth().background(Color(0xFF29354A)), color = Color.White)
                        Box(Modifier.weight(1f)) { key(instance()) { ViewerScreen(s, null) } }
                    }
                }
            }
        }
    }

    @Test fun oneHomeOpensTheUnifiedHistoryAndReturns() {
        show()
        compose.onNodeWithText("До вимкнення").assertIsDisplayed()
        compose.onNodeWithText("TEST · Локація").assertDoesNotExist()
        compose.onNodeWithContentDescription("Оновити").assertDoesNotExist()
        compose.onNodeWithText("Зміни").assertDoesNotExist()
        compose.onNodeWithText("Аналітика").assertDoesNotExist()
        capture("arc-home-dark.png")
        compose.onNodeWithContentDescription("Налаштування").performClick()
        compose.onNodeWithText("Історія").performClick()
        compose.onNodeWithText("Статистика").assertExists()
        compose.onNodeWithText("Зміни графіка").performClick()
        compose.onNodeWithText("Архів графіка").assertExists()
        capture("100-history-changes.png")
        compose.onNodeWithContentDescription("Назад").performClick()
        compose.onNodeWithText("До вимкнення").assertIsDisplayed()
    }

    @Test fun dialOpensTheDayAndTheCalendarKeepsTomorrowAccessible() {
        show(360)
        compose.onNodeWithText("Найближчі години").assertDoesNotExist()
        compose.onNodeWithContentDescription("Добовий циферблат", substring = true).performScrollTo()
            .performTouchInput { click(androidx.compose.ui.geometry.Offset(center.x, height * .19f)) }
        compose.onNodeWithText("Сьогодні").assertIsDisplayed()
        compose.onNodeWithContentDescription("Наступний день").assertIsDisplayed()
        compose.onNodeWithText("Дані та журнал").assertExists()
    }

    @Test fun outageShowsARealRestorationAndOpensSources() {
        render(fixture(off = true), 400, 1f)
        compose.onNodeWithText("До відновлення").assertIsDisplayed()
        compose.onNodeWithText("2 год 12 хв").assertIsDisplayed()
        compose.onNodeWithText("Відновлення").assertExists()
        compose.onNodeWithText("Вимкнення").assertExists()
        capture("arc-outage-dark.png")
        compose.onNodeWithText("До відновлення").performClick()
        compose.onNodeWithText("Sensor · фактичний стан").assertIsDisplayed()
    }

    @Test fun measuredDayRemainsAccessibleFromTheComparison() {
        show(430)
        compose.onNodeWithText("До вимкнення").assertIsDisplayed()
        compose.onNodeWithText("Світло сьогодні").assertExists()
        compose.onNodeWithContentDescription("План і факт").performScrollTo().performClick()
        compose.onNodeWithText("Перебіг дня").performClick()
        compose.onNode(hasContentDescription("Факт: Світло є", substring = true)).assertExists()
        capture("100-measured-day.png")
    }

    @Test fun narrowLargeFontKeepsPrimaryActionsReachable() {
        show(320, 1.5f)
        compose.onNodeWithContentDescription("Налаштування").assertIsDisplayed()
        compose.onNodeWithText("До вимкнення").assertIsDisplayed()
        compose.onNodeWithText("Вимкнення").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("План і факт").performScrollTo().assertIsDisplayed()
        capture("arc-balance-320-large.png")
        compose.onNodeWithText("Світло є").performScrollTo().assertIsDisplayed()
        capture("arc-home-320-large.png")
        compose.onNodeWithContentDescription("Налаштування").performClick()
        compose.onNodeWithText("Історія").performClick()
        compose.onNodeWithText("Статистика").assertExists()
        capture("100-history-320-large.png")
    }

    @Test fun lightThemeRecolorsTheScreenAndPersistsAcrossRemount() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("viewer-appearance", 0)
        val original = prefs.getBoolean("dark", true)
        val instance = mutableIntStateOf(0)
        prefs.edit().putBoolean("dark", true).commit()
        try {
            render(fixture(), 393, 1f) { instance.intValue }
            val dark = compose.onRoot().captureToImage().asAndroidBitmap().getPixel(8, 150)
            compose.onNodeWithContentDescription("Налаштування").performClick()
            compose.onNodeWithText("Світла тема").performClick()
            compose.onNodeWithContentDescription("Назад").performClick()
            val light = compose.onRoot().captureToImage().asAndroidBitmap().getPixel(8, 150)
            org.junit.Assert.assertTrue(android.graphics.Color.luminance(light) > android.graphics.Color.luminance(dark))
            compose.runOnIdle { instance.intValue++ }
            capture("arc-home-light.png")
            compose.onNodeWithContentDescription("Налаштування").performClick()
            compose.onNodeWithText("Темна тема").assertIsDisplayed().performClick()
            compose.onNodeWithText("Світла тема").assertIsDisplayed()
        } finally {
            prefs.edit().putBoolean("dark", original).commit()
        }
    }

    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "ui-tests").apply { mkdirs() }
        File(folder, name).outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
