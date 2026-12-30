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
}
