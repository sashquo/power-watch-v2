package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class StudioDayTest {
    private val date = LocalDate.parse("2026-12-08")
    private val now = at(870)
    private fun at(minute: Int, day: LocalDate = date) =
        day.atStartOfDay(Kyiv).toInstant().plusSeconds(minute * 60L)
    private fun segment(a: Int, b: Int, state: String, day: LocalDate = date) = JSONObject()
        .put("start", at(a, day).toString()).put("end", at(b, day).toString()).put("state", state)
    private fun slot(a: Int, b: Int) = JSONObject().put("status", "ScheduleApplies")
        .put("start_utc", at(a).toString()).put("end_utc", at(b).toString())
    private fun plan(day: LocalDate = date, status: String = "ScheduleApplies") =
        JSONObject().put("date_local", day.toString()).put("status", status)
    private fun sample(): ViewerState {
        val device = JSONObject().put("device_id", "PRIVATE-DEVICE")
            .put("last_observed_at", now.toString()).put("effective_state", "POWER_OFF")
        val status = JSONObject().put("devices", JSONArray().put(device)).put("sensor_schedule_group", "fixture")
        val slots = JSONArray().put(slot(360, 450)).put(slot(795, 960)).put(slot(1200, 1380))
        val schedule = JSONObject().put("fetched_at", at(865).toString()).put("state", "FRESH")
            .put("group", "fixture").put("days", JSONArray().put(plan())).put("slots", slots)
        val segments = JSONArray().put(segment(0, 360, "POWER_ON")).put(segment(360, 480, "POWER_OFF"))
            .put(segment(480, 795, "POWER_ON")).put(segment(795, 870, "POWER_OFF"))
        val timeline = JSONObject().put("date_local", date.toString()).put("device_id", "PRIVATE-DEVICE")
            .put("measured_until", now.toString()).put("segments", segments)
        return ViewerState(deviceId = "PRIVATE-DEVICE", group = "fixture", status = status, schedule = schedule,
            timeline = timeline, server = "PRIVATE-HOST", location = "PRIVATE-LOCATION")
    }
    private fun ViewerState.device() = status!!.getJSONArray("devices").getJSONObject(0)
    private fun JSONObject.stats(kind: String) = getJSONObject("stats").getJSONObject(kind)
    private fun JSONObject.cardTimes() = getJSONArray("events").objects().map { it.getString("time") }
    private fun JSONObject.dayRow(index: Int = 0) = getJSONArray("days").getJSONObject(index)

    @Test fun projectsTheDesignExampleFromActualSensorAndPlanInputs() {
        val model = studioDay(sample(), now.toEpochMilli())
        assertEquals("off", model.getString("state"))
        assertEquals("Світла", model.getJSONArray("status").getString(0))
        assertEquals(870, model.getInt("now"))
        assertEquals(90, model.getInt("eta"))
        assertEquals("16:00", model.getString("etaClock"))
        assertEquals("14:30", model.getString("sensorTime"))
        assertEquals("14:25", model.getString("scheduleTime"))
        assertEquals(listOf("16:00", "20:00"), model.getJSONArray("events").objects().map { it.getString("time") })
        assertEquals("Сьогодні", model.dayRow().getString("label"))
        assertEquals("Завтра", model.dayRow(1).getString("label"))
        assertEquals("UNKNOWN", model.dayRow(1).getString("status"))
        assertEquals("06:00–07:30", model.dayRow().getJSONArray("windows").getString(0))
        assertEquals("13:15–16:00", model.dayRow().getJSONArray("windows").getString(1))
        assertEquals("20:00–23:00", model.dayRow().getJSONArray("windows").getString(2))
        assertFalse(model.dayRow().has("arcs"))
        assertEquals(870, model.getJSONArray("plan").getJSONArray(0).getInt(0))
        assertEquals(1440, model.getJSONArray("plan").getJSONArray(3).getInt(1))
        val active = model.getJSONArray("history").getJSONObject(0)
        assertTrue(active.getBoolean("active"))
        assertEquals(at(795).toEpochMilli(), active.getLong("start"))
        assertEquals("зараз", active.getString("to"))
        assertEquals("1 год 15 хв", active.getString("dur"))
        assertEquals(195, model.stats("off").getInt("actual"))
        assertEquals(165, model.stats("off").getInt("planned"))
        assertEquals(30, model.stats("off").getInt("diff"))
        assertEquals(-30, model.stats("on").getInt("diff"))
        assertTrue(model.isNull("volts") && model.isNull("hz"))
        assertFalse(model.toString().contains("PRIVATE"))
    }

    @Test fun reserveOrStaleSensorNeverUsesThePlanAsFact() {
        val state = sample().copy(timeline = null)
        state.device().put("last_observed_at", at(850).toString())
        val model = studioDay(state, now.toEpochMilli())
        assertEquals("unknown", model.getString("state"))
        assertTrue(model.isNull("eta"))
        assertTrue(model.isNull("delay"))
        assertEquals(0, model.getJSONArray("history").length())
        assertEquals(2, model.getJSONArray("events").length())
        assertEquals("unknown", model.getJSONArray("actual").getJSONArray(0).getString(2))
        assertTrue(model.stats("off").isNull("actual"))
        assertTrue(model.stats("off").isNull("diff"))
        assertEquals(165, model.stats("off").getInt("planned"))
    }

    @Test fun clipsToMeasuredEdgeAndDoesNotClaimImprovementForUnknownMinutes() {
        val state = sample()
        state.timeline!!.put("measured_until", at(866).toString())
        state.timeline!!.getJSONArray("segments").getJSONObject(1).put("state", "UNKNOWN")
        state.device().put("last_observed_at", at(866).toString())
        val model = studioDay(state, now.toEpochMilli())
        assertEquals(71, model.stats("off").getInt("actual"))
        assertTrue(model.stats("off").isNull("diff"))
        assertEquals(71, model.getJSONArray("history").getJSONObject(0).getInt("min"))
        assertEquals("unknown", model.getJSONArray("actual").getJSONArray(4).getString(2))
        assertEquals("unknown", model.getJSONArray("history").getJSONObject(2).getString("s"))
    }

    @Test fun sensorAndPlanHaveIndependentScopeAndExpiry() {
        val state = sample()
        val other = studioDay(state.copy(deviceId = "OTHER"), now.toEpochMilli())
        assertTrue(other.stats("on").isNull("actual"))
        assertTrue(other.getBoolean("schedule"))
        val anotherGroup = studioDay(state.copy(group = "another"), now.toEpochMilli())
        assertTrue(anotherGroup.isNull("eta"))
        assertEquals("off", anotherGroup.getString("state"))
        assertFalse(anotherGroup.getBoolean("schedule"))
        state.schedule!!.put("fetched_at", at(840).toString())
        val stale = studioDay(state, now.toEpochMilli())
        assertTrue(stale.getJSONArray("plan").length() > 0)
        assertEquals(listOf("16:00", "20:00"), stale.cardTimes())
        assertTrue(stale.getJSONArray("events").objects().all { it.getBoolean("saved") })
        assertTrue(stale.getBoolean("saved") && stale.dayRow().getBoolean("saved"))
        assertFalse(stale.getBoolean("schedule"))
        assertEquals(195, stale.stats("off").getInt("actual"))
        assertTrue(stale.stats("off").isNull("planned"))
        assertTrue(stale.isNull("eta"))
    }

    @Test fun carriesAnUnbrokenOutageAcrossMidnightAndOnlyCountsRealEdges() {
        val state = sample()
        state.schedule!!.put("slots", JSONArray().put(slot(795, 1440)).put(slot(1440, 1500)))
            .put("days", JSONArray().put(plan()).put(plan(date.plusDays(1))))
        val model = studioDay(state, now.toEpochMilli())
        val events = model.getJSONArray("events").objects()
        assertEquals(630, model.getInt("eta"))
        assertTrue(events[0].getBoolean("tomorrow"))
        assertEquals("01:00", events[0].getString("time"))
        assertEquals("—", events[1].getString("time"))
        state.schedule!!.put("days", JSONArray().put(plan()))
        val unavailable = studioDay(state, now.toEpochMilli())
        assertTrue(unavailable.isNull("eta"))
        assertEquals(listOf("—", "—"), unavailable.cardTimes())
        assertEquals("13:15–24:00", unavailable.dayRow().getJSONArray("windows").getString(0))
    }

    @Test fun explicitHidInputWorksAtZeroWattsAndExpiresWithoutCreatingSensorFacts() {
        val state = sample().copy(timeline = null)
        state.device().put("last_observed_at", at(845).toString())
        val current = JSONObject().put("online", true).put("hid_ok", true)
            .put("input_total_w", 0).put("battery_soc_pct", 100).put("battery_direction", 0)
            .put("observed_at", now.minusSeconds(5).toString())
        val energy = JSONObject().put("current", current).put("fresh", true).put("fresh_for_s", 5)
        val ms = now.toEpochMilli()
        assertNull(studioAcInput(energy, ms))
        current.put("ac_present", true)
        val present = studioDay(state, ms, studioAcInput(energy, ms))
        assertEquals("ac", present.getString("source"))
        assertEquals("on", present.getString("state"))
        assertEquals("unknown", present.getString("sensorState"))
        assertTrue(present.isNull("eta")) // Plan says off, so don't announce another switch-on.
        assertTrue(present.isNull("delay"))
        assertFalse(present.getBoolean("planMatches"))
        assertEquals(listOf("20:00", "23:00"), present.cardTimes())
        current.put("ac_present", false)
        val absent = studioDay(state, ms, studioAcInput(energy, ms))
        assertEquals("off", absent.getString("state"))
        assertEquals(90, absent.getInt("eta"))
        assertEquals(at(960).toEpochMilli(), absent.getLong("etaAtMs"))
        assertTrue(absent.getBoolean("planMatches"))
        assertEquals("16:00", absent.getString("etaClock"))
        assertEquals(0, absent.getJSONArray("history").length())
        assertTrue(absent.stats("off").isNull("actual"))
        assertTrue(absent.stats("off").isNull("diff"))
        assertNull(studioAcInput(energy, ms + 1))
        assertNull(studioAcInput(energy, ms - 5001))
        current.put("hid_ok", false)
        assertNull(studioAcInput(energy, ms))
        current.put("hid_ok", true).put("ac_present", "false")
        assertNull(studioAcInput(energy, ms))
        current.put("ac_present", false)
        assertNull(studioAcInput(energy.put("fresh", false), ms))
    }

    @Test fun freshSensorWinsEvenWhenAcDisagreesAndAcNeverCreatesDelay() {
        val state = sample()
        val snapshot = studioDay(state, now.toEpochMilli(), true)
        assertEquals("sensor", snapshot.getString("source"))
        assertEquals("off", snapshot.getString("state"))
        assertTrue(snapshot.getBoolean("acPresent"))
        assertEquals(90, snapshot.getInt("eta"))
        state.device().put("last_observed_at", at(844).toString())
        state.schedule!!.put("slots", JSONArray().put(slot(900, 960)))
        val live = studioDay(state, now.toEpochMilli(), true)
        assertEquals("ac", live.getString("source"))
        assertEquals("on", live.getString("state"))
        assertEquals(30, live.getInt("eta"))
        assertEquals("15:00", live.getString("etaClock"))
        assertEquals(listOf("15:00", "16:00"), live.cardTimes())
        state.status!!.put("sensor_schedule_group", "different")
        val other = studioDay(state, now.toEpochMilli(), true)
        assertTrue(other.isNull("eta"))
        assertEquals(listOf("15:00", "16:00"), other.cardTimes())
        state.status!!.put("sensor_schedule_group", state.group)
        state.schedule!!.put("slots", JSONArray().put(slot(795, 840)))
        val late = studioDay(state, now.toEpochMilli(), false)
        assertTrue(late.isNull("eta") && late.isNull("delay"))
        assertFalse(late.getBoolean("awaitingSensor"))
    }

    @Test fun explicitBulletinsNeverResurrectOldHoursOrHideTheTwoCards() {
        val state = sample()
        val ms = now.toEpochMilli()
        state.timeline!!.put("day_status", "ScheduleApplies").put("schedule_checked_at", at(660).toString())
            .put("planned", JSONArray().put(slot(900, 960)))
        val saved = studioDay(state.copy(schedule = null), ms)
        assertTrue(saved.dayRow().getBoolean("saved"))
        assertEquals(listOf("15:00", "16:00"), saved.cardTimes())
        assertTrue(saved.isNull("eta"))
        for (status in listOf("EmergencyShutdowns", "WaitingForSchedule", "NoOutages")) {
            state.schedule!!.put("days", JSONArray().put(plan(status = status))).put("slots", JSONArray())
            val model = studioDay(state, ms)
            assertEquals(status == "EmergencyShutdowns", model.getBoolean("emergency"))
            assertEquals(status == "WaitingForSchedule", model.getBoolean("waiting"))
            assertEquals(status, model.dayRow().getString("status"))
            assertEquals(0, model.dayRow().getJSONArray("windows").length())
            assertEquals(status == "NoOutages", model.getBoolean("schedule"))
            assertEquals(listOf("—", "—"), model.cardTimes())
            assertTrue(model.isNull("eta") && model.isNull("delay"))
        }
        val other = studioDay(state.copy(group = "other"), ms)
        assertEquals("UNKNOWN", other.dayRow().getString("status"))
        assertEquals(listOf("—", "—"), other.cardTimes())
        val unknown = studioDay(ViewerState(), ms)
        assertEquals(listOf("—", "—"), unknown.cardTimes())
        assertEquals("unknown", unknown.getString("source"))
        assertEquals(2, unknown.getJSONArray("days").length())
    }

    @Test fun emergencyKeepsScopedSameDayReferenceWithoutProducingConfirmedTimesOrDelay() {
        val state=sample()
        val ref=plan().put("fetched_at",at(360).toString())
            .put("slots",JSONArray().put(slot(795,960).put("id","fixture:$date:795:960").put("date_local",date.toString())))
        state.schedule!!.put("reference_days",JSONArray().put(ref))
            .put("days",JSONArray().put(plan(status="EmergencyShutdowns"))).put("slots",JSONArray())
        fun view() = studioDay(state,now.toEpochMilli())
        val out=view()
        assertEquals(listOf("16:00","—"),out.cardTimes())
        assertTrue(out.getBoolean("emergency") && out.getBoolean("saved") && !out.getBoolean("schedule"))
        assertTrue(out.getJSONArray("events").getJSONObject(0).getBoolean("approximate"))
        assertEquals("13:15–16:00",out.dayRow().getJSONArray("windows").getString(0))
        assertTrue(out.getJSONArray("plan").length()>0 && out.isNull("eta") && out.isNull("delay"))
        assertTrue(out.stats("off").isNull("planned"))
        assertEquals(0,state.schedule!!.getJSONArray("slots").length())
        ref.put("date_local",date.minusDays(1).toString())
        assertEquals(listOf("—","—"),view().cardTimes())
        ref.put("date_local",date.toString()).getJSONArray("slots").getJSONObject(0).put("id","wrong:$date:795:960")
        assertEquals(listOf("—","—"),view().cardTimes())
    }

    @Test fun stationRowsAlternateAfterMissedSamplesAndReopeningWithoutFillingGaps() {
        val state = sample()
        state.status!!.put("primary_device_id", "ecoflow-usb")
        val time = at(480)
        // 07:33, 07:35, 07:37 and 07:39 missing. Only two real changes.
        val packet = JSONObject().put("api_version", 1).put("date_local", date.toString())
            .put("from", at(0).toString()).put("as_of", time.toString())
            .put("periods", JSONArray("[[0,49,false],[49,453,true],[454,455,true]," +
                "[456,457,false],[458,459,false],[460,480,false]]"))
        val ac = projectAcDay(packet, time)!!
        fun dashboard(current: Boolean?, day: JSONObject = ac, extra: Long = 0L) =
            studioDay(state, time.toEpochMilli() + extra, current, day, hasUsbObservation = true)
        val model = dashboard(false)
        val rows = model.getJSONArray("history").objects()
        assertEquals(listOf("off", "on", "off"), rows.map { it.getString("s") })
        assertEquals(listOf("07:36", "00:49", "00:00"), rows.map { it.getString("from") })
        assertEquals(listOf("зараз", "07:35", "00:49"), rows.map { it.getString("to") })
        assertEquals(listOf(22, 405, 49), rows.map { it.getInt("min") })
        assertEquals(2, rows.first().getJSONArray("gaps").length())
        assertEquals(6, model.getJSONArray("actual").length())
        assertEquals(71, model.stats("off").getInt("actual"))
        assertEquals(405, model.stats("on").getInt("actual"))
        assertEquals("08:00", dashboard(null).getJSONArray("history").getJSONObject(0).getString("to"))
        assertFalse(dashboard(true).getJSONArray("history").getJSONObject(0).getBoolean("active"))
        assertFalse(dashboard(false, extra = 91_000).getJSONArray("history").getJSONObject(0).getBoolean("active"))
        val restored = dashboard(false, projectAcDay(JSONObject(packet.toString()), time)!!)
        assertEquals(rows.map { it.getString("s") }, restored.getJSONArray("history").objects().map { it.getString("s") })
    }

    @Test fun primaryTimelineWithoutAcHistoryUsesTheSameTransitionRule() {
        val state = sample().copy(deviceId = "ecoflow-usb")
        state.status!!.put("primary_device_id", "ecoflow-usb")
        state.timeline!!.put("device_id", "ecoflow-usb").put("segments", JSONArray()
            .put(segment(0, 5, "POWER_ON")).put(segment(5, 720, "UNKNOWN"))
            .put(segment(720, 730, "POWER_ON")).put(segment(730, 731, "POWER_OFF"))
            .put(segment(731, 735, "UNKNOWN")).put(segment(735, 870, "POWER_OFF")))
        val model = studioDay(state, now.toEpochMilli(), false)
        val rows = model.getJSONArray("history").objects()
        assertEquals(listOf("off", "on"), rows.map { it.getString("s") })
        assertEquals(listOf(136, 15), rows.map { it.getInt("min") })
        assertEquals(136, model.stats("off").getInt("actual"))
        assertEquals(15, model.stats("on").getInt("actual"))
    }

    @Test fun primaryStationUsesFreshUpdatesAndDoesNotFallBackToAPhoneDuringLoss() {
        val state=sample()
        state.status!!.put("primary_device_id","ecoflow-usb")
        assertEquals("unknown",studioDay(state,now.toEpochMilli()).getString("state"))
        assertEquals("on",studioDay(state,now.toEpochMilli(),true).getString("state"))
        val current = JSONObject().put("online",true).put("hid_ok",true).put("observed_at",now.toString()).put("battery_direction",1)
        val data=JSONObject().put("fresh",true).put("fresh_for_s",5).put("current",current)
        assertNull(studioAcInput(data,now.toEpochMilli()))
        current.put("battery_direction",2)
        assertNull(studioAcInput(data,now.toEpochMilli()))
        current.put("ac_present",false)
        assertEquals(false,studioAcInput(data,now.toEpochMilli()))
        current.put("battery_direction",1).put("ac_present",true)
        assertEquals(true,studioAcInput(data,now.toEpochMilli()))
        assertNull(studioAcInput(data,now.plusSeconds(6).toEpochMilli()))
    }

    @Test fun latestStationRecordWinsWithoutRevivingStaleOrConflictingAc() {
        val state = sample()
        state.status!!.put("primary_device_id","ecoflow-usb")
        val device = state.device().put("device_id","ecoflow-usb").put("effective_state","POWER_ON")
        val ms = now.toEpochMilli()
        fun show(ac: Boolean?, age: Long) = studioDay(
            state, ms, ac, hasUsbObservation = true, usbObservedAtMs = ms - age
        ).getString("state")
        assertEquals("on", show(false, 60_000))
        assertEquals("on", show(null, 60_000))
        assertEquals("on", show(true, 0))
        assertEquals("unknown", show(false, 0))
        assertEquals("unknown", show(null, 0))
        device.put("last_observed_at", now.minusSeconds(60).toString())
        assertEquals("off", show(false, 0))
        assertEquals("unknown", show(null, 0))
        device.put("effective_state", "UNKNOWN")
        assertEquals("unknown", show(true, 90_000))
        device.put("last_observed_at", now.plusSeconds(60).toString())
        assertEquals("off", show(false, 0))
    }

    @Test fun emergencyReferenceEndingAtMidnightCannotPromiseAnExactRestoration() {
        val state = sample()
        val ref = plan().put("fetched_at", at(360).toString())
            .put("slots", JSONArray().put(slot(795,1440).put("id","fixture:$date:795:1440").put("date_local", date.toString())))
        state.schedule!!.put("reference_days", JSONArray().put(ref))
            .put("days", JSONArray().put(plan(status="EmergencyShutdowns"))
                .put(plan(date.plusDays(1), "NoOutages"))).put("slots", JSONArray())
        val model = studioDay(state, now.toEpochMilli())
        val event = model.getJSONArray("events").getJSONObject(0)
        assertEquals("00:00",event.getString("time"))
        assertTrue(event.getBoolean("saved") && event.getBoolean("approximate"))
        assertTrue(model.isNull("etaAtMs"))
    }

    @Test fun conflictsPreserveSavedHoursOnlyWithNoCountdownOrCurrentBoundary() {
        val state = sample()
        for (reason in listOf("yasno_emergency", "yasno_waiting")) {
            state.schedule!!.put("state", "STALE").put("source_error", reason)
            val model = studioDay(state, now.toEpochMilli())
            assertTrue(model.getBoolean("saved"))
            assertEquals(reason == "yasno_emergency", model.getBoolean("emergency"))
            assertEquals(reason == "yasno_waiting", model.getBoolean("waiting"))
            assertEquals(if(reason=="yasno_emergency") listOf("16:00","20:00") else listOf("—", "—"), model.cardTimes())
            assertEquals(3, model.dayRow().getJSONArray("windows").length())
            assertTrue(model.isNull("eta") && model.isNull("delay"))
            assertEquals(reason=="yasno_emergency", model.getJSONArray("plan").length()>0)
        }
    }

    @Test fun tomorrowCanStandAloneAndOldDatesNeverWrapIntoToday() {
        val state = sample()
        state.schedule!!.put("days", JSONArray().put(plan(status = "EmergencyShutdowns")).put(plan(date.plusDays(1))))
            .put("slots", JSONArray().put(slot(1500, 1620)).put(slot(1620, 1650)))
        val model = studioDay(state, now.toEpochMilli())
        assertEquals(listOf("01:00", "03:30"), model.cardTimes())
        assertTrue(model.getJSONArray("events").objects().all { it.getBoolean("tomorrow") })
        assertEquals("01:00–03:30", model.dayRow(1).getJSONArray("windows").getString(0))
        assertTrue(model.isNull("eta"))
        val rollover = studioDay(state, at(5, date.plusDays(1)).toEpochMilli())
        assertTrue(rollover.getBoolean("saved"))
        assertFalse(rollover.getBoolean("emergency"))
        assertEquals("01:00–03:30", rollover.dayRow().getJSONArray("windows").getString(0))
        val expired = studioDay(state, at(5, date.plusDays(2)).toEpochMilli())
        assertEquals(listOf("—", "—"), expired.cardTimes())
        assertEquals("UNKNOWN", expired.dayRow().getString("status"))
    }

    @Test fun nextScheduledOutageSupersedesAnUnfulfilledRestoration() {
        val state = sample()
        state.schedule!!.put("slots", JSONArray().put(slot(780, 840)).put(slot(900, 960)))
        val overdue = studioDay(state, now.toEpochMilli())
        assertEquals(30, overdue.getInt("delay"))
        assertTrue(overdue.isNull("eta"))
        state.schedule!!.put("slots", JSONArray().put(slot(780, 840)).put(slot(855, 960)))
        val current = studioDay(state, now.toEpochMilli())
        assertTrue(current.isNull("delay"))
        assertEquals(90, current.getInt("eta"))
    }

    @Test fun changesKeepTheFullWindowsIdAndDirectionWithoutReplayingPublication() {
        fun edit(a: Int, b: Int, c: Int, d: Int) = JSONObject().put("type", "shift")
            .put("before", JSONArray().put(slot(a, b))).put("after", JSONArray().put(slot(c, d)))
            .put("start_delta_minutes", c - a).put("end_delta_minutes", d - b)
            .put("duration_delta_minutes", d - c - (b - a))
        val edits = JSONArray().put(edit(780, 960, 795, 960)).put(edit(1140, 1320, 1200, 1380))
            .put(edit(360, 445, 360, 450))
        val day = plan().put("before", plan().put("slots", JSONArray().put(slot(360, 445))
            .put(slot(780, 960)).put(slot(1140, 1320))))
            .put("after", plan().put("slots", sample().schedule!!.getJSONArray("slots"))).put("changes", edits)
        val update = JSONObject().put("group", "fixture").put("id", "change-id")
            .put("detected_at", at(750).toString()).put("days", JSONArray().put(day))
        val state = sample().copy(changes = listOf(update))
        val rows = studioDay(state, now.toEpochMilli()).getJSONArray("changes").objects()
        assertEquals(2, rows.size)
        assertEquals("change-id", rows[0].getString("id"))
        assertEquals("13:00–16:00", rows[0].getString("was"))
        assertEquals("13:15–16:00", rows[0].getString("now"))
        assertEquals("−15 хв", rows[0].getString("diff"))
        assertEquals("good", rows[0].getString("kind"))
        assertEquals("зсув +1 год", rows[1].getString("diff"))
        assertEquals("shift", rows[1].getString("kind"))
        day.put("before", JSONObject.NULL).put("changes", JSONArray().put(JSONObject().put("type", "published")))
        assertEquals(0, studioDay(state, now.toEpochMilli()).getJSONArray("changes").length())
    }

    @Test fun kyivDstDaysKeepCivilClockAndRealElapsedDurations() {
        for ((value, elapsed) in listOf("2026-03-29" to 300, "2026-10-25" to 420)) {
            val local = LocalDate.parse(value)
            val atSix = at(elapsed, local)
            val timeline = JSONObject().put("date_local", value).put("device_id", "PRIVATE-DEVICE")
                .put("segments", JSONArray().put(segment(0, elapsed, "POWER_ON", local)))
            val model = studioDay(sample().copy(timeline = timeline, schedule = null), atSix.toEpochMilli())
            assertEquals(360, model.getInt("now"))
            assertEquals(elapsed, model.stats("on").getInt("actual"))
            val arcs = model.getJSONArray("actual")
            assertEquals(360, arcs.getJSONArray(arcs.length() - 1).getInt(1))
            assertTrue(arcs.getJSONArray(0).getInt(1) <= arcs.getJSONArray(1).getInt(0))
        }
    }
}
