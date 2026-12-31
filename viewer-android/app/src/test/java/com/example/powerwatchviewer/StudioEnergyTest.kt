package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class StudioEnergyTest {
    private val now = Instant.parse("2026-12-28T22:00:30Z")

    private fun sample(age: Long = 30) = JSONObject()
        .put("observed_at", now.minusSeconds(age).toString())
        .put("online", true).put("hid_ok", true).put("cdc_ok", true)
        .put("battery_soc_pct", 48.5).put("battery_direction", 1)
        .put("charge_remaining_min", 30).put("discharge_remaining_min", 227)
        .put("input_total_w", 0).put("output_total_w", 218)
        .put("battery_temperature_c", 29).put("ac_present", false)
        .put("ac_output_frequency_hz", 50).put("raw", "private")

    private fun response(vararg items: JSONObject) = JSONObject()
        .put("api_version", 1).put("provider", "relay").put("mode", "shadow")
        .put("device_id", "delta-3-max-plus").put("token", "private")
        .put("as_of", now.toString()).put("fresh", true).put("fresh_for_s", 150)
        .put("items", JSONArray(items.toList()))

    private fun current(item: JSONObject) =
        projectStudioEnergy(response(item), now).getJSONObject("current")

    @Test fun projectionIsPrivateAndNeverInfersGridFromTheStation() {
        val output = projectStudioEnergy(response(sample(180), sample()), now)
        assertEquals(2, output.getJSONArray("items").length())
        assertTrue(output.getBoolean("fresh"))
        val item = output.getJSONObject("current")
        assertEquals(48.5, item.getDouble("battery_soc_pct"), 0.0)
        assertEquals(0, item.getInt("input_total_w"))
        assertEquals(218, item.getInt("output_total_w"))
        assertEquals(227, item.getInt("discharge_remaining_min"))
        assertTrue(item.isNull("charge_remaining_min"))
        assertFalse(item.getBoolean("ac_present"))
        assertTrue(item.isNull("ac_input_frequency_hz"))
        assertFalse(item.has("ac_output_frequency_hz"))
        assertFalse(output.has("device_id"))
        assertFalse(output.toString().contains("private"))
        assertFalse(output.toString().contains("grid"))
    }

    @Test fun onlyTheNewestCoherentSampleCanBeCurrent() {
        val gap = sample().put("cdc_ok", false)
        val hid = projectStudioEnergy(response(sample(90), gap), now).getJSONObject("current")
        assertTrue(hid.isNull("output_total_w"))
        assertTrue(hid.isNull("battery_temperature_c"))
        assertEquals(227, hid.getInt("discharge_remaining_min"))
        val cdc = current(sample().put("hid_ok", false))
        assertTrue(cdc.isNull("battery_soc_pct"))
        assertTrue(cdc.isNull("battery_direction"))
        assertTrue(cdc.isNull("ac_present"))
        assertTrue(cdc.isNull("discharge_remaining_min"))
        assertEquals(218, cdc.getInt("output_total_w"))
        val offline = projectStudioEnergy(response(sample(90), sample().put("online", false)), now)
        assertFalse(offline.getBoolean("fresh"))
        assertTrue(offline.isNull("current"))
        val tail = offline.getJSONArray("items").getJSONObject(1)
        assertFalse(tail.getBoolean("hid_ok"))
        assertTrue(tail.isNull("input_total_w"))
        assertTrue(tail.isNull("battery_soc_pct"))
    }

    @Test fun freshnessIsBoundByTheWorkerAndThePhone() {
        val ageLimit = response(sample(150))
        assertTrue(projectStudioEnergy(ageLimit, now).getBoolean("fresh"))
        assertFalse(projectStudioEnergy(ageLimit, now.plusMillis(1)).getBoolean("fresh"))
        val stale = projectStudioEnergy(response(sample()).put("fresh", false), now)
        assertTrue(stale.isNull("current"))
        assertEquals(1, stale.getJSONArray("items").length())
        assertTrue(projectStudioEnergy(response(sample(151)), now.minusSeconds(20)).isNull("current"))
        assertTrue(projectStudioEnergy(response(sample()).put("fresh_for_s", 29), now).isNull("current"))
        assertTrue(projectStudioEnergy(response(sample()).put("fresh_for_s", 151), now).isNull("current"))
        assertTrue(projectStudioEnergy(response(sample(-1)), now).isNull("current"))
        assertEquals(2, projectStudioEnergy(response(sample(3601), sample(3600), sample()), now)
            .getJSONArray("items").length())
    }

    @Test fun malformedTailNeverPromotesPreviousData() {
        val invalid = listOf(
            response(sample(100), sample().put("observed_at", "private")),
            response(sample(80), sample(90)),
            response(sample()).put("device_id", "other"),
            response(sample()).put("api_version", "1"),
            response(sample()).put("provider", "other"),
            response(sample()).put("mode", "other"),
            response(sample()).put("as_of", "private"),
            response(*Array(62) { sample(62L - it) }),
            response()
        )
        for (payload in invalid) {
            val output = projectStudioEnergy(payload, now)
            assertTrue(output.isNull("current"))
            assertEquals(0, output.getJSONArray("items").length())
        }
    }

    @Test fun numbersAndBooleansAreNotCoercedOrInvented() {
        val item = current(sample().put("battery_soc_pct", 101).put("battery_direction", 2)
            .put("battery_temperature_c", -127).put("output_total_w", "218")
            .put("ac_present", "false").put("ac_input_voltage_v", -1))
        assertTrue(item.isNull("battery_soc_pct"))
        assertTrue(item.isNull("discharge_remaining_min"))
        assertEquals(30, item.getInt("charge_remaining_min"))
        assertTrue(item.isNull("output_total_w"))
        assertTrue(item.isNull("battery_temperature_c"))
        assertTrue(item.isNull("ac_present"))
        assertTrue(item.isNull("ac_input_voltage_v"))
        val idle = current(sample().put("battery_direction", 0).put("battery_soc_pct", 100)
            .put("ac_present", true))
        assertEquals(0, idle.getInt("input_total_w"))
        assertTrue(idle.getBoolean("ac_present"))
        assertTrue(idle.isNull("discharge_remaining_min"))
        assertTrue(idle.isNull("charge_remaining_min"))
    }

    @Test fun rapidTakesPrecedenceAndMustNotRefreshTheOldWattage() {
        val history = projectStudioEnergy(response(sample(33)), now)
        val fast = projectStudioEnergy(response(sample(1).put("output_total_w", 0)).put("fresh_for_s",5), now)
        val combined = combineStudioEnergy(history,fast,null,now)
        assertTrue(combined.getBoolean("rapid"))
        assertEquals(0,combined.getJSONObject("current").getInt("output_total_w"))
        assertEquals(1,combined.getJSONArray("items").length())
        assertFalse(combineStudioEnergy(history,fast,null,now.plusSeconds(5)).getBoolean("fresh"))
        val lost = projectStudioEnergy(response(sample(0).put("online",false)),now)
        assertTrue(combineStudioEnergy(history,lost,null,now).isNull("current"))
        val recovered=projectStudioEnergy(response(sample(0)),now)
        assertEquals(218,combineStudioEnergy(recovered,fast,null,now).getJSONObject("current").getInt("output_total_w"))
    }

    @Test fun acRangeSplitsMissingMinutesAndRejectsStaleDayAndOverlaps() {
        val instant=Instant.parse("2026-12-30T01:00:00Z")
        val doc=JSONObject().put("api_version",1).put("as_of",instant.toString())
            .put("from","2026-12-29T22:00:00Z").put("date_local","2026-12-30")
            .put("periods",JSONArray("[[0,49,false],[50,180,true]]"))
        val out=projectAcDay(doc,instant)!!
        assertEquals(49,out.getInt("off"))
        assertEquals(130,out.getInt("on"))
        assertEquals(2,out.getJSONArray("arcs").length())
        assertTrue(projectAcDay(doc, instant.plusSeconds(86400))==null)
        doc.put("periods",JSONArray("[[0,100,false],[30,70,true]]"))
        assertTrue(projectAcDay(doc,instant)==null)
    }

    @Test fun pendingRefreshKeepsOtherChannelsAndLatestDataUntilTheirOwnDeadlines() {
        val feed = StudioReadings()
        feed.accept("", response(sample(60)), now)
        feed.accept("/live", response(sample(1).put("output_total_w", 319)).put("fresh_for_s", 5), now)
        val shown = feed.snapshot(now)
        assertTrue(shown === feed.snapshot(now.plusSeconds(1)))
        feed.accept("", JSONObject(), now.plusSeconds(2))
        assertTrue(shown === feed.snapshot(now.plusSeconds(2)))
        feed.accept("", response(sample(30)), now.plusSeconds(3))
        assertEquals(319, feed.snapshot(now.plusSeconds(4)).getJSONObject("current").getInt("output_total_w"))
        assertTrue(feed.snapshot(now.plusSeconds(5)).isNull("current"))
        assertEquals(1, feed.snapshot(now.plusSeconds(5)).getJSONArray("items").length())
    }

    @Test fun confirmedEmptyLiveCannotResurrectAnOlderMinuteAndNewObservationRestores() {
        val feed = StudioReadings()
        feed.accept("", response(sample(45)), now)
        val empty = response().put("fresh", false).put("fresh_for_s", 5)
        feed.accept("/live", empty, now)
        assertTrue(feed.snapshot(now).getBoolean("fresh"))
        feed.accept("/live", response(sample(1)).put("fresh_for_s", 5), now)
        feed.accept("/live", empty, now)
        assertTrue(feed.snapshot(now).isNull("current"))
        feed.accept("", response(sample(0)), now)
        assertTrue(feed.snapshot(now).getBoolean("fresh"))
        feed.accept("/live", response(sample(0).put("online", false).put("observed_at", now.plusSeconds(1).toString()))
            .put("as_of", now.plusSeconds(1).toString()).put("fresh_for_s", 5), now.plusSeconds(1))
        assertTrue(feed.snapshot(now.plusSeconds(1)).isNull("current"))
        feed.clear()
        assertEquals(0, feed.snapshot(now.plusSeconds(1)).getJSONArray("items").length())
    }

    @Test fun newestMinuteBridgesLivePauseWithoutReusingOldMeasurements() {
        val feed = StudioReadings()
        feed.accept("/live", response(sample(4)).put("fresh_for_s", 5), now)
        feed.accept("", response(sample(0).put("output_total_w", 224)), now)
        assertEquals(224, feed.snapshot(now.plusSeconds(3)).getJSONObject("current").getInt("output_total_w"))
        feed.accept("", response(sample(60)).put("as_of", now.minusSeconds(30).toString()), now)
        assertEquals(224, feed.snapshot(now.plusSeconds(3)).getJSONObject("current").getInt("output_total_w"))
        feed.accept("", response().put("fresh",false), now)
        assertTrue(feed.snapshot(now.plusSeconds(3)).isNull("current"))
    }

    @Test fun newestObservationSurvivesExpiryAndEmptyLiveUntilANewerMinuteOrClear() {
        val feed = StudioReadings()
        assertTrue(feed.snapshot(now).isNull("observedAtMs"))
        feed.accept("", response(sample(60)), now)
        assertEquals(now.minusSeconds(60).toEpochMilli(), feed.snapshot(now).getLong("observedAtMs"))
        val partial = response(sample(1).put("hid_ok", false).put("output_total_w", 0)).put("fresh_for_s", 5)
        feed.accept("/live", partial, now)
        val latest = feed.snapshot(now)
        val observed = now.minusSeconds(1).toEpochMilli()
        assertEquals(observed, latest.getLong("observedAtMs"))
        assertTrue(latest.getJSONObject("current").isNull("ac_present"))
        assertEquals(0, latest.getJSONObject("current").getInt("output_total_w"))
        val expired = feed.snapshot(now.plusSeconds(5))
        assertTrue(expired.isNull("current"))
        assertEquals(observed, expired.getLong("observedAtMs"))
        for (age in 5L..6L) {
            val at = now.plusSeconds(age)
            feed.accept("/live", response().put("fresh", false).put("fresh_for_s", 5).put("as_of", at.toString()), at)
            val empty = feed.snapshot(at)
            assertTrue(empty.isNull("current"))
            assertTrue(empty.getBoolean("observed"))
            assertEquals(observed, empty.getLong("observedAtMs"))
        }
        val at = now.plusSeconds(7)
        feed.accept("", response(sample(-7)).put("as_of", at.toString()), at)
        assertEquals(at.toEpochMilli(), feed.snapshot(at).getLong("observedAtMs"))
        assertTrue(feed.snapshot(at).getBoolean("fresh"))
        assertTrue(feed.clear().isNull("observedAtMs"))
        assertFalse(feed.snapshot(at).getBoolean("observed"))
    }

    @Test fun explicitUnknownAdvancesTheObservationClockEvenWithNoCurrentValues() {
        val feed = StudioReadings()
        for (age in listOf(4L, 1L)) {
            feed.accept("/live", response(sample(age).put("online", false)).put("fresh_for_s", 5), now)
            val missing = feed.snapshot(now)
            assertTrue(missing.isNull("current"))
            assertEquals(now.minusSeconds(age).toEpochMilli(), missing.getLong("observedAtMs"))
        }
    }

    @Test fun conflictingSimultaneousReadingsSuppressAcAndDirectionWithoutMixingChannels() {
        val minute = response(sample(1).put("output_total_w", 214))
        val live = response(sample(1).put("ac_present", true).put("output_total_w", 370)).put("fresh_for_s", 5)
        val history = projectStudioEnergy(minute, now)
        val rapid = projectStudioEnergy(live, now)
        val result = combineStudioEnergy(history, rapid, null, now)
        val current = result.getJSONObject("current")
        assertTrue(current.isNull("ac_present"))
        assertTrue(current.isNull("battery_direction"))
        assertTrue(current.isNull("discharge_remaining_min"))
        assertTrue(studioAcInput(result, now.toEpochMilli()) == null)
        assertEquals(214, current.getInt("output_total_w"))
        assertFalse(history.getJSONObject("current").getBoolean("ac_present"))
        assertTrue(rapid.getJSONObject("current").getBoolean("ac_present"))
        val partial = projectStudioEnergy(response(sample(1).put("cdc_ok", false)), now)
        assertTrue(combineStudioEnergy(partial, rapid, null, now).getJSONObject("current").isNull("output_total_w"))
        val feed = StudioReadings()
        feed.accept("/live", live, now)
        feed.accept("", minute, now)
        val first = feed.snapshot(now)
        assertTrue(first.getJSONObject("current").isNull("ac_present"))
        assertTrue(first === feed.snapshot(now.plusMillis(500)))
    }

    @Test fun sameDirectionDoesNotReplaceMissingAcOnTheOtherFeed() {
        val known = projectStudioEnergy(response(sample(1)), now)
        val missing = projectStudioEnergy(response(sample(1).put("ac_present", JSONObject.NULL)), now)
        for ((one, two) in listOf(known to missing, missing to known)) {
            val result = combineStudioEnergy(one, two, null, now)
            assertTrue(result.getJSONObject("current").isNull("ac_present"))
            assertTrue(result.getJSONObject("current").isNull("battery_direction"))
        }
    }

    @Test fun correctedSameTimestampRemainsDisputedUntilANewerObservation() {
        val feed = StudioReadings()
        feed.accept("/live", response(sample(1)).put("fresh_for_s", 5), now)
        for (age in 1L..2L) {
            val at = now.plusSeconds(age)
            val correction = response(sample(1).put("ac_present", true).put("output_total_w", 275))
                .put("fresh_for_s", 5).put("as_of", at.toString())
            feed.accept("/live", correction, at)
            val current = feed.snapshot(at).getJSONObject("current")
            assertTrue(current.isNull("ac_present"))
            assertTrue(current.isNull("battery_direction"))
            assertEquals(275, current.getInt("output_total_w"))
        }
        val at = now.plusSeconds(3)
        feed.accept("/live", response(sample(-3).put("ac_present", true))
            .put("fresh_for_s", 5).put("as_of", at.toString()), at)
        assertTrue(feed.snapshot(at).getJSONObject("current").getBoolean("ac_present"))
    }

    @Test fun delayedAcPacketAndOlderLiveObservationCannotRollBackTheDisplay() {
        val feed = StudioReadings()
        fun ac(time: Instant, present: Boolean) = JSONObject().put("api_version", 1)
            .put("date_local", "2026-12-29").put("from", now.minusSeconds(30).toString())
            .put("as_of", time.toString()).put("periods", JSONArray("[[0,1,$present]]"))
        feed.accept("/ac", ac(now, true), now)
        feed.accept("/ac", ac(now.minusSeconds(2), false), now)
        feed.accept("/live", response(sample(1).put("output_total_w", 272)).put("fresh_for_s", 5), now)
        feed.accept("/live", response(sample(2)).put("fresh_for_s", 5)
            .put("as_of", now.plusSeconds(1).toString()), now.plusSeconds(1))
        val result = feed.snapshot(now.plusSeconds(1))
        assertEquals(272, result.getJSONObject("current").getInt("output_total_w"))
        assertEquals("on", result.getJSONObject("acDay").getJSONArray("rows").getJSONObject(0).getString("s"))
    }

    @Test fun fallingLiveWattsKeepTheSameMinutePeakWithoutChangingCurrentOrHistory() {
        val feed = StudioReadings()
        val high = response(sample(2).put("output_total_w", 233)).put("fresh_for_s", 5)
        val low = response(sample(1).put("input_total_w", 81.5)).put("fresh_for_s", 5)
        val original = low.toString()
        feed.accept("/live", high, now)
        val first = feed.snapshot(now)
        feed.accept("/live", low, now)
        val second = feed.snapshot(now)
        assertEquals(233, second.getInt("peakOutputW"))
        assertEquals(81.5, second.getDouble("peakInputW"), 0.0)
        assertEquals(218, second.getJSONObject("current").getInt("output_total_w"))
        assertEquals(0, second.getJSONArray("items").length())
        assertEquals(0, first.getInt("peakInputW"))
        assertEquals(original, low.toString())
        assertFalse(second.toString().contains("private"))
        assertTrue(second === feed.snapshot(now.plusSeconds(1)))
    }

    @Test fun currentMinuteContributesEvenWhenLiveAlreadySupersedesIt() {
        val feed = StudioReadings()
        feed.accept("/live", response(sample(1)).put("fresh_for_s", 5), now)
        feed.accept("", response(sample(90).put("output_total_w", 999),
            sample(20).put("output_total_w", 301).put("input_total_w", 140)), now)
        val result = feed.snapshot(now)
        assertTrue(result.getBoolean("rapid"))
        assertEquals(218, result.getJSONObject("current").getInt("output_total_w"))
        assertEquals(301, result.getInt("peakOutputW"))
        assertEquals(140, result.getInt("peakInputW"))
        assertEquals(999, result.getJSONArray("items").getJSONObject(0).getInt("output_total_w"))
    }

    @Test fun peaksDropOnlyWhenTheirMeasuredMinuteLeavesTheHalfHourAxis() {
        val feed = StudioReadings()
        fun add(at: Instant, output: Int): JSONObject {
            val row = sample().put("observed_at", at.toString()).put("output_total_w", output)
            feed.accept("/live", response(row).put("as_of", at.toString()).put("fresh_for_s", 5), at)
            return feed.snapshot(at)
        }
        val start = now.minusSeconds(30)
        add(start, 700)
        add(start.plusSeconds(60), 400)
        assertEquals(700, add(start.plusSeconds(30 * 60L + 59), 233).getInt("peakOutputW"))
        assertEquals(400, add(start.plusSeconds(31 * 60L), 218).getInt("peakOutputW"))
        assertEquals(233, add(start.plusSeconds(32 * 60L), 100).getInt("peakOutputW"))
        assertEquals(0, add(start.plusSeconds(64 * 60L), 0).getInt("peakOutputW"))
    }

    @Test fun invalidOrAbsentReadingsCannotCreatePeaksOrFillMissingWatts() {
        val feed = StudioReadings()
        fun high(age: Long) = sample(age).put("input_total_w", 999).put("output_total_w", 999)
        feed.accept("/live", response(high(8)), now)
        feed.accept("/live", response(high(7)).put("fresh_for_s", 5), now)
        feed.accept("", response(high(6)).put("fresh", false), now)
        feed.accept("/live", response(high(5).put("online", false)).put("fresh_for_s", 5), now)
        feed.accept("/live", response(high(4).put("cdc_ok", false)).put("fresh_for_s", 5), now)
        feed.accept("/live", response(sample(3).put("input_total_w", -1).put("output_total_w", 100_001))
            .put("fresh_for_s", 5), now)
        val unknown = feed.snapshot(now)
        assertTrue(unknown.isNull("peakInputW"))
        assertTrue(unknown.isNull("peakOutputW"))
        feed.accept("/live", response(sample(2).put("output_total_w", "218")).put("fresh_for_s", 5), now)
        assertEquals(0, feed.snapshot(now).getInt("peakInputW"))
        assertTrue(feed.snapshot(now).isNull("peakOutputW"))
        feed.accept("/live", response(sample(1).put("input_total_w", JSONObject.NULL)).put("fresh_for_s", 5), now)
        val partial = feed.snapshot(now)
        assertTrue(partial.getJSONObject("current").isNull("input_total_w"))
        assertEquals(0, partial.getInt("peakInputW"))
        assertEquals(218, partial.getInt("peakOutputW"))
    }

    @Test fun expiryHidesPeaksAndRevocationForgetsThemAcrossGrants() {
        val feed = StudioReadings()
        feed.accept("", response(sample(30)), now)
        feed.accept("/live", response(sample(1).put("output_total_w", 401).put("input_total_w", 99))
            .put("fresh_for_s", 5), now)
        val expired = feed.snapshot(now.plusSeconds(5))
        assertTrue(expired.isNull("current"))
        assertTrue(expired.isNull("peakInputW"))
        assertTrue(expired.isNull("peakOutputW"))
        val resumed = response(sample(-6)).put("as_of", now.plusSeconds(6).toString()).put("fresh_for_s", 5)
        feed.accept("/live", resumed, now.plusSeconds(6))
        assertEquals(401, feed.snapshot(now.plusSeconds(6)).getInt("peakOutputW"))
        val cleared = feed.clear()
        assertTrue(cleared.isNull("peakOutputW"))
        assertTrue(cleared.isNull("peakInputW"))
        feed.accept("/live", resumed, now.plusSeconds(6))
        assertEquals(218, feed.snapshot(now.plusSeconds(6)).getInt("peakOutputW"))
        assertEquals(0, feed.snapshot(now.plusSeconds(6)).getInt("peakInputW"))
    }

    @Test fun phoneClockSkewIsAccountedForOnceAndRetriesDoNotRenewFreshness() {
        val feed = StudioReadings()
        val phone = now.plusMillis(1200)
        val live = response(sample(4)).put("fresh_for_s", 5)
        feed.accept("/live", live, phone, 100)
        val visible = feed.snapshot(phone)
        assertTrue(visible.getBoolean("fresh"))
        assertEquals(false, studioAcInput(visible, phone.toEpochMilli()))
        feed.accept("/live", live, phone.plusMillis(1100), 100)
        assertTrue(feed.snapshot(phone.plusMillis(1100)).isNull("current"))
    }

    @Test fun slowFirstResponseAllowsLaterCalibrationButReplayCannotReviveAnExpiredSample() {
        val feed = StudioReadings()
        val phone = now.plusMillis(1200)
        val slow = response(sample(4)).put("fresh_for_s", 5)
        feed.accept("/live", slow, phone, 1500)
        assertTrue(feed.snapshot(phone).isNull("current"))
        feed.accept("/live", slow, phone.plusMillis(200), 100)
        assertTrue(feed.snapshot(phone.plusMillis(200)).isNull("current"))
        val next = response(sample(3)).put("as_of", now.plusSeconds(1).toString()).put("fresh_for_s", 5)
        feed.accept("/live", next, phone.plusSeconds(1), 100)
        val visible = feed.snapshot(phone.plusSeconds(1))
        assertEquals(-1150L, visible.getLong("clockOffsetMs"))
        assertTrue(visible.getBoolean("fresh"))
        assertTrue(feed.snapshot(phone.plusMillis(1950)).getBoolean("fresh"))
        assertTrue(feed.snapshot(phone.plusMillis(1951)).isNull("current"))
    }

    @Test fun minuteBoundaryRechecksOnlyAnUploadThatMayStillBeInFlight() {
        val delayed = response(sample(90)).put("as_of", now.minusSeconds(27).toString())
        assertEquals(5_000L, studioRefreshDelay(delayed))
        assertEquals(55_000L, studioRefreshDelay(delayed.put("as_of", now.minusSeconds(22).toString())))
        val partial = response(sample(30).put("cdc_ok", false)).put("as_of", now.minusSeconds(27).toString())
        assertEquals(60_000L, studioRefreshDelay(partial))
        assertEquals(60_000L, studioRefreshDelay(response(sample(150)).put("as_of", now.minusSeconds(27).toString())))
    }

    @Test fun acBoundaryRechecksThePreviousMinuteOnlyOnceUsingExclusiveEndOffsets() {
        val start = now.minusSeconds(30)
        val time = start.plusSeconds(183)
        val delayed = JSONObject().put("from", start.toString()).put("as_of", time.toString())
            .put("periods", JSONArray("[[0,1,false],[2,3,true]]"))
        assertEquals(5_000L, studioRefreshDelay(delayed))
        assertEquals(60_000L, studioRefreshDelay(delayed, Math.floorDiv(time.epochSecond, 60L)))
        assertEquals(60_000L, studioRefreshDelay(delayed.put("periods", JSONArray("[[0,4,true]]"))))
        assertEquals(60_000L, studioRefreshDelay(delayed.put("periods", JSONArray("[[0,2,true]]"))))
        assertEquals(60_000L, studioRefreshDelay(delayed.put("periods", JSONArray())))
    }

    @Test fun historyPollsAlignToUploadsWithoutBurstsOrCumulativeDrift() {
        fun at(ms: Long) = JSONObject().put("as_of", Instant.ofEpochMilli(ms).toString())
        assertEquals(13_000L, studioRefreshDelay(at(50_000L)))
        assertEquals(6_700L, studioRefreshDelay(at(56_300L)))
        assertEquals(5_000L, studioRefreshDelay(at(59_000L)))
        assertEquals(5_000L, studioRefreshDelay(at(59_999L)))
        assertEquals(63_000L, studioRefreshDelay(at(60_000L)))
        assertEquals(61_500L, studioRefreshDelay(at(61_500L)))
        assertEquals(62_100L, studioRefreshDelay(at(60_900L)))
        assertEquals(15_000L, studioRefreshDelay(null))
    }
}
