package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class CockpitLogicTest {
    private val date="2026-11-03"
    private val start=LocalDate.parse(date).atStartOfDay(Kyiv).toInstant().toEpochMilli()
    private fun at(hour: Int)=start+hour*3600000L
    private fun slot(a: Int,b: Int)=JSONObject().put("status","ScheduleApplies").put("start_utc",Instant.ofEpochMilli(at(a)).toString()).put("end_utc",Instant.ofEpochMilli(at(b)).toString())
    private fun schedule()=JSONObject().put("state","FRESH").put("fetched_at",Instant.ofEpochMilli(at(12)).toString()).put("days",JSONArray().put(JSONObject().put("date_local",date).put("status","ScheduleApplies"))).put("slots",JSONArray().put(slot(11,15)).put(slot(18,21)))
    @Test fun actualOnSkipsActivePlannedOutageAndOffUsesItsOwnWindow() {
        assertEquals(at(18),cockpitNext(schedule(),"POWER_ON",at(12))!!.at)
        assertEquals(at(15),cockpitNext(schedule(),"POWER_OFF",at(12))!!.at)
        assertNull(cockpitNext(schedule(),"POWER_OFF",at(17)))
        assertNull(cockpitNext(schedule(),"UNKNOWN",at(12)))
    }
    @Test fun stalePlanHasAnAbsoluteReferenceButNoVerifiedCountdown() {
        assertFalse(cockpitNext(schedule().put("state","STALE"),"POWER_OFF",at(12))!!.verified)
        assertFalse(cockpitNext(schedule(),"POWER_ON",at(13))!!.verified)
        assertNull(cockpitNext(schedule().put("days",JSONArray()),"POWER_ON",at(12)))
    }
    @Test fun adjacentWindowsMergeAndTomorrowRequiresKnownInterveningDay() {
        val s=schedule().put("slots",JSONArray().put(slot(11,13)).put(slot(13,16)))
        assertEquals(at(16),cockpitNext(s,"POWER_OFF",at(12))!!.at)
        s.put("slots",JSONArray().put(slot(33,35)))
        assertNull(cockpitNext(s,"POWER_ON",at(12)))
        s.getJSONArray("days").put(JSONObject().put("date_local","2026-11-04").put("status","ScheduleApplies"))
        assertEquals(at(33),cockpitNext(s,"POWER_ON",at(12))!!.at)
    }
    @Test fun unknownSensorIncludesFutureObservationAndExpiredReading() {
        val device=JSONObject().put("effective_state","POWER_ON").put("last_observed_at",Instant.ofEpochMilli(at(13)).toString())
        assertEquals("UNKNOWN",effectiveState(device,at(12)))
        assertEquals("UNKNOWN",effectiveState(device,at(14)))
        assertEquals("POWER_ON",effectiveState(device,at(13)))
    }
    @Test fun tracksShareCoordinatesAndFillUnknownSeparatelyFromPlanOn() {
        val day=JSONObject().put("start",Instant.ofEpochMilli(start).toString()).put("end",Instant.ofEpochMilli(at(24)).toString()).put("day_status","ScheduleApplies")
        val plan=chartIntervals(day,listOf(slot(11,15)),true)
        assertEquals(listOf("POWER_ON","POWER_OFF","POWER_ON"),plan.map {it.state})
        assertEquals(.5f,chartFraction(at(12),start,at(24)),.00001f)
        assertEquals(listOf("UNKNOWN"),chartIntervals(day,emptyList(),false).map {it.state})
        assertEquals(listOf("UNKNOWN"),chartIntervals(day.put("day_status","WaitingForSchedule"),emptyList(),true).map {it.state})
    }
    @Test fun labelsNeverOverlapOrLeaveTrackAndNarrowSegmentsRemainUnlabelled() {
        val intervals=listOf(0 to 105,105 to 120,120 to 660,660 to 1230,1230 to 1440).map {(a,b)->ChartInterval(start+a*60000L,start+b*60000L,"POWER_OFF",JSONObject())}
        for(width in listOf(240f,320f,720f))for(scale in listOf(1f,1.6f,2f)) {
            val labels=placeChartLabels(intervals,start,at(24),width,at(12),{it.length*5f*scale},date)
            assertTrue(labels.all {it.x>=0&&it.x+it.width<=width})
            labels.zipWithNext().forEach {(a,b)->assertTrue(a.x+a.width+7<=b.x)}
            assertTrue(labels.none {it.text=="01:45–02:00"})
        }
    }
    @Test fun dstAxesKeepRealUtcPositionsAndMidnightIs24() {
        for((d,length) in listOf("2026-03-29" to 23,"2026-10-25" to 25)) {
            val day=LocalDate.parse(d);val a=day.atStartOfDay(Kyiv).toInstant().toEpochMilli();val b=day.plusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()
            assertEquals(length.toLong(),(b-a)/3600000)
            val ticks=timelineTicks(a,b,320f,1f);assertEquals("24:00",ticks.last().label)
            assertTrue(ticks.zipWithNext().all {(x,y)->x.at<y.at})
            for(w in listOf(240f,320f,720f))for(scale in listOf(1f,2f)) {
                val labels=placeAxisLabels(timelineTicks(a,b,w,scale),a,b,w,{it.length*7f*scale})
                assertTrue(labels.all {it.x>=0&&it.x+it.width<=w})
                assertTrue(labels.zipWithNext().all {(x,y)->x.x+x.width+5<=y.x})
            }
            assertEquals("24:00",intervalClock(Instant.ofEpochMilli(b).toString(),d))
        }
    }
    @Test fun currentWideLabelMovesBesideMarkerInsteadOfDisappearing() {
        val p=ChartInterval(start,at(24),"POWER_ON",JSONObject())
        val labels=placeChartLabels(listOf(p),start,at(24),400f,at(12),{90f},date)
        assertEquals(1,labels.size)
        assertTrue(labels.single().x+90<195||labels.single().x>205)
    }
    @Test fun changeImpactDistinguishesPublicationFromAnActualIncrease() {
        val day=JSONObject().put("date_local",date).put("after",JSONObject().put("status","ScheduleApplies").put("slots",JSONArray().put(slot(18,20)))).put("changes",JSONArray().put(JSONObject().put("type","published")))
        var impact=changeImpact(JSONObject().put("days",JSONArray().put(day)),date)
        assertNull(impact.delta);assertEquals("2 год 0 хв без світла",impact.value)
        day.put("comparable",true).put("delta_minutes",120)
        impact=changeImpact(JSONObject().put("days",JSONArray().put(day)),date)
        assertEquals("+2 год 0 хв",impact.value);assertTrue(impact.title.contains("більше"))
    }
}
