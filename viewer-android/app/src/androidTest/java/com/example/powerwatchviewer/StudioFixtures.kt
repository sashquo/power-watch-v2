package com.example.powerwatchviewer

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.io.File
import java.time.LocalDate

/** All times are minutes from Kyiv midnight on a fixed, ordinary Tuesday. */
internal object StudioFixtures {
    val date: LocalDate = LocalDate.of(2026, 12, 8)
    private val midnight = date.atStartOfDay(Kyiv).toInstant()
    val now = midnight.plusSeconds(870 * 60L).toEpochMilli()
    fun iso(minute: Int) = midnight.plusSeconds(minute * 60L).toString()

    fun slot(from: Int, to: Int) = JSONObject().put("status", "ScheduleApplies")
        .put("start_utc", iso(from)).put("end_utc", iso(to))

    fun scenario(
        off: Boolean = false, stale: Boolean = false, observed: Int = 870,
        repeated: Boolean = false, until: Int = 960
    ): ViewerState {
        val power = if (off) "POWER_OFF" else "POWER_ON"
        val edges = when {
            repeated -> listOf(0, 180, 360, 480, 660, 780, 870)
            off -> listOf(0, 780, 870)
            else -> listOf(0, 870)
        }
        val segments = JSONArray(edges.zipWithNext().mapIndexed { index, (a, b) ->
            JSONObject().put("start", iso(a)).put("end", iso(b))
                .put("state", if (index % 2 == 0) "POWER_ON" else "POWER_OFF")
        })
        val timeline = JSONObject().put("date_local", date.toString()).put("device_id", "TEST")
            .put("start", iso(0)).put("end", iso(1440)).put("measured_until", iso(870))
            .put("segments", segments)
        val device = JSONObject().put("device_id", "TEST").put("last_observed_at", iso(observed))
            .put("last_transition_at", iso(edges[edges.lastIndex - 1]))
            .put("last_known_state", power).put("effective_state", power)
        val days = JSONArray((0L..1L).map {
            JSONObject().put("date_local", date.plusDays(it).toString()).put("status", "ScheduleApplies")
        })
        val slots = if (off) JSONArray().put(slot(780, until)).put(slot(1200, 1380))
            else JSONArray().put(slot(900, 1020))
        slots.put(slot(1500, 1620))
        val schedule = JSONObject().put("days", days).put("slots", slots).put("group", "TEST")
            .put("fetched_at", iso(if (stale) 810 else 868)).put("state", if (stale) "STALE" else "FRESH")
        return ViewerState(connected = true, deviceId = "TEST", location = "TEST private location",
            group = "TEST", status = JSONObject().put("sensor_schedule_group", "TEST")
                .put("devices", JSONArray().put(device)), timeline = timeline, schedule = schedule)
    }

    fun revision(delta: Int?, offset: Int = 0, finish: Int = 1380): JSONObject {
        fun snapshot(start: Int) = JSONObject().put("status", "ScheduleApplies")
            .put("slots", JSONArray().put(slot(offset * 1440 + start, offset * 1440 + finish)))
        val after = snapshot(1140 - (delta ?: 0))
        val day = JSONObject().put("date_local", date.plusDays(offset.toLong()).toString()).put("after", after)
        val edit = JSONObject().put("type", if (delta == null) "published" else "shift")
            .put("after", after.getJSONArray("slots"))
        if (delta != null) {
            val before = snapshot(1140)
            day.put("before", before).put("comparable", true).put("delta_minutes", delta)
            edit.put("start_delta_minutes", -delta).put("duration_delta_minutes", delta)
                .put("before", before.getJSONArray("slots"))
        }
        return JSONObject().put("id", "TEST-$offset-$delta").put("group", "TEST")
            .put("detected_at", iso(865)).put("days", JSONArray().put(day.put("changes", JSONArray().put(edit))))
    }
}

internal fun ComposeContentTestRule.showStudio(
    state: ViewerState, width: Int = 393, font: Float = 1f, changeId: String? = null
) {
    setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, font)) {
            Column(Modifier.widthIn(max = width.dp).fillMaxHeight().statusBarsPadding()) {
                Text("ТЕСТОВІ ДАНІ · ${BuildConfig.VERSION_NAME}", color = Color.White,
                    modifier = Modifier.fillMaxWidth().background(Color(0xff29354a)))
                Box(Modifier.weight(1f)) {
                    ViewerScreen(state, null, navigationRequest = if (changeId == null) 0 else 1,
                        navigationChange = changeId, now = StudioFixtures.now)
                }
            }
        }
    }
    waitStudio("document.querySelector('.status') && document.fonts.status==='loaded'")
    if (font != 1f) {
        // Compose's density override alone does not affect embedded WebView text.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            studioView()!!.settings.textZoom = (100 * font).toInt()
        }
        waitStudio("document.fonts.status==='loaded'")
    }
}

internal fun studioText(selector: String) = studioEval("document.querySelector('$selector').textContent.trim()")
internal fun studioCount(selector: String, count: Int) {
    assertEquals(selector, count.toString(), studioEval("document.querySelectorAll('$selector').length"))
}
internal fun assertCompactSchedule() {
    studioCount(".plan-day,.plan-meta,.periods,.plan-track", 0)
    studioCount(".dial svg[role=img][aria-label]", 1)
    studioCount(".upcoming .events .ev", 2)
    assertFalse(studioText(".upcoming").contains("Сьогодні"))
    studioCount("footer", 1)
}
internal fun studioExcludes(vararg sections: String) {
    val text = studioText(".app")
    sections.forEach { assertFalse("Unexpected text: $it", text.contains(it)) }
}
internal fun revealStudio(selector: String) {
    studioEval("document.querySelector('$selector').scrollIntoView({block:'center'})")
    waitStudio("(()=>{const r=document.querySelector('$selector').getBoundingClientRect();return r.top<innerHeight && r.bottom>0 && r.width>0})()")
}
internal fun tapStudio(selector: String) {
    revealStudio(selector)
    studioEval("document.querySelector('$selector').click()")
}
internal fun studioCapture(name: String) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val dir = File(instrumentation.targetContext.filesDir, "ui-tests").apply { mkdirs() }
    instrumentation.waitForIdleSync()
    // The WebView compositor and the dialog window finish after Compose idles.
    waitStudio("Array.from(document.querySelectorAll('.reveal')).every(el=>Number(getComputedStyle(el).opacity)>.98)")
    Thread.sleep(450)
    val bitmap = instrumentation.uiAutomation.takeScreenshot()
    try {
        File(dir, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } finally { bitmap.recycle() }
}
