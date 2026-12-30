package com.example.powerwatchviewer

import org.json.JSONObject
import java.time.LocalDate

/** Evidence for the first grid row only. The daily timeline and AC buckets stay clipped. */
data class GridStart(val date: LocalDate, val state: String, val since: Long)

private fun LocalDate.midnight() = atStartOfDay(Kyiv).toInstant().toEpochMilli()

private fun JSONObject.isGridDay(day: LocalDate) =
    optString("device_id") == "ecoflow-usb" && optString("date_local") == day.toString() &&
        timestamp(optString("start")) == day.midnight() &&
        timestamp(optString("end")) == day.plusDays(1).midnight()

internal fun JSONObject.completedGridDay(day: LocalDate) =
    isGridDay(day) && timestamp(optString("measured_until")) == day.plusDays(1).midnight()

private fun JSONObject.knownGridState() = optString("state").takeIf {
    it in listOf("POWER_ON", "POWER_OFF") && optString("confidence") == "inferred"
}

// The Worker coalesces adjacent observations, splits at civil midnight and
// reports a transition only with an unambiguous opposite predecessor.
internal suspend fun overnightGridStart(
    date: LocalDate, today: JSONObject?, readDay: suspend (LocalDate) -> JSONObject?
): GridStart? {
    if (today == null || !today.isGridDay(date)) return null
    val first = today.optJSONArray("segments")?.optJSONObject(0) ?: return null
    val state = first.knownGridState() ?: return null
    val midnight = date.midnight()
    if (timestamp(first.optString("start")) != midnight ||
        (timestamp(first.optString("end")) ?: 0) <= midnight ||
        (timestamp(today.optString("measured_until")) ?: 0) <= midnight) return null
    var end = midnight
    for (offset in 1L..31L) {
        val day = date.minusDays(offset)
        val frame = readDay(day)?.takeIf { it.completedGridDay(day) } ?: return null
        val rows = frame.optJSONArray("segments") ?: return null
        val tail = rows.optJSONObject(rows.length() - 1) ?: return null
        val start = timestamp(tail.optString("start")) ?: return null
        if (start !in day.midnight() until end || timestamp(tail.optString("end")) != end) return null
        val previous = tail.knownGridState() ?: return null
        // Opposite observations at an earlier midnight prove that exact edge.
        if (previous != state) return GridStart(date, state, end)
        if (start != day.midnight()) {
            val edge = if (state == "POWER_ON") "on_at" else "off_at"
            val episodes = frame.optJSONObject("comparison")?.optJSONArray("episodes") ?: return null
            val confirmed = (0 until episodes.length()).any {
                timestamp(episodes.optJSONObject(it)?.optString(edge)) == start
            }
            return if (confirmed) GridStart(date, state, start) else null
        }
        if (rows.length() != 1) return null
        end = start
    }
    return null
}

// An active run may already have an authoritative timestamp before yesterday's
// history loads. Do not use a heartbeat or the last unverified transition.
internal fun ViewerState.gridStartFor(date: LocalDate, now: Long): GridStart? {
    if (deviceId != "ecoflow-usb" || status?.optString("primary_device_id") != deviceId) return null
    val history = overnightGrid?.takeIf { it.date == date }
    val device = primaryGridDevice(status) ?: return history
    val since = timestamp(device.optString("current_state_since")) ?: return history
    val current = effectiveState(device, now)
    if (current == "UNKNOWN" || since !in 1L..date.midnight() ||
        (timestamp(device.optString("last_observed_at")) ?: 0L) < date.midnight()) return history
    val first = timeline?.takeIf { it.isGridDay(date) }?.optJSONArray("segments")?.optJSONObject(0)
    if (first != null && first.knownGridState() != current) return history
    return GridStart(date, current, since)
}
