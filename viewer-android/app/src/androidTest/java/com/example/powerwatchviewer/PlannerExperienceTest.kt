package com.example.powerwatchviewer

import android.Manifest
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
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

    @Test fun readingsAreOnHomeWithoutAnArchiveOrLegacyStatistics() {
        show()
        compose.onNodeWithText("До вимкнення за графіком").assertIsDisplayed()
        compose.onNodeWithText("TEST · Локація").assertDoesNotExist()
        compose.onNodeWithContentDescription("Оновити").assertDoesNotExist()
        compose.onNodeWithText("Зміни").assertDoesNotExist()
        compose.onNodeWithText("Аналітика").assertDoesNotExist()
        compose.onNodeWithText("POWER WATCH").assertDoesNotExist()
        compose.onNodeWithContentDescription("Налаштування").assertDoesNotExist()
        compose.onNodeWithText("Дані сенсора").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Історія").assertDoesNotExist()
        compose.onNodeWithText("Історія сенсора").assertDoesNotExist()
        compose.onNodeWithText("Статистика").assertDoesNotExist()
        compose.onNodeWithContentDescription("Деталі статистики").assertDoesNotExist()
        compose.onNodeWithText("До вимкнення за графіком").performScrollTo().assertIsDisplayed()
    }

    @Test fun dialKeepsItsAppearanceWithoutAnOldDayDetailsAction() {
        show(360)
        compose.onNodeWithText("Найближчі години").assertDoesNotExist()
        compose.onNodeWithContentDescription("Добовий циферблат", substring = true).assert(!hasClickAction())
        compose.onNodeWithText("Факт").assertDoesNotExist()
        compose.onNodeWithText("Графік").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Зараз ", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Деталі дня").assertDoesNotExist()
    }

    @Test fun outageShowsARealRestorationWithoutTheSourcesMenu() {
        render(fixture(off = true), 400, 1f)
        compose.onNodeWithText("До відновлення за графіком").assertIsDisplayed()
        compose.onNodeWithText("2 год 12 хв").assertIsDisplayed()
        compose.onNodeWithText("Відновлення").assertExists()
        compose.onNodeWithText("Вимкнення").assertExists()
        compose.onAllNodesWithText("через", substring = true).assertCountEquals(0)
        capture("viewer143-home-off.png")
        compose.onNodeWithText("До відновлення за графіком").assert(!hasClickAction())
        compose.onNodeWithContentDescription("Джерела та актуальність").assertDoesNotExist()
    }

    @Test fun summaryShowsTwoDailyTotalsAndTheMeasuredAndRemainingParts() {
        show()
        compose.onNodeWithText("Дані сенсора").assertExists()
        compose.onNodeWithText("Зі світлом").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Без світла").assertExists()
        compose.onAllNodesWithText("Було").assertCountEquals(2)
        compose.onAllNodesWithText("Ще").assertCountEquals(2)
        compose.onAllNodesWithText("2 год").assertCountEquals(2)
        compose.onNodeWithContentDescription("Відкрити план і факт").assertDoesNotExist()
        compose.onNodeWithText("Разом за добу", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Без даних сенсора", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Доба ·", substring = true).assertDoesNotExist()
        compose.onAllNodesWithText("Ще").onLast().performScrollTo().assertIsDisplayed()
        capture("viewer144-totals.png")
    }

    @Test fun narrowLargeFontKeepsPrimaryActionsReachable() {
        show(320, 1.5f)
        compose.onNodeWithContentDescription("Налаштування").assertDoesNotExist()
        compose.onNodeWithText("До вимкнення за графіком").assertIsDisplayed()
        compose.onNodeWithText("Вимкнення").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Підсумок дня").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Ще").onLast().performScrollTo().assertIsDisplayed()
        capture("viewer144-totals-large.png")
        compose.onNodeWithText("Світло є").performScrollTo().assertIsDisplayed()
        capture("v9-home-320-large.png")
        compose.onNodeWithText("Дані сенсора").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Історія").assertDoesNotExist()
        compose.onNodeWithText("Статистика").assertDoesNotExist()
    }

    @Test fun scheduleChangeCardsDistinguishFirstPublicationIncreaseAndDecrease() {
        val time = Instant.now()
        val date = time.atZone(Kyiv).toLocalDate()
        fun edit(date: LocalDate, delta: Int?, at: Instant): JSONObject {
            fun snapshot(startMinute: Int): JSONObject {
                val start = date.atStartOfDay(Kyiv).toInstant()
                return JSONObject().put("status", "ScheduleApplies").put("slots", JSONArray().put(JSONObject()
                    .put("start_utc", start.plusSeconds(startMinute * 60L).toString())
                    .put("end_utc", start.plusSeconds(23 * 3600L).toString())))
            }
            val day = JSONObject().put("date_local", date.toString())
                .put("after", snapshot(19 * 60 - (delta ?: 0)))
            val item = JSONObject().put("type", if (delta == null) "published" else "shift")
            if (delta != null) {
                day.put("before", snapshot(19 * 60)).put("comparable", true).put("delta_minutes", delta)
                item.put("duration_delta_minutes", delta)
            }
            return JSONObject().put("id", "TEST-${at.toEpochMilli()}").put("group", "TEST")
                .put("detected_at", at.toString()).put("days", JSONArray().put(day.put("changes", JSONArray().put(item))))
        }
        val base = fixture()
        val days = JSONArray()
        val slots = JSONArray()
        for (offset in 0L..1L) {
            val planDate = date.plusDays(offset)
            val midnight = planDate.atStartOfDay(Kyiv).toInstant()
            days.put(JSONObject().put("date_local", planDate.toString()).put("status", "ScheduleApplies"))
            slots.put(JSONObject().put("date_local", planDate.toString()).put("status", "ScheduleApplies")
                .put("start_utc", midnight.plusSeconds((if (offset == 0L) 450 else 540) * 60L).toString())
                .put("end_utc", midnight.plusSeconds((if (offset == 0L) 690 else 720) * 60L).toString()))
            if (offset == 0L) {
                slots.put(JSONObject().put("date_local", planDate.toString()).put("status", "ScheduleApplies")
                    .put("start_utc", midnight.plusSeconds(3 * 3600L).toString())
                    .put("end_utc", midnight.plusSeconds(6 * 3600L).toString()))
            }
        }
        base.schedule!!.put("days", days).put("slots", slots)
        var updates by androidx.compose.runtime.mutableStateOf(listOf(
            edit(date.minusDays(1), 60, time.plusSeconds(1)),
            edit(date.plusDays(1), null, time)
        ))
        compose.setContent {
            PowerTheme { ViewerScreen(base.copy(changes = updates), null) }
        }
        compose.onNodeWithText("Графік").assertExists()
        compose.onNodeWithText("Зміни графіка").assertDoesNotExist()
        compose.onNodeWithText("Сьогодні").assertExists()
        compose.onAllNodesWithText("Завтра").onLast().assertExists()
        compose.onNodeWithText("Вчора").assertDoesNotExist()
        compose.onNodeWithText("Стало").assertDoesNotExist()
        compose.onNodeWithText("Усі").assertDoesNotExist()
        compose.onNodeWithText("9–12").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("3–6").assertIsDisplayed()
        val todayHours = compose.onNode(hasText("7:30–11:30") and hasContentDescription("07:30–11:30"))
            .assertIsDisplayed().fetchSemanticsNode()
        val todayTrack = compose.onNodeWithContentDescription("Сьогодні: ", substring = true)
            .assertIsDisplayed().fetchSemanticsNode()
        org.junit.Assert.assertTrue(todayHours.positionInRoot.y < todayTrack.positionInRoot.y)
        capture("viewer146-schedule.png")

        compose.runOnIdle { updates = listOf(edit(date, 30, time), edit(date.plusDays(1), null, time.minusSeconds(60))) }
        compose.onNodeWithContentDescription("Більше без світла").assertExists()
        compose.onNodeWithText("Зміни графіка").assertExists()
        compose.onAllNodesWithText("Стало").assertCountEquals(1)
        compose.onNodeWithText("+30 хв").performScrollTo().assertIsDisplayed()

        compose.runOnIdle { updates = listOf(edit(date, 30, time), edit(date.plusDays(1), -45, time.minusSeconds(60))) }
        compose.onNodeWithContentDescription("Менше без світла").assertExists()
        compose.onNodeWithText("−45 хв").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Дані сенсора").assertExists()
        capture("viewer146-revisions.png")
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
