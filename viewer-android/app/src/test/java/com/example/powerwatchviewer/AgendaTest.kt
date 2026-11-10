package com.example.powerwatchviewer
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
class AgendaTest {
    private fun span(a: Long,b: Long,state: String)=ChartInterval(a,b,state,JSONObject())
    @Test fun unionBoundariesPreservePlanFactAndShortIntervals() {
        val left=listOf(span(0,900,"POWER_ON"),span(900,1800,"POWER_OFF"),span(1800,86400,"POWER_ON"))
        val right=listOf(span(0,1200,"POWER_ON"),span(1200,1500,"UNKNOWN"),span(1500,86400,"POWER_OFF"))
        val rows=agendaPeriods(left,right)
        assertEquals(listOf(0L,900L,1200L,1500L,1800L),rows.map {it.start})
        assertEquals(86400L,rows.sumOf {it.end-it.start})
        assertEquals("POWER_OFF",rows[1].left.state);assertEquals("POWER_ON",rows[1].right.state)
        assertEquals("UNKNOWN",rows[2].right.state)
    }
    @Test fun fullDayAndUnknownDaysDoNotCreateFalsePower() {
        for(hours in listOf(23L,24L,25L)) {
            val rows=agendaPeriods(listOf(span(0,hours*3600,"POWER_OFF")),listOf(span(0,hours*3600,"UNKNOWN")))
            assertEquals(1,rows.size);assertEquals(hours*3600,rows.single().end)
            assertEquals("UNKNOWN",rows.single().right.state)
        }
    }
}
