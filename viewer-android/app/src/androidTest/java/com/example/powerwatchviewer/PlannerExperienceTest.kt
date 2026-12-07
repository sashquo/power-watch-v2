package com.example.powerwatchviewer

import android.Manifest
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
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

    private fun fixture(): ViewerState {
        val now = System.currentTimeMillis()
        val date = LocalDate.now(Kyiv)
        val start = date.atStartOfDay(Kyiv).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()
        fun iso(at: Long) = Instant.ofEpochMilli(at).toString()
        fun segment(a: Long, b: Long, state: String) = JSONObject().put("start", iso(a)).put("end", iso(b)).put("state", state)
        val slots = JSONArray()
        var cursor = now + 30 * 60000
        val finish = now + 150 * 60000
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
        val device = JSONObject().put("device_id", "TEST").put("effective_state", "POWER_ON")
            .put("last_known_state", "POWER_ON").put("last_observed_at", iso(observed)).put("last_transition_at", iso(start))
        val timeline = JSONObject().put("date_local", date.toString()).put("start", iso(start)).put("end", iso(end))
            .put("day_status", days.getJSONObject(0).getString("status")).put("schedule_state", "ScheduleApplies")
            .put("schedule_verified", true).put("schedule_checked_at", iso(now)).put("plan_basis", "current").put("planned", slots)
            .put("segments", JSONArray().put(segment(start, observed, "POWER_ON")).put(segment(observed, end, "UNKNOWN")))
            .put("actual_outage_minutes", 0).put("actual_on_minutes", (observed - start) / 60000.0)
            .put("observed_minutes", (observed - start) / 60000.0).put("unknown_minutes", 1)
        return ViewerState(connected = true, group = "TEST", location = "TEST · Локація", deviceId = "TEST",
            status = JSONObject().put("sensor_schedule_group", "TEST").put("devices", JSONArray().put(device)),
            schedule = JSONObject().put("group", "TEST").put("state", "FRESH").put("fetched_at", iso(now)).put("days", days).put("slots", slots),
            timeline = timeline)
    }

    private fun show(width: Int = 393, font: Float = 1f) {
        val s = fixture()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, font)) {
                PowerTheme {
                    Column(Modifier.requiredWidth(width.dp).fillMaxHeight()) {
                        Text("TEST · 1.0.0 · ДЕМО", Modifier.fillMaxWidth().background(Color(0xFF29354A)), color = Color.White)
                        Box(Modifier.weight(1f)) { ViewerScreen(s, null) }
                    }
                }
            }
        }
    }

    @Test fun oneHomeOpensTheUnifiedHistoryAndReturns() {
        show()
        compose.onNodeWithText("Світло є").assertIsDisplayed()
        compose.onNodeWithText("До відключення").assertIsDisplayed()
        compose.onNodeWithText("Зміни").assertDoesNotExist()
        compose.onNodeWithText("Аналітика").assertDoesNotExist()
        capture("100-home-393.png")
        compose.onNodeWithContentDescription("Історія", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Статистика").assertExists()
        compose.onNodeWithText("Зміни графіка").performClick()
        compose.onNodeWithText("Архів графіка").assertExists()
        capture("100-history-changes.png")
        compose.onNodeWithContentDescription("Назад").performClick()
        compose.onNodeWithText("Світло є").assertIsDisplayed()
    }

    @Test fun tomorrowSelectionRemovesCurrentSensorHeroAndKeepsPlanDetails() {
        show()
        compose.onNodeWithText("Завтра", useUnmergedTree = true).performClick()
        compose.onNodeWithText("До відключення").assertDoesNotExist()
        compose.onNodeWithText("За графіком").assertExists()
        compose.onNodeWithText("План і факт").performClick()
        compose.onNodeWithText("Дані та журнал").assertExists()
    }

    @Test fun measuredDayAndSourcesRemainAccessibleFromHome() {
        show()
        compose.onNodeWithContentDescription("Джерела та актуальність").performClick()
        compose.onNodeWithText("Sensor · фактичний стан").assertIsDisplayed()
        compose.onNodeWithText("Зрозуміло").performClick()
        compose.onNodeWithContentDescription("Факт за день").performScrollTo().performClick()
        compose.onNodeWithText("Перебіг дня").performClick()
        compose.onNode(hasContentDescription("Факт: Світло є", substring = true)).assertExists()
        capture("100-measured-day.png")
    }

    @Test fun narrowLargeFontKeepsPrimaryActionsReachable() {
        show(320, 1.5f)
        compose.onNodeWithContentDescription("Налаштування").assertIsDisplayed()
        compose.onNodeWithText("До відключення").assertIsDisplayed()
        compose.onNodeWithText("Завтра").performScrollTo().assertIsDisplayed()
        capture("100-home-320-large.png")
        compose.onNodeWithText("Історія та статистика").performScrollTo().performClick()
        compose.onNodeWithText("Статистика").assertExists()
        capture("100-history-320-large.png")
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
