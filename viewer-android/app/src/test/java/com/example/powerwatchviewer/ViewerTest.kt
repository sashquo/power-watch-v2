package com.example.powerwatchviewer
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
class ViewerTest {
    @Test fun repeatedUpdatesCollapseButGapsAndRestartsStayVisible() {
        fun e(m:Int,state:String="POWER_OFF",kind:String="heartbeat")=JSONObject().put("event_id","TEST-$m").put("observed_at",java.time.Instant.parse("2026-10-14T00:00:00Z").plusSeconds(m*60L).toString()).put("state",state).put("kind",kind)
        val p=observationPeriods(listOf(e(0),e(5),e(10),e(40),e(45,"POWER_ON","transition"),e(50,"POWER_ON")))
        assertEquals(4,p.size);assertEquals(2,p.first().records.size);assertTrue(p[2].gap);assertEquals(3,p.last().records.size)
        assertEquals(2,observationPeriods(listOf(e(0),e(5,kind="startup"))).size)
    }
    @Test fun emojiStayInTitleAndSavedPlanIsExplicitlyAvailableWithoutClaimingFreshness() {
        assertEquals("Ну все, припливли.",notificationBody("🕯️ Ну все, припливли."))
        assertEquals("Година до повернення.",notificationBody("Година до повернення. ⚡"))
        val now=java.time.Instant.parse("2026-10-14T09:00:00Z").toEpochMilli()
        val s=JSONObject().put("state","STALE").put("fetched_at","2026-10-14T05:00:00Z").put("slots",org.json.JSONArray().put(JSONObject().put("status","ScheduleApplies").put("start_utc","2026-10-14T10:00:00Z").put("end_utc","2026-10-14T11:00:00Z")))
        assertNull(nextPlanChange(s,now));val saved=nextPlanChange(s,now,allowSaved=true)!!;assertFalse(saved.verified);assertFalse(saved.restoring)
        val timeline=JSONObject().put("date_local",today()).put("schedule_state","ScheduleApplies").put("schedule_checked_at","2026-10-14T05:00:00Z").put("planned_outage_minutes",60)
        assertEquals(60.0,displayTimeline(timeline,now)!!.nullableNumber("planned_outage_minutes")!!,0.0)
    }
    @Test fun minuteDeltasDoNotInventZeroOrReverseEarlyAndLate() {
        assertEquals("Дали на 9 хв раніше",deltaLabel(-9.4,"Дали"));assertEquals("Вимкнули на 3 хв пізніше",deltaLabel(3.0,"Вимкнули"))
        assertEquals("Дали у межах хвилини",deltaLabel(-0.4,"Дали"));assertEquals("Межу не зафіксовано",deltaLabel(null,"Дали"))
    }
    @Test fun relativeDatesFollowKyivAndRemainHonestAcrossYearBoundary() {
        val reference="2026-10-13"
        assertEquals("Сьогодні",dayLabel("2026-10-13",reference));assertEquals("Завтра",dayLabel("2026-10-14",reference))
        assertEquals("Вчора",dayLabel("2026-10-12",reference));assertEquals("12.10.2025",dayLabel("2025-10-12",reference))
        assertEquals("Завтра",dayLabel("2027-01-01","2026-12-31"))
        val now=java.time.Instant.parse("2026-10-12T22:10:00Z").toEpochMilli()
        assertEquals("Сьогодні · 15:00",friendlyTime("2026-10-13T12:00:00Z",now));assertEquals("—",friendlyTime("bad",now))
    }
    @Test fun credentialsRequireHttpsOriginAndNoUserInfo() {
        assertTrue(validServer("https://example.test"));assertFalse(validServer("http://example.test"))
        assertFalse(validServer("https://secret@example.test"));assertFalse(validServer("https://example.test/token?foo=bar"))
        assertFalse(validServer("https://example.test#secret"))
    }
    @Test fun offlineCacheExpiresToUnknown() {
        val d=JSONObject().put("effective_state","POWER_OFF").put("last_observed_at","2026-01-01T00:00:00Z")
        assertEquals("POWER_OFF",effectiveState(d,java.time.Instant.parse("2026-01-01T00:05:00Z").toEpochMilli()))
        assertEquals("UNKNOWN",effectiveState(d,java.time.Instant.parse("2026-01-01T00:16:00Z").toEpochMilli()))
    }
    @Test fun noObservationIsNotZeroMinutes() { assertNull(JSONObject("{\"actual_outage_minutes\":null}").nullableNumber("actual_outage_minutes"));assertEquals("—",minutes(null)) }
    @Test fun kyivFormattingIncludesDst() { assertEquals("03:00",localTime("2026-01-01T01:00:00Z"));assertEquals("04:00",localTime("2026-07-01T01:00:00Z")) }
    @Test fun nextChangeMergesAdjacentOutagesAndUsesCurrentPlanOnly() {
        val now=java.time.Instant.parse("2026-10-12T10:00:00Z").toEpochMilli()
        val s=JSONObject().put("state","FRESH").put("fetched_at","2026-10-12T09:59:00Z").put("slots",org.json.JSONArray()
            .put(JSONObject().put("status","ScheduleApplies").put("start_utc","2026-10-12T09:00:00Z").put("end_utc","2026-10-12T11:00:00Z"))
            .put(JSONObject().put("status","ScheduleApplies").put("start_utc","2026-10-12T11:00:00Z").put("end_utc","2026-10-12T12:00:00Z")))
        assertEquals(PlanChange(java.time.Instant.parse("2026-10-12T12:00:00Z").toEpochMilli(),true,start=java.time.Instant.parse("2026-10-12T09:00:00Z").toEpochMilli()),nextPlanChange(s,now))
        s.put("state","STALE");assertNull(nextPlanChange(s,now))
        s.put("state","FRESH").put("fetched_at","2026-10-12T09:29:00Z");assertNull(nextPlanChange(s,now))
    }
    @Test fun tentativeAndEmergencyPlansNeverProduceCountdown() {
        val now=java.time.Instant.parse("2026-10-12T10:00:00Z").toEpochMilli()
        for(status in listOf("WaitingForSchedule","EmergencyShutdowns")) {
            val s=JSONObject().put("state","FRESH").put("fetched_at","2026-10-12T09:59:00Z").put("slots",org.json.JSONArray().put(JSONObject().put("status",status).put("start_utc","2026-10-12T11:00:00Z").put("end_utc","2026-10-12T12:00:00Z")))
            assertNull(nextPlanChange(s,now))
        }
    }
    @Test fun coincidentOutageEdgesAreNotSwitches() {
        val slots = org.json.JSONArray()
        for ((a,b) in listOf(11 to 14, 10 to 13, 14 to 15, 11 to 12, 16 to 16)) {
            slots.put(JSONObject().put("status", "ScheduleApplies")
                .put("start_utc", "2026-10-15T" + a + ":00:00Z")
                .put("end_utc", "2026-10-15T" + b + ":00:00Z"))
        }
        val merged = mergedOutageWindows(JSONObject().put("slots",slots)).single()
        assertEquals(timestamp("2026-10-15T10:00:00Z"),merged.first)
        assertEquals(timestamp("2026-10-15T15:00:00Z"),merged.second)
    }

    @Test fun countdownRoundsUpAndNeverGoesNegative() {
        assertEquals("1 хв",countdown(1,0));assertEquals("1 год 1 хв",countdown(3600001,0));assertEquals("0 хв",countdown(1,2))
    }

    @Test fun repeatedCivilHourHasTwoDistinctVisualAndSpokenOffsets() {
        val a = "2026-10-25T00:30:00Z"
        val b = "2026-10-25T01:30:00Z"
        val labels = scheduleWindowLabels(java.time.LocalDate.parse("2026-10-25"), listOf(timestamp(a)!! to timestamp(b)!!)).single()
        assertEquals("03:30 UTC+03–03:30 UTC+02", labels.full)
        assertEquals(labels.full, labels.compact)
        assertEquals("03:30", localTime("2026-10-26T01:30:00Z"))
    }

    @Test fun oldTzdbRetainsKyivRulesAndNeverFallsBackToAPermanentOffset() {
        val zone = kyivZone { key ->
            if (key == "Europe/Kiev") java.time.ZoneId.of(key) else throw java.time.zone.ZoneRulesException(key)
        }
        for ((date, hours) in listOf("2026-03-29" to 23L,"2026-10-25" to 25L)) {
            val day = java.time.LocalDate.parse(date)
            assertEquals(hours,java.time.Duration.between(day.atStartOfDay(zone),day.plusDays(1).atStartOfDay(zone)).toHours())
        }
        assertEquals(java.time.ZoneOffset.UTC,kyivZone { throw java.time.zone.ZoneRulesException(it) })
    }

    @Test fun conflictingStateAndMalformedTtlCannotPublishAFreshReading() {
        val now = java.time.Instant.parse("2026-12-29T15:30:00Z")
        val row = JSONObject().put("last_observed_at",now.toString()).put("effective_state","POWER_OFF")
            .put("device_id","ecoflow-usb").put("last_known_state","POWER_ON")
        assertEquals("UNKNOWN",effectiveState(row,now.toEpochMilli()))
        row.put("last_known_state","POWER_OFF")
        for (value in listOf(1.5, 0, -1, "150", JSONObject.NULL))
            assertEquals("UNKNOWN",effectiveState(row.put("fresh_for_s",value),now.toEpochMilli()))
        assertEquals("POWER_OFF",effectiveState(row.put("fresh_for_s",150),now.toEpochMilli()))
        assertNull(row.put("actual_outage_minutes","NaN").nullableNumber("actual_outage_minutes"))
    }

    @Test fun newBindingCannotMixOriginsOrReuseTheOldExpiry() {
        val first = "https://one.invalid"
        val second = "https://two.invalid"
        val now = java.time.Instant.parse("2026-12-28T00:00:00Z")
        val encoded = ViewerSession(second, "test-B", now.plusSeconds(1).toString()).encode()
        val decoded = requireNotNull(ViewerSession.decode(encoded,first,now.minusSeconds(30).toString()))
        assertFalse(decoded.matches(first, "test-B"))
        assertFalse(decoded.matches(second, "test-A"))
        assertTrue(decoded.matches(second, "test-B"))
        assertTrue(decoded.valid(now))
        assertFalse(decoded.valid(now.plusSeconds(1)))
        assertFalse(ViewerSession(second, "test-B", now.plusSeconds(1).toString(), revoked = true).valid(now))
        assertNull(ViewerSession.decode(encoded.dropLast(1),first,null))
        assertNull(ViewerSession.decode("test-A",null,null))
        assertTrue(requireNotNull(ViewerSession.decode("test-A",first,null)).matches(first,"test-A"))
    }
}
