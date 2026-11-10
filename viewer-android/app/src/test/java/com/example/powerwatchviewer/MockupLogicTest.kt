package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class MockupLogicTest {
    private val date="2026-11-06"
    private fun at(clock: String,day: String=date)=LocalDate.parse(day).atTime(java.time.LocalTime.parse(clock)).atZone(Kyiv).toInstant().toEpochMilli()
    private fun iso(value: Long)=Instant.ofEpochMilli(value).toString()
    private fun slot(a: String,b: String)=JSONObject().put("start_utc",iso(at(a))).put("end_utc",iso(at(b)))
    private fun snapshot(a: String,b: String)=JSONObject().put("status","ScheduleApplies").put("slots",JSONArray().put(slot(a,b)))
    private fun change(id: String,detected: String,before: JSONObject?,after: JSONObject)=JSONObject().put("id",id).put("detected_at",detected).put("days",JSONArray().put(JSONObject().put("date_local",date).put("before",before?:JSONObject.NULL).put("after",after)))
    private fun day(day: String=date): JSONObject {
        val date=LocalDate.parse(day)
        return JSONObject().put("date_local",day).put("start",date.atStartOfDay(Kyiv).toInstant().toString()).put("end",date.plusDays(1).atStartOfDay(Kyiv).toInstant().toString()).put("day_status","ScheduleApplies")
    }
    @Test fun singleTimelineKeepsUnmeasuredTailUnknownAndMarksOnlyFutureAsPlan() {
        fun measured(a: String,b: String,state: String)=JSONObject().put("start",iso(at(a))).put("end",iso(at(b))).put("state",state)
        val view=day().put("segments",JSONArray().put(measured("00:00","07:03","POWER_ON")).put(measured("07:03","12:46","POWER_OFF"))).put("planned",JSONArray().put(slot("10:00","21:30")))
        val result=homeTimeline(view,at("12:50"))
        assertTrue(result.any {!it.planned&&it.state=="UNKNOWN"&&it.start==at("12:46")&&it.end==at("12:50")})
        assertTrue(result.filter {it.planned}.all {it.start>=at("12:50")})
        assertTrue(result.filter {!it.planned&&it.state=="POWER_OFF"}.all {it.end<=at("12:46")})
        assertEquals(86400000L,result.sumOf {it.end-it.start})
        result.zipWithNext().forEach {(a,b)->assertEquals(a.end,b.start)}
    }
    @Test fun timelineNeverLabelsAnUnpublishedOrEmergencyFutureAsKnownPower() {
        val view=day().put("day_status","EmergencyShutdowns").put("planned",JSONArray().put(slot("10:00","21:30")))
        assertTrue(homeTimeline(view,at("12:50")).filter {it.planned}.all {it.state=="UNKNOWN"})
        assertTrue(homeTimeline(view,at("00:00")-1).all {it.planned})
    }
    @Test fun repeatedKyivHourUsesRealElapsedTimeAndTheSameAxis() {
        val view=day("2026-10-25").put("day_status","NoOutages")
        val start=timestamp(view.getString("start"))!!
        val all=homeTimeline(view,start+5*3600000)
        assertEquals(25*3600000L,all.sumOf {it.end-it.start})
        assertEquals(5.0/25,chartFraction(start+5*3600000,start,timestamp(view.getString("end"))!!).toDouble(),.00001)
        assertEquals(1500.0,dailyScale(listOf(view)),0.0)
    }
    @Test fun partialAndUnobservedDaysCannotBecomeAFalseImprovementOrAZero() {
        val view=day("2026-11-05").put("actual_outage_minutes",60).put("planned_outage_minutes",120).put("observed_minutes",300).put("unknown_minutes",1140)
        assertNull(completeDayDelta(view,date));assertEquals(60.0,measuredDuration(view)!!,0.0)
        view.put("observed_minutes",1440).put("unknown_minutes",0)
        assertEquals(-60.0,completeDayDelta(view,date)!!,0.0)
        view.put("date_local",date);assertNull(completeDayDelta(view,date))
        view.put("actual_outage_minutes",0).put("observed_minutes",0);assertNull(measuredDuration(view))
        view.put("date_local","2026-11-05").put("observed_minutes",1440)
        assertEquals(0.0,measuredDuration(view)!!,0.0)
    }
    @Test fun groupNetIsComputedFromConnectedSnapshotsRatherThanIllustrativeDeltas() {
        val a=snapshot("13:00","20:30");val b=snapshot("12:00","21:30")
        val publication=change("first",iso(at("06:10")),null,a)
        val shift=change("shift",iso(at("12:45")),a,b).put("delta_minutes",180)
        val groups=changeDateGroups(listOf(shift,publication,shift))
        assertEquals(1,groups.size);assertEquals(2,groups.single().changes.size)
        assertEquals(120.0,groups.single().delta!!,0.0)
        assertNull(changeGroupDelta(listOf(publication)))
    }
    @Test fun missingVersionsAndMultipleAffectedDaysDoNotGetInventedNetValues() {
        val a=snapshot("13:00","20:30");val b=snapshot("12:00","21:30");val c=snapshot("12:30","21:30")
        val first=change("first",iso(at("06:10")),a,b)
        val gap=change("gap",iso(at("12:45")),a,c)
        assertNull(changeGroupDelta(listOf(first,gap)))
        gap.getJSONArray("days").getJSONObject(0).put("date_local","2026-11-07")
        assertNull(changeGroupDelta(listOf(first,gap)))
        first.getJSONArray("days").getJSONObject(0).getJSONObject("after").put("status","EmergencyShutdowns")
        assertNull(changeGroupDelta(listOf(first)))
    }
    @Test fun historyGroupsFollowKyivMidnightRatherThanTheUtcDate() {
        val a=snapshot("13:00","20:30")
        val groups=changeDateGroups(listOf(change("a","2026-11-05T22:30:00Z",null,a),change("b","2026-11-05T21:30:00Z",null,a)))
        assertEquals(listOf("2026-11-06","2026-11-05"),groups.map {it.date})
    }
    @Test fun displayedMinuteValuesComeFromBoundariesAndRejectInvalidNumbers() {
        assertEquals("3:47",durationClock((at("10:50")-at("07:03"))/60000.0))
        assertEquals("0:00",durationClock(0.0));assertEquals("—",durationClock(null))
        assertEquals("—",durationClock(Double.NaN));assertEquals("—",durationClock(-1.0))
        assertEquals("+2 год 0 хв",signedMinutes(120.0));assertEquals("−30 хв",signedMinutes(-30.0))
    }
    @Test fun comparisonShowsOnlyPlannedOutagesAndDoesNotTreatFutureAsMeasured() {
        val plan=chartIntervals(day(),listOf(slot("10:00","12:00")),true)
        fun evidence(a: String,b: String,state: String)=JSONObject().put("start",iso(at(a))).put("end",iso(at(b))).put("state",state)
        val actual=chartIntervals(day(),listOf(evidence("09:00","10:30","POWER_ON"),evidence("10:30","12:30","POWER_OFF")),false)
        val result=plannedOutageEvidence(plan,actual,at("11:00"))
        assertEquals(listOf("POWER_ON","POWER_OFF","UNKNOWN"),result.map {it.state})
        assertEquals(listOf(at("10:00"),at("10:30"),at("11:00")),result.map {it.start})
        assertEquals(at("12:00"),result.last().end)
    }
    @Test fun changeHighlightsTheActualDifferenceAndRequiresTwoKnownPlans() {
        val before=chartIntervals(day(),listOf(slot("10:00","13:00")),true)
        val after=chartIntervals(day(),listOf(slot("11:00","14:00")),true)
        val changed=changedSchedulePeriods(before,after)
        assertEquals(listOf(at("10:00") to at("11:00"),at("13:00") to at("14:00")),changed.map {it.start to it.end})
        assertEquals(listOf("POWER_ON","POWER_OFF"),changed.map {it.right.state})
        assertTrue(changedSchedulePeriods(emptyList(),after).isEmpty())
    }
    @Test fun cachedChangesFromThePreviousGroupStayOutOfTheCurrentFeed() {
        assertFalse(matchesViewerGroup(JSONObject().put("group","1.1"),"2.1"))
        assertTrue(matchesViewerGroup(JSONObject().put("group","2.1"),"2.1"))
        assertTrue(matchesViewerGroup(JSONObject(),"2.1"))
    }
}
