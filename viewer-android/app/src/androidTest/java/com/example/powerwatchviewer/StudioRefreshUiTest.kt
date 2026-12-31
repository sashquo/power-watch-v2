package com.example.powerwatchviewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.ui.Modifier
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

class StudioRefreshUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun bothTimesOpenTheSameSheetWithScheduleAndRadius() {
        val inst = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val prefs = RadiusSync.prefs(inst.targetContext)
        val previous = prefs.getBoolean("enabled", false)
        try {
            prefs.edit().putBoolean("enabled", true).apply()
            compose.setContent { ViewerScreen(ViewerState(connected = true), null) }
            waitStudio("!!document.querySelector('footer') && document.fonts.status==='loaded'")
            studioEval("document.querySelector('footer').scrollIntoView()")
            waitStudio("document.querySelector('footer').getBoundingClientRect().bottom <= innerHeight + 1")
            for (x in listOf(.28f, .72f)) {
                studioGesture("footer", x)
                compose.waitForIdle()
                compose.onNodeWithText("Надіслати зараз").assertIsDisplayed()
                compose.onNodeWithText("Перевірити графік").assertIsDisplayed()
                if (x < .5f) {
                    inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                    compose.waitForIdle()
                    compose.onNodeWithText("Перевірити графік").assertDoesNotExist()
                }
            }
            val screen = checkNotNull(inst.uiAutomation.takeScreenshot())
            java.io.File(inst.targetContext.filesDir,"manual.png").outputStream().use {
                screen.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
            }
            screen.recycle()
        } finally { prefs.edit().putBoolean("enabled", previous).apply() }
    }

    @Test fun manualCheckWorksWithoutGarminAndBlocksDoubleTaps() {
        val prefs = RadiusSync.prefs(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext)
        val previous = prefs.getBoolean("enabled", false)
        try {
            prefs.edit().putBoolean("enabled", false).apply()
            val busy = mutableStateOf(false)
            val done = mutableStateOf(false)
            val clicks = AtomicInteger()
            compose.setContent {
                Column(Modifier.systemBarsPadding()) {
                    SyncActions(busy.value, if (done.value) "Графік перевірено" else null,
                        if (done.value) "06:14" else "00:06") { clicks.incrementAndGet(); busy.value = true }
                }
            }
            compose.onNodeWithText("Надіслати зараз").assertDoesNotExist()
            compose.onNodeWithText("Перевірити графік").performClick()
            compose.onNodeWithText("Перевіряю…").assertIsNotEnabled()
            compose.onNodeWithText("00:06").assertIsDisplayed()
            compose.runOnIdle { busy.value = false; done.value = true }
            compose.onNodeWithText("Графік перевірено").assertIsDisplayed()
            compose.onNodeWithText("06:14").assertIsDisplayed()
            assertEquals(1, clicks.get())
        } finally { prefs.edit().putBoolean("enabled", previous).apply() }
    }

    private fun reading(online: Boolean): JSONObject {
        val now = Instant.now()
        val row = JSONObject().put("observed_at", now.minusSeconds(1).toString()).put("online", online)
            .put("hid_ok", online).put("cdc_ok", online).put("ac_present", false)
            .put("battery_soc_pct", 73).put("battery_direction", 1).put("output_total_w", 241)
        return JSONObject().put("api_version", 1).put("mode", "shadow").put("provider", "relay")
            .put("device_id", "delta-3-max-plus").put("as_of", now.toString())
            .put("fresh_for_s", 150).put("fresh", online).put("items", JSONArray().put(row))
    }

    @Test fun halfHourChartNeverSelectsAnOldReadingAndLeavesTheUnitsToggleAvailable() {
        val state = ViewerState(connected = true, status = JSONObject().put("primary_device_id","ecoflow-usb"))
        val end = Instant.parse("2026-12-30T08:15:00Z")
        val packet = reading(true).put("as_of", end.toString())
        val history = JSONArray()
        for (i in 60 downTo 0) {
            history.put(JSONObject(packet.getJSONArray("items").getJSONObject(0).toString())
                .put("observed_at", end.minusSeconds(i * 60L).toString())
                .put("output_total_w", when { i > 30 -> 2900; i == 15 -> 550; else -> 241 })
                .put("discharge_remaining_min", 379).put("battery_temperature_c", 29))
        }
        val data = studioDay(state, end.toEpochMilli(), false).put("palette", 0)
            .put("energy", projectStudioEnergy(packet.put("items",history), end)).toString()
        compose.setContent { StudioDashboard(data, 0, {}, {}) }
        waitStudio("!!document.querySelector('.plot') && document.fonts.status==='loaded'")
        assertEquals("09:45,10:00,10:15", studioEval("[...document.querySelectorAll('.axis span')].map(e=>e.textContent).join(',')"))
        assertEquals("550 Вт", studioEval("document.querySelector('.averages span:last-child b').textContent"))
        studioEval("document.querySelector('.instrument').scrollIntoView()")
        Thread.sleep(400)
        studioGesture(".plot")
        assertEquals("0", studioEval("document.querySelectorAll('.plot input,.chartHead output,.plot .point').length"))
        assertEquals("true", studioEval("document.querySelector('.runtime strong').textContent.includes('241')"))
        assertEquals("true", studioEval("[...document.querySelectorAll('.runtime>div')].every(el=>el.scrollWidth<=el.clientWidth+1)"))
        val inst = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val screen = checkNotNull(inst.uiAutomation.takeScreenshot())
        java.io.File(inst.targetContext.filesDir,"half-hour.png").outputStream().use {
            screen.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
        screen.recycle()
        studioEval("document.querySelector('.tabs button:last-child').click()")
        waitStudio("document.querySelector('.averages').textContent.includes('Зміна заряду')")
        assertEquals("0", studioEval("document.querySelectorAll('.plot input,.chartHead output,.plot .point').length"))
    }

    @Test fun mainsPresentAtFullChargeClearsOneMinuteDischargeDespiteOutputLoad() {
        val state = ViewerState(connected = true, status = JSONObject().put("primary_device_id", "ecoflow-usb"))
        val start = Instant.parse("2026-12-30T08:15:00Z")
        fun payload(acPresent: Boolean): String {
            val now = if (acPresent) start.plusSeconds(1) else start
            val packet = reading(true).put("as_of", now.toString())
            packet.getJSONArray("items").getJSONObject(0)
                .put("observed_at", now.toString()).put("ac_present", acPresent)
                .put("battery_soc_pct", 100).put("battery_direction", 1)
                .put("input_total_w", 0).put("output_total_w", 35)
                .put("discharge_remaining_min", 1)
            val energy = projectStudioEnergy(packet, now)
            val ac = studioAcInput(energy, now.toEpochMilli())
            return studioDay(state, now.toEpochMilli(), ac, hasUsbObservation = true)
                .put("palette", 0).put("energy", energy).toString()
        }
        val data = mutableStateOf(payload(acPresent = false))
        compose.setContent { StudioDashboard(data.value, 0, {}, {}) }
        waitStudio("document.querySelector('.budget .readings>div:last-child strong')?.innerText.trim()==='1 хв'")
        assertEquals("Світла немає", studioText(".status"))
        studioCount(".battery-end", 1)

        compose.runOnIdle { data.value = payload(acPresent = true) }
        compose.waitForIdle()
        waitStudio("document.querySelector('.app')?.dataset.state==='on'")
        assertEquals("Світло є", studioText(".status"))
        assertEquals("100%", studioText(".battery strong"))
        assertEquals("Повний заряд", studioText(".battery span:last-child"))
        studioCount(".readings>div", 2)
        assertEquals("Вхід", studioText(".readings>div:first-child>span"))
        assertEquals("0 Вт", studioText(".readings>div:first-child strong"))
        assertEquals("Вихід", studioText(".readings>div:last-child>span"))
        assertEquals("35 Вт", studioText(".readings>div:last-child strong"))
        studioExcludes("Вистачить на", "Розряд")
        studioCount(".budget,.battery-end,.forecast", 0)
        assertEquals("false", studioEval("document.querySelector('.dial svg').getAttribute('aria-label').includes('Заряду орієнтовно до')"))
    }

    @Test fun batteryCanvasRecoversWhenTheFirstFrameHasNoComputedColor() {
        val at = Instant.parse("2026-12-31T06:16:02Z")
        val state = ViewerState(connected = true, status = JSONObject().put("primary_device_id","ecoflow-usb"))
        val model = studioDay(state, at.toEpochMilli(), false, hasUsbObservation = true).put("palette", 0)
        val data = mutableStateOf(model.put("energy", projectStudioEnergy(JSONObject(), at)).toString())
        compose.setContent { StudioDashboard(data.value, 0, {}, {}) }
        waitStudio()
        studioCount("canvas.water", 0)
        studioEval("""(()=>{
            const computed = window.getComputedStyle.bind(window);
            window.getComputedStyle = (node, ...args) => {
                if (node.matches('canvas.water')) {
                    window.getComputedStyle = computed;
                    window.missedFrame = true;
                    return {color:''};
                }
                return computed(node, ...args);
            };
        })()""")
        val packet = reading(true).put("as_of", at.toString())
        packet.getJSONArray("items").getJSONObject(0).put("observed_at", at.toString())
            .put("battery_soc_pct", 94).put("input_total_w", 0).put("output_total_w", 20)
        val fresh = projectStudioEnergy(packet, at)
        assertEquals(94, fresh.getJSONObject("current").getInt("battery_soc_pct"))
        compose.runOnIdle { data.value = model.put("energy", fresh).toString() }
        compose.waitForIdle()
        waitStudio("document.querySelector('.battery strong')?.textContent==='94%'")
        waitStudio("window.missedFrame && document.querySelector('canvas.water')?.getContext('2d').getImageData(200,340,1,1).data[3]>0")
        assertEquals("94%", studioText(".battery strong"))
        compose.runOnIdle { data.value = model.put("energy", projectStudioEnergy(JSONObject(), at)).toString() }
        compose.waitForIdle()
        waitStudio("!document.querySelector('canvas.water')")
    }

    @Test fun zeroWattDirectionChangesKeepIdleChartUntilLoadThenMainsReturns() {
        // Synthetic replay of the 07:30 Kyiv sequence followed by two control readings.
        val start = java.time.LocalDate.of(2026, 12, 31).atTime(7, 30).atZone(Kyiv).toInstant()
        val restoration = start.plusSeconds(330 * 60L)
        val state = ViewerState(connected = true, status = JSONObject().put("primary_device_id", "ecoflow-usb"))
        fun payload(second: Int, direction: Int, output: Int, mains: Boolean): String {
            val now = start.plusSeconds(second.toLong())
            val packet = reading(true).put("as_of", now.toString())
            val idle = packet.getJSONArray("items").getJSONObject(0)
                .put("battery_soc_pct", 98).put("battery_temperature_c", 32)
                .put("input_total_w", 0).put("output_total_w", 0).put("battery_direction", 0)
            val history = JSONArray((30 downTo 1).map { minute ->
                JSONObject(idle.toString()).put("observed_at", start.minusSeconds(minute * 60L).toString())
            })
            val sample = idle.put("observed_at", now.toString()).put("ac_present", mains)
                .put("output_total_w", output).put("battery_direction", direction)
                .put("discharge_remaining_min", if (output == 0) 43 * 60 + 29 else 480)
            val energy = projectStudioEnergy(packet.put("items", history.put(sample)), now)
            val ac = studioAcInput(energy, now.toEpochMilli())
            val day = studioDay(state, now.toEpochMilli(), ac, hasUsbObservation = true)
                .put("palette", 0).put("energy", energy)
            if (!mains) {
                day.put("schedule", true).put("planMatches", true)
                    .put("eta", 330).put("etaClock", "13:00").put("etaAtMs", restoration.toEpochMilli())
                day.getJSONArray("events").getJSONObject(0)
                    .put("kind", "on").put("label", "Відновлення").put("time", "13:00")
            }
            return day.toString()
        }
        val data = mutableStateOf(payload(0, 0, 0, false))
        compose.setContent { StudioDashboard(data.value, 0, {}, {}) }
        waitStudio("document.querySelector('footer time')?.textContent==='07:30:00' && " +
            "document.querySelector('.plot') && document.fonts.status==='loaded'")
        tapStudio(".tabs button:last-child")
        waitStudio("document.querySelector('.averages')?.textContent.includes('Зміна заряду')")
        val plotTop = "document.querySelector('.plot').getBoundingClientRect().top"
        val initialTop = studioEval(plotTop).toDouble()
        fun update(second: Int, direction: Int, output: Int = 0, mains: Boolean = false) {
            val next = payload(second, direction, output, mains)
            compose.runOnIdle { data.value = next }
            compose.waitForIdle()
            val clock = "07:30:" + second.toString().padStart(2, '0')
            waitStudio("document.querySelector('footer time')?.textContent==='$clock'")
            assertEquals("98%", studioText(".battery strong"))
            assertEquals("true", studioEval("document.querySelector('.tabs button:last-child').getAttribute('aria-pressed')"))
            assertEquals("Зміна заряду", studioText(".averages span"))
        }
        fun assertIdle() {
            assertEquals("Світла немає", studioText(".status"))
            assertEquals("Очікування", studioText(".battery span:last-child"))
            assertEquals("32°C", studioText(".temp"))
            assertEquals("5 год 30 хв", studioText(".eta b"))
            assertEquals("13:00", studioText(".ev .t"))
            assertEquals("Вхід", studioText(".readings>div:first-child>span"))
            assertEquals("Вихід", studioText(".readings>div:last-child>span"))
            assertEquals("0 Вт", studioText(".readings>div:first-child strong"))
            assertEquals("0 Вт", studioText(".readings>div:last-child strong"))
            studioExcludes("Вистачить на", "Розряд", "43 год 29 хв")
            studioCount(".budget,.forecast,.battery-end", 0)
            assertEquals(initialTop, studioEval(plotTop).toDouble(), 1.0)
        }
        assertIdle()
        for (second in 1..4) {
            update(second, direction = second % 2)
            assertIdle()
        }
        update(5, direction = 1, output = 200)
        assertEquals("Розряд", studioText(".battery span:last-child"))
        assertEquals("200 Вт", studioText(".budget .readings strong"))
        assertEquals("8 год 00 хв", studioText(".runtime>div:last-child strong"))
        studioCount(".battery-end", 1)
        assertEquals("О 13:00 за 200 Вт", studioText(".forecast>div:first-child span"))
        assertEquals("Можна додати", studioText(".forecast>div:last-child span"))
        assertEquals("93 Вт → ≈1%", studioText(".forecast>div:last-child b"))
        update(6, direction = 1, output = 200, mains = true)
        assertEquals("Світло є", studioText(".status"))
        assertEquals("200 Вт", studioText(".readings>div:last-child strong"))
        studioExcludes("Вистачить на", "Розряд")
        studioCount(".budget,.forecast,.battery-end", 0)
    }

    @Test fun pairedValuesFitAcrossStationModesAndIncludeExactMinutes() {
        val state = ViewerState(connected = true, status = JSONObject().put("primary_device_id","ecoflow-usb"))
        val now = Instant.parse("2026-12-30T08:15:00Z")
        val data = mutableStateOf("")
        compose.setContent {
            Box(Modifier.systemBarsPadding()) {
                if (data.value.isNotEmpty()) StudioDashboard(data.value, 0, {}, {})
            }
        }
        fun display(soc: Number, direction: Int, minutes: Int?, second: String,
                    name: String? = null, saved: Boolean = false, cdc: Boolean = true) {
            val packet = reading(true).put("as_of", now.toString())
            val row = packet.getJSONArray("items").getJSONObject(0)
                .put("observed_at", now.toString()).put("battery_direction", direction)
                .put("battery_soc_pct", soc).put("cdc_ok", cdc)
                .put("output_total_w", if (direction == 1) 218 else 0)
                .put("input_total_w", if (direction == 2) 2300 else 0)
                .put("ac_present", direction != 1)
                .put("charge_remaining_min", minutes).put("discharge_remaining_min", minutes)
            val items = JSONArray()
            for (i in 30 downTo 1) {
                items.put(JSONObject(row.toString()).put("observed_at",now.minusSeconds(60L*i).toString())
                    .put("output_total_w", if (direction == 1) 150 + i*37%79 else 0))
            }
            packet.put("items", items.put(row.put("battery_temperature_c",30)))
            val day = studioDay(state, now.toEpochMilli(), direction != 1, hasUsbObservation = true)
                .put("palette", 4).put("energy", projectStudioEnergy(packet, now)
                    .put("peakOutputW",if (direction == 1 && cdc) 233 else 0)
                    .put("peakInputW",if (direction == 2) 2400 else 0))
            val events = day.getJSONArray("events")
            events.getJSONObject(0).put("time","13:30")
            events.getJSONObject(1).put("time","20:00").put("tomorrow",saved)
                .put("saved",saved).put("approximate",saved)
            compose.runOnIdle { data.value = day.toString() }
            compose.waitForIdle()
            waitStudio("document.querySelector('.battery strong')?.textContent==='$soc%' && document.fonts.status==='loaded' && " +
                "document.querySelector('.readings>div:last-child strong')?.innerText.trim()==='$second'")
            assertEquals("true", studioEval("""(()=>{
                const cells = [...document.querySelectorAll('.events .ev,.readings>div')];
                const boxes = cells.map(el=>el.getBoundingClientRect());
                const sizes = cells.map(el=>getComputedStyle(el.querySelector('.t,strong')).fontSize);
                const sphere=document.querySelector('.battery'), digits=sphere.querySelector('strong');
                const tops=cells.map(el=>el.querySelector('.t,strong').getBoundingClientRect().top);
                return cells.length===4 && new Set(sizes).size===1 &&
                    Math.abs(tops[0]-tops[1])<1 && Math.abs(tops[2]-tops[3])<1 &&
                    boxes.every((b,i)=>Math.abs(b.width-boxes[0].width)<1 &&
                        Math.abs(b.height-boxes[0].height)<1 && Math.abs(b.x-boxes[i%2].x)<1 &&
                        cells[i].scrollWidth<=cells[i].clientWidth+1) &&
                    digits.offsetWidth<sphere.clientWidth && parseFloat(getComputedStyle(digits).letterSpacing)>0 &&
                    !document.querySelector('.simulator, .modes, input[type=range]');
            })()"""))
            val marker = direction == 1 && minutes != null && minutes > 0
            assertEquals(if (marker) "1" else "0",studioEval("document.querySelectorAll('.battery-end').length"))
            if (marker) {
                val angle = ((615 + minutes!!) % 1440) / 4.0
                assertEquals(angle,studioEval("document.querySelector('.battery-end').transform.baseVal.getItem(0).angle").toDouble(),.01)
            }
            if (direction == 1 && cdc) {
                assertEquals("233 Вт", studioEval("document.querySelector('.averages span:last-child b').innerText"))
                assertEquals("218 Вт", studioEval("document.querySelector('.readings strong').innerText"))
            }
            if (direction == 2) {
                assertEquals("2400 Вт", studioEval("document.querySelector('.averages span:last-child b').innerText"))
                assertEquals("До повного заряду · 6 год 00 хв", studioEval("document.querySelector('.charge-time').innerText"))
            }
            if (name != null) {
                val inst = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                // The first WebView frame may reach the compositor after the layout is ready.
                Thread.sleep(if (name == "discharge") 1800 else 450)
                val screen = checkNotNull(inst.uiAutomation.takeScreenshot())
                java.io.File(inst.targetContext.filesDir, "pair-$name.png").outputStream().use {
                    screen.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
                }
                screen.recycle()
            }
        }
        display(71,1,380,"6 год 20 хв","discharge")
        display(70,1,360,"6 год 00 хв")
        display(70,1,825,"13 год 45 хв","midnight")
        display(2,1,1,"1 хв","near")
        display(75,1,465,"7 год 45 хв","side")
        display(11,1,7,"7 хв")
        display(8,1,538,"8 год 58 хв")
        display(88,1,5338,"88 год 58 хв")
        display(1,1,0,"менше 1 хв")
        display(81,1,719,"11 год 59 хв","long",saved=true)
        display(99,1,10080,"168 год 00 хв")
        display(77,2,360,"0 Вт","charge")
        display(95,0,null,"0 Вт","idle")
        display(100,0,null,"0 Вт","full")
        display(71.5,1,null,"—","partial",cdc=false)
        display(71,1,380,"6 год 20 хв",cdc=false)
        val active = JSONObject(data.value)
        active.getJSONObject("energy").put("fresh",false)
        compose.runOnIdle { data.value = active.toString() }
        compose.waitForIdle()
        waitStudio("!document.querySelector('.instrument,.battery-end')")
    }

    @Test fun oldestGridRowKeepsItsOvernightStartAndFitsBesideDuration() {
        val end = Instant.parse("2026-12-30T08:15:00Z")
        val date = end.atZone(Kyiv).toLocalDate()
        val midnight = date.atStartOfDay(Kyiv).toInstant()
        val packet = JSONObject().put("api_version",1).put("date_local",date.toString())
            .put("from",midnight.toString()).put("as_of",end.toString())
            .put("periods",JSONArray("[[0,360,false],[360,558,true],[558,615,false]]"))
        val state = ViewerState(connected = true, deviceId = "ecoflow-usb",
            status = JSONObject().put("primary_device_id","ecoflow-usb"),
            overnightGrid = GridStart(date,"POWER_OFF",midnight.minusSeconds(3600).toEpochMilli()))
        val day = studioDay(state, end.toEpochMilli(), false, projectAcDay(packet,end), true)
            .put("palette",4).put("energy",projectStudioEnergy(reading(false),end)).toString()
        val data = mutableStateOf(day)
        compose.setContent { Box(Modifier.systemBarsPadding()) { StudioDashboard(data.value, 0, {}, {}) } }
        val row = "document.querySelector('.sensor-readings .row:last-child')"
        waitStudio("document.fonts.status==='loaded' && $row?.querySelector('.row-time small')")
        studioEval("$row.scrollIntoView({block:'center'})")
        assertEquals("Вчора 23:00 — 06:00", studioEval("$row.querySelector('.row-time').textContent"))
        assertEquals("7 год",studioEval("$row.querySelector('.du').firstChild.textContent"))
        assertEquals("1",studioEval("document.querySelectorAll('.row-time small').length"))
        assertEquals("true",studioEval("""[...document.querySelectorAll('.sensor-readings .row')].every(row=>{
            const time=row.querySelector('.row-time'),duration=row.querySelector('.du');
            return row.scrollWidth<=row.clientWidth+1 && time.getBoundingClientRect().right<=duration.getBoundingClientRect().left;
        })"""))
        Thread.sleep(1200)
        val inst = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val screen = checkNotNull(inst.uiAutomation.takeScreenshot())
        java.io.File(inst.targetContext.filesDir, "pair-grid.png").outputStream().use {
            screen.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
        screen.recycle()
        val partial = studioDay(state.copy(overnightGrid = null), end.toEpochMilli(), false,
            projectAcDay(packet.put("periods",JSONArray("[[0,49,false],[49,456,true],[456,615,false]]")),end),true)
            .put("palette",4).put("energy",projectStudioEnergy(reading(false),end))
        compose.runOnIdle { data.value = partial.toString() }
        compose.waitForIdle()
        waitStudio("$row.querySelector('.row-time')?.textContent==='До 00:49'")
        assertEquals("49 хв",studioEval("$row.querySelector('.du').firstChild.textContent"))
        assertEquals("сьогодні",studioEval("$row.querySelector('.today-only').textContent"))
        assertEquals("0",studioEval("document.querySelectorAll('.row-time small').length"))
    }

    @Test fun expiringGrantClearsTheScreenEvenWhileRequestsAreBlocked() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        val readings = StudioReadings()
        val expiry = mutableStateOf<String?>(null)
        val visible = mutableStateOf(false)
        val calls = AtomicInteger()
        compose.setContent {
            val energy = studioFeed(readings, owner.lifecycle,
                expiry.value, 0L, { true }) { path ->
                if (path != "") awaitCancellation()
                calls.incrementAndGet()
                reading(true)
            }
            androidx.compose.runtime.SideEffect { visible.value = energy.optBoolean("fresh") }
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, calls.get()); assertEquals(true, visible.value) }
        compose.runOnIdle { expiry.value = Instant.now().minusSeconds(1).toString() }
        compose.waitUntil(5000) { !visible.value }
        assertEquals(1, calls.get())
        compose.runOnIdle {
            assertEquals(0, readings.snapshot(Instant.now()).getJSONArray("items").length())
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
        }
    }

    @Test fun delayedRefreshAndResumeKeepTheMountedChartUntilConfirmedOffline() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        val readings = StudioReadings()
        val second = CompletableDeferred<JSONObject>()
        val requests = AtomicInteger()
        val expiry = mutableStateOf<String?>(null)
        val pull = mutableStateOf(0L)
        val state = ViewerState(connected = true, status = JSONObject().put("primary_device_id", "ecoflow-usb"))
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            val energy = studioFeed(readings, owner.lifecycle, expiry.value, pull.value, { true }) { path ->
                if (path != "") awaitCancellation()
                if (requests.incrementAndGet() == 1) reading(true) else second.await()
            }
            val now = System.currentTimeMillis()
            val day = studioDay(state, now, studioAcInput(energy, now), hasUsbObservation = energy.optBoolean("observed"))
            StudioDashboard(day.put("palette", 0).put("energy", energy).toString(), 0, {}, {})
        }
        waitStudio("!!document.querySelector('.instrument') && document.querySelector('.battery strong').textContent.includes('73')")
        studioEval("""window.originalPlot = document.querySelector('.instrument');
            window.blankFrames = 0;
            new MutationObserver(() => {
              if (!window.originalPlot.isConnected || document.querySelector('.battery strong')?.textContent==='—')
                window.blankFrames++;
            }).observe(document.body, {childList:true, subtree:true, characterData:true});
            window.scrollTo(0,80); true""")
        val scroll = studioEval("window.scrollY")
        compose.runOnIdle {
            expiry.value = Instant.now().plusSeconds(600).toString()
            pull.value++
        }
        compose.waitForIdle()
        assertEquals(1, requests.get())
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.STARTED }
        compose.waitForIdle()
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.waitUntil(5000) { requests.get() >= 2 }
        Thread.sleep(1100)
        assertEquals("0", studioEval("window.blankFrames"))
        assertEquals("true", studioEval("window.originalPlot === document.querySelector('.instrument')"))
        assertEquals(scroll, studioEval("window.scrollY"))
        compose.runOnIdle { second.complete(reading(false)) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(false, readings.snapshot(Instant.now()).getBoolean("fresh")) }
        waitStudio("!document.querySelector('.instrument,.battery-end') && document.querySelector('.battery strong').textContent==='—'")
        assertEquals("Немає даних", studioEval("document.querySelector('.status').textContent"))
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.DESTROYED }
    }
}
