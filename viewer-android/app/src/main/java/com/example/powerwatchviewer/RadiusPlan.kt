package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate

internal data class RadiusPlan(
    val payload: Map<String, Any>,
    val fetchedAt: Instant,
    private val date: LocalDate,
    val revision: String
) {
    fun isCurrent(now: Instant): Boolean =
        date == now.atZone(Kyiv).toLocalDate() && isFresh(fetchedAt, now)

    companion object {
        private const val TIMEZONE = "Europe/Kyiv"
        private const val OUTAGE = "ScheduleApplies"
        internal val groupPattern = Regex("[0-9]{1,4}(\\.[0-9]{1,3})?")
        private val scheduleStates = mapOf(
            OUTAGE to "ACTIVE",
            "NoOutages" to "NoOutages",
            "WaitingForSchedule" to "TENTATIVE",
            "EmergencyShutdowns" to "SUSPENDED"
        )

        /** Keep the schedule readable by Radius 8.9. */
        fun encode(plan: JSONObject, status: JSONObject, selection: String, now: Instant): RadiusPlan {
            val group = plan.getString("group")
            val statusSchedule = status.getJSONObject("schedule")
            require(group.matches(groupPattern) && group == statusSchedule.getString("group"))
            require(group == status.getString("sensor_schedule_group"))
            require(selection == "default" || selection == group)
            require(plan.getString("timezone") == TIMEZONE && planIsFresh(plan, now.toEpochMilli()))
            val fetchedAt = Instant.parse(plan.getString("fetched_at"))
            require(isFresh(fetchedAt, now) && statusSchedule.getBoolean("fresh"))
            require(fetchedAt == Instant.parse(statusSchedule.getString("last_fetched_at")))

            val today = now.atZone(Kyiv).toLocalDate()
            val tomorrow = today.plusDays(1)
            val days = sortedMapOf<LocalDate, String>()
            for (row in plan.getJSONArray("days").objects()) {
                val date = LocalDate.parse(row.getString("date_local"))
                if (date !in today..tomorrow) continue
                val kind = row.getString("status")
                require(kind in scheduleStates && days.put(date, kind) == null)
            }
            val todayStatus = days[today]
            require(todayStatus != null && statusSchedule.getString("state") == scheduleStates[todayStatus])

            val slots = mutableListOf<RadiusSlot>()
            val datesWithSlots = mutableSetOf<LocalDate>()
            val relevantSlots = plan.getJSONArray("slots").objects().mapNotNull { row ->
                val date = LocalDate.parse(row.getString("date_local"))
                if (date !in today..tomorrow) return@mapNotNull null
                require(days[date] == OUTAGE && row.getString("status") == OUTAGE)
                val start = Instant.parse(row.getString("start_utc"))
                val end = Instant.parse(row.getString("end_utc"))
                require(start < end && start.atZone(Kyiv).toLocalDate() == date)
                require(end <= date.plusDays(1).atStartOfDay(Kyiv).toInstant())
                RadiusSlot(date, start, end)
            }.sortedBy { it.start }
            for (slot in relevantSlots) {
                val previous = slots.lastOrNull()
                require(previous == null || previous.end <= slot.start)
                if (previous != null && previous.date == slot.date && previous.end == slot.start) {
                    slots[slots.lastIndex] = previous.copy(end = slot.end)
                } else {
                    slots.add(slot)
                }
                datesWithSlots.add(slot.date)
            }
            require(slots.size <= 96 && days.filterValues { it == OUTAGE }.keys == datesWithSlots)

            val payload = mapOf(
                "radius" to 1,
                "group" to group,
                "state" to "FRESH",
                "timezone" to TIMEZONE,
                "fetched_at" to fetchedAt.toString(),
                "days" to days.map { (date, kind) -> mapOf("date_local" to date.toString(), "status" to kind) },
                "slots" to slots.map { slot ->
                    mapOf(
                        "date_local" to slot.date.toString(),
                        "status" to OUTAGE,
                        "start_utc" to slot.start.toString(),
                        "end_utc" to slot.end.toString()
                    )
                }
            )
            val contents = JSONArray().put(group)
            days.forEach { (date, kind) -> contents.put(JSONArray().put(date.toString()).put(kind)) }
            slots.forEach { slot -> contents.put(JSONArray().put(slot.start.toString()).put(slot.end.toString())) }
            val revision = MessageDigest.getInstance("SHA-256")
                .digest(contents.toString().toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            return RadiusPlan(payload, fetchedAt, today, revision)
        }

        private fun isFresh(fetchedAt: Instant, now: Instant): Boolean =
            fetchedAt <= now && fetchedAt > now.minusSeconds(30 * 60)
    }
}

private data class RadiusSlot(val date: LocalDate, val start: Instant, val end: Instant)

internal fun shouldSendRadiusPlan(
    plan: RadiusPlan,
    lastRevision: String?,
    lastFetchedAt: Instant?,
    lastSentAt: Instant?,
    now: Instant,
    manual: Boolean
): Boolean =
    lastFetchedAt == null || (plan.fetchedAt >= lastFetchedAt &&
        (manual || lastRevision != plan.revision || lastSentAt == null ||
            (plan.fetchedAt > lastFetchedAt && now >= lastSentAt.plusSeconds(15 * 60))))
