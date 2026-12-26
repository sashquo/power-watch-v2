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
        val planHistory = JSONObject().put("group", "TEST").put("days", JSONObject()
            .put(date.minusDays(1).toString(), JSONObject().put("change", JSONObject()
                .put("kind", "shifted").put("delta_minutes", 0)))
            .put(date.toString(), JSONObject()
                .put("initial", JSONObject().put("date_local", date.toString()).put("day_status", "ScheduleApplies")
                    .put("planned", JSONArray().put(JSONObject().put("start_utc", iso(start + 3_600_000))
                        .put("end_utc", iso(start + 3 * 3_600_000)).put("status", "ScheduleApplies")))
                    .put("fetched_at", iso(start - 60_000)).put("first_publication_fallback", false))
                .put("change", JSONObject().put("kind", "duration_changed").put("delta_minutes", 90)))
            .put(date.plusDays(1).toString(), JSONObject().put("change", JSONObject()
                .put("kind", "duration_changed").put("delta_minutes", -120))))
        return ViewerState(connected = true, group = "TEST", location = "TEST · Локація", deviceId = "TEST",
            status = JSONObject().put("sensor_schedule_group", "TEST").put("devices", JSONArray().put(device)),
            schedule = JSONObject().put("group", "TEST").put("state", "FRESH").put("fetched_at", iso(now)).put("days", days).put("slots", slots),
            timeline = timeline, homePlanHistory = planHistory)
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

    @Test fun homeKeepsTheApprovedDialAndNoLongerOpensSecondaryScreens() {
        show()
        compose.onNodeWithText("До вимкнення за графіком").assertIsDisplayed()
        compose.onNodeWithText("TEST · Локація").assertDoesNotExist()
        compose.onNodeWithContentDescription("Оновити").assertDoesNotExist()
        compose.onNodeWithText("Зміни").assertDoesNotExist()
        compose.onNodeWithText("Аналітика").assertDoesNotExist()
        compose.onNodeWithText("POWER WATCH").assertDoesNotExist()
        compose.onNodeWithContentDescription("Налаштування").assertDoesNotExist()
        capture("after-home.png")
        compose.onNodeWithText("Історія").assertDoesNotExist()
        compose.onNodeWithText("Статистика").assertDoesNotExist()
        compose.onNodeWithText("Архів графіка").assertDoesNotExist()
        compose.onNodeWithContentDescription("Добовий циферблат", substring = true)
            .assert(!hasClickAction())
    }

    @Test fun onlyThreeDatesSwitchTheLatestChangeInline() {
        show()
        compose.onNodeWithText("Сьогодні").performScrollTo().assertIsSelected()
        compose.onNodeWithText("Новий графік · Сьогодні").assertExists()
        compose.onNodeWithText("+1 год 30 хв без світла").assertExists()
        compose.onNodeWithText("Учора").performClick().assertIsSelected()
        compose.onNodeWithText("Змінено час відключень").assertExists()
        compose.onNodeWithText("Завтра").performClick().assertIsSelected()
        compose.onNodeWithText("−2 год без світла").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Новий графік · Завтра").assertIsDisplayed()
        compose.onNodeWithText("Зміни графіка").assertExists()
        compose.onNodeWithText("Архів графіка").assertDoesNotExist()
        capture("after-changes.png")
    }

    @Test fun outageShowsARealRestorationWithoutOpeningAnOldSourcesMenu() {
        render(fixture(off = true), 400, 1f)
        compose.onNodeWithText("До відновлення за графіком").assertIsDisplayed()
        compose.onNodeWithText("2 год 12 хв").assertIsDisplayed()
        compose.onNodeWithText("Відновлення").assertExists()
        compose.onNodeWithText("Вимкнення").assertExists()
        compose.onAllNodesWithText("через", substring = true).assertCountEquals(0)
        capture("after-home-off.png")
        compose.onNodeWithText("До відновлення за графіком").assert(!hasClickAction())
        compose.onNodeWithContentDescription("Джерела та актуальність").assertDoesNotExist()
    }

    @Test fun summaryShowsBaselineActualAndBothRemainingDurations() {
        show()
        compose.onNodeWithText("До вимкнення за графіком").assertIsDisplayed()
        compose.onNodeWithText("Підсумок дня").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Заплановано відключень").assertExists()
        compose.onAllNodesWithText("2 год").onFirst().assertExists()
        compose.onNodeWithText("Фактично без світла").assertExists()
        compose.onNodeWithText("0 хв").assertExists()
        compose.onNodeWithText("До кінця дня за графіком").assertExists()
        compose.onNodeWithText("Зі світлом").assertExists()
        compose.onNodeWithText("Без світла").assertExists()
        compose.onNodeWithText("План і факт").assertDoesNotExist()
        capture("after-summary.png")
    }

    @Test fun narrowLargeFontKeepsPrimaryActionsReachable() {
        show(320, 1.5f)
        compose.onNodeWithContentDescription("Налаштування").assertDoesNotExist()
        compose.onNodeWithText("До вимкнення за графіком").assertIsDisplayed()
        compose.onNodeWithText("Вимкнення").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("До кінця дня за графіком").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Без світла").performScrollTo().assertIsDisplayed()
        capture("after-summary-large.png")
        compose.onNodeWithText("Світло є").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Завтра").performScrollTo().performClick().assertIsSelected()
    }

    @Test fun homeOffersReconnectOnlyAfterSessionFailure() {
        render(fixture().copy(error = "Код або підключення вже не діють. Під’єднайся знову."), 393, 1f)
        compose.onNodeWithText("Під’єднатись знову").performScrollTo().performClick()
        compose.onNodeWithText("Продовжити").assertIsDisplayed()
        compose.onNodeWithText("Назад").performClick()
        compose.onNodeWithText("Продовжити").assertDoesNotExist()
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
