package com.example.powerwatchviewer
import org.junit.Test
import org.junit.Assert.*
import org.json.JSONObject
import org.json.JSONArray
import java.time.LocalDate

class ExperienceTest {
    private val date="2026-11-03"
    private val start=LocalDate.parse(date).atStartOfDay(Kyiv).toInstant()
    private fun day(d: String,off: Int,observed: Int): JSONObject {
        val a=LocalDate.parse(d).atStartOfDay(Kyiv).toInstant();val b=LocalDate.parse(d).plusDays(1).atStartOfDay(Kyiv).toInstant()
        return JSONObject().put("date_local",d).put("start",a.toString()).put("end",b.toString()).put("actual_outage_minutes",off).put("observed_minutes",observed)
    }
    private fun period(vararg days: JSONObject)=JSONObject().put("days",JSONArray(days.toList()))
    @Test fun trendNeverTreatsMissingCoverageAsImprovement() {
        assertNull(periodTrend(period(day("2026-11-02",0,30)),period(day("2026-10-26",120,1440)),date))
        assertNull(periodTrend(null,period(day("2026-10-26",120,1440)),date))
        val t=periodTrend(period(day("2026-11-01",120,1440),day("2026-11-02",0,30)),period(day("2026-10-26",60,1440)),date)!!
        assertEquals(60.0,t.delta,0.001);assertEquals(1,t.currentDays)
    }
    @Test fun todayAndDstIncompleteDaysCannotBiasAverage() {
        assertNull(periodTrend(period(day(date,0,1440)),period(day("2026-10-26",120,1440)),date))
        assertNull(periodTrend(period(day("2026-10-25",0,1440)),period(day("2026-10-26",120,1440)),date))
        assertNotNull(periodTrend(period(day("2026-10-25",120,1500)),period(day("2026-10-26",120,1440)),date))
    }
    @Test fun fusedStoryNeverLabelsTheFutureAsMeasured() {
        val day=JSONObject().put("date_local",date).put("start",start.toString()).put("end",start.plusSeconds(86400).toString()).put("day_status","ScheduleApplies")
            .put("segments",JSONArray().put(JSONObject().put("start",start.toString()).put("end",start.plusSeconds(3600).toString()).put("state","POWER_OFF")))
            .put("planned",JSONArray().put(JSONObject().put("start_utc",start.plusSeconds(3600).toString()).put("end_utc",start.plusSeconds(7200).toString())))
        val now=start.plusSeconds(5400).toEpochMilli();val story=dayStory(day,now)
        assertTrue(story.filter {!it.planned}.all {it.end<=now});assertTrue(story.filter {it.planned}.all {it.start>=now})
        assertTrue(story.any {!it.planned&&it.state=="UNKNOWN"});assertTrue(story.any {it.planned&&it.state=="POWER_OFF"})
    }
    @Test fun unknownScheduleRemainsUnknownAndCompactDurationsAreExplicit() {
        val d=JSONObject().put("date_local",date).put("start",start.toString()).put("end",start.plusSeconds(86400).toString())
        assertTrue(dayStory(d,start.toEpochMilli()).all {it.planned&&it.state=="UNKNOWN"})
        assertEquals("1:05",shortDuration(65.0));assertEquals("—",shortDuration(null));assertEquals("0хв",shortDuration(0.0))
    }
}
