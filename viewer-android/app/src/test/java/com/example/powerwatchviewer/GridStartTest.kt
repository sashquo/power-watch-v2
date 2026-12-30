package com.example.powerwatchviewer

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class GridStartTest {
    private val date = LocalDate.parse("2026-12-30")
    private val yesterday = date.minusDays(1)
    private fun LocalDate.start() = atStartOfDay(Kyiv).toInstant()
    private val zero = date.start()
    private val device = JSONObject().put("device_id","ecoflow-usb")
    private val viewer = ViewerState(deviceId = "ecoflow-usb", status = JSONObject()
        .put("primary_device_id","ecoflow-usb").put("devices",JSONArray().put(device)))

    private fun segment(a: Instant, b: Instant, state: String) = JSONObject()
        .put("state",state).put("start",a.toString()).put("end",b.toString()).put("confidence","inferred")

    private fun frame(day: LocalDate, state: String, edge: Instant? = null): JSONObject {
        val start = day.start()
        val end = day.plusDays(1).start()
        val rows = JSONArray()
        val episodes = JSONArray()
        if (edge != null) {
            val off = state == "POWER_OFF"
            rows.put(segment(start,edge,if (off) "POWER_ON" else "POWER_OFF"))
            episodes.put(JSONObject().put(if (off) "off_at" else "on_at",edge.toString()).put("complete",false))
        }
        return JSONObject().put("device_id","ecoflow-usb").put("date_local",day.toString())
            .put("start",start.toString()).put("end",end.toString()).put("measured_until",end.toString())
            .put("segments",rows.put(segment(edge ?: start,end,state)))
            .put("comparison",JSONObject().put("episodes",episodes))
    }

    private fun ac(periods: String, minutes: Int) = projectAcDay(JSONObject().put("api_version",1)
        .put("date_local",date.toString()).put("from",zero.toString()).put("periods",JSONArray(periods))
        .put("as_of",zero.plusSeconds(minutes*60L).toString()),zero.plusSeconds(minutes*60L))!!

    @Test fun overnightOutageShowsFullLengthOnlyOnTheOldestRow() {
        val now = zero.plusSeconds(7*3600L).toEpochMilli()
        val today = frame(date,"POWER_ON",zero.plusSeconds(6*3600L))
        val edge = runBlocking {
            overnightGridStart(date,today) { frame(it,"POWER_OFF",zero.minusSeconds(3600)) }
        }
        val source = ac("[[0,360,false],[360,420,true]]",420)
        val original = source.toString()
        val state = viewer.copy(timeline=today)
        val before = studioDay(state,now,true,source)
        val after = studioDay(state.copy(overnightGrid=edge),now,true,source)
        val rows = after.getJSONArray("history").objects()
        assertEquals(listOf("06:00","23:00"),rows.map { it.getString("from") })
        assertEquals(listOf("зараз","06:00"),rows.map { it.getString("to") })
        assertEquals("Вчора",rows.last().getString("fromDay"))
        assertEquals("7 год",rows.last().getString("dur"))
        assertEquals(360,after.getJSONObject("stats").getJSONObject("off").getInt("actual"))
        for (key in listOf("stats","actual","events","plan")) assertEquals(before.get(key).toString(),after.get(key).toString())
        assertEquals(original,source.toString())
        assertEquals("23:00",studioDay(state.copy(overnightGrid=edge),now,true)
            .getJSONArray("history").getJSONObject(1).getString("from"))
    }

    @Test fun ongoingRestorationUsesFreshConfirmedStartWithoutMovingTheLiveEnd() {
        val now = zero.plusSeconds(600)
        device.put("effective_state","POWER_ON").put("last_observed_at",now.toString())
            .put("current_state_since",zero.minusSeconds(4800).toString()).put("fresh_for_s",150)
        val source = ac("[[0,10,true]]",10)
        fun row(s: ViewerState = viewer) = studioDay(s,now.toEpochMilli(),true,source)
            .getJSONArray("history").getJSONObject(0)
        assertEquals("22:40",row().getString("from"))
        assertEquals("зараз",row().getString("to"))
        assertEquals("1 год 30 хв",row().getString("dur"))
        assertEquals("00:00",row(viewer.copy(deviceId="other")).getString("from"))
        device.put("last_observed_at",now.minusSeconds(151).toString())
        assertEquals("00:00",row().getString("from"))
        device.put("last_observed_at",now.toString()).put("current_state_since",zero.toString())
        assertFalse(row().has("fromDay"))
        assertFalse(row().optBoolean("clipped"))
    }

    @Test fun lateFirstReadingAndMismatchedOrUnprovenEdgesNeverExtend() {
        val start = zero.minusSeconds(3600)
        val before = frame(yesterday,"POWER_ON",start)
        val today = frame(date,"POWER_ON")
        fun resolve(prior: JSONObject = before) = runBlocking { overnightGridStart(date,today) { prior } }
        assertEquals(start.toEpochMilli(),resolve()!!.since)
        assertEquals(zero.toEpochMilli(),resolve(frame(yesterday,"POWER_OFF",start))!!.since)
        assertNull(resolve(frame(yesterday,"POWER_ON",start).put("device_id","other")))
        assertNull(resolve(frame(yesterday,"POWER_ON",start).put("measured_until",start.toString())))
        assertNull(resolve(frame(yesterday,"POWER_ON",start).put("comparison",JSONObject())))
        val result = studioDay(viewer.copy(overnightGrid=resolve()),zero.plusSeconds(600).toEpochMilli(),true,
            ac("[[2,10,true]]",10))
        assertEquals("00:02",result.getJSONArray("history").getJSONObject(0).getString("from"))
        before.getJSONArray("segments").getJSONObject(1).put("end",zero.minusSeconds(1).toString())
        assertNull(resolve())
        today.getJSONArray("segments").getJSONObject(0).put("state","UNKNOWN")
        assertNull(runBlocking { overnightGridStart(date,today) { error("no prior lookup for unknown start") } })
    }

    @Test fun aClippedDayIsNotAnObservedMidnightTransition() {
        val now = zero.plusSeconds(3600).toEpochMilli()
        val source = ac("[[0,49,false],[49,60,true]]",60)
        fun rows(edge: GridStart?) = studioDay(viewer.copy(overnightGrid=edge),now,true,source)
            .getJSONArray("history").objects()
        val unknown = rows(null)
        assertFalse(unknown.first().optBoolean("clipped"))
        assertTrue(unknown.last().getBoolean("clipped"))
        assertEquals("00:49",unknown.last().getString("to"))
        assertEquals(49,unknown.last().getInt("min"))
        assertFalse(rows(GridStart(date,"POWER_OFF",zero.toEpochMilli())).last().optBoolean("clipped"))
        assertTrue(rows(GridStart(date,"POWER_ON",zero.minusSeconds(60).toEpochMilli())).last().optBoolean("clipped"))
        assertFalse(source.getJSONArray("rows").getJSONObject(0).has("clipped"))
    }

    @Test fun gapsKeepTheirAbsolutePositionAndDoNotCountAsPower() {
        val edge = GridStart(date,"POWER_ON",zero.minusSeconds(3600).toEpochMilli())
        val result = studioDay(viewer.copy(overnightGrid=edge),zero.plusSeconds(3600).toEpochMilli(),
            true,ac("[[0,30,true],[42,60,true]]",60))
        val row = result.getJSONArray("history").getJSONObject(0)
        assertEquals(108,row.getInt("min"))
        assertEquals("12 хв",row.getString("gapDuration"))
        val gap = row.getJSONArray("gaps").getJSONArray(0)
        assertEquals(0.75,gap.getDouble(0),0.00001)
        assertEquals(0.10,gap.getDouble(1),0.00001)
        assertEquals(48,result.getJSONObject("stats").getJSONObject("on").getInt("actual"))
    }

    @Test fun multipleKyivDaysUseRealElapsedTimeAcrossTheClockChange() {
        for ((day,hours) in listOf("2026-03-30" to 23, "2026-10-26" to 25)) {
            val current = LocalDate.parse(day)
            val start = current.minusDays(1).start().minusSeconds(3600)
            val edge = runBlocking {
                overnightGridStart(current,frame(current,"POWER_OFF")) {
                    frame(it,"POWER_OFF",if (it == current.minusDays(2)) start else null)
                }
            }
            assertEquals((hours+1)*3600000L,current.start().toEpochMilli()-edge!!.since)
        }
    }
}
