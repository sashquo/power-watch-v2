package com.example.powerwatchviewer

import org.json.JSONObject
import java.time.Instant

internal data class RadiusReading(
    val state: String,
    val observed: Instant,
    val since: Instant?,
    private val ttlSeconds: Long
) {
    fun isCurrent(now: Instant) = ttlSeconds > 0 && observed <= now && observed >= now.minusSeconds(ttlSeconds)

    fun fields(): Map<String, String> = buildMap {
        put("effective_state", state)
        put("last_observed_at", observed.toString())
        if (since != null) put(startKey(state), since.toString())
    }

    // Renew unchanged readings at a third of the source lifetime when a new observation arrives.
    fun shouldSend(lastState: String?, lastObserved: Instant?, lastStart: Instant?): Boolean =
        lastObserved == null || (observed > lastObserved &&
            (state != lastState || since != lastStart || observed >= lastObserved.plusSeconds(ttlSeconds / 3)))

    companion object {
        private fun startKey(state: String) =
            if (state == "POWER_ON") "last_confirmed_restoration_at" else "last_transition_at"

        fun read(status: JSONObject, now: Instant): RadiusReading? {
            if (status.opt("api_version") != 1) return null
            val d = primaryGridDevice(status) ?: return null
            val state = effectiveState(d, now.toEpochMilli())
            if (state != "POWER_ON" && state != "POWER_OFF") return null
            val observed = runCatching { Instant.parse(d.getString("last_observed_at")) }.getOrNull() ?: return null
            val since = runCatching { Instant.parse(d.getString("current_state_since")) }.getOrNull()
                ?.takeIf { it > Instant.EPOCH && it <= observed }
            return RadiusReading(state, observed, since, gridReadingTtlSeconds(d)).takeIf { it.isCurrent(now) }
        }
    }
}

/** Only send allowlisted fields. The schedule and the reading age independently. */
internal class RadiusUpdate private constructor(
    val group: String, val schedule: RadiusPlan?, val reading: RadiusReading?
) {
    val payload: Map<String, Any> get() = buildMap {
        put("radius", 1)
        put("group", group)
        if (schedule != null) putAll(schedule.payload)
        if (reading != null) {
            put("api_version", 1)
            put("devices", listOf(reading.fields()))
        }
    }

    val description: String get() = when {
        reading == null -> "лише графік"
        schedule == null -> "лише стан світла"
        else -> "стан світла й графік"
    }

    fun current(now: Instant): RadiusUpdate? = create(group, schedule?.takeIf { it.isCurrent(now) },
        reading?.takeIf { it.isCurrent(now) })

    // A newer schedule cannot make an older reading safe to resend, or vice versa.
    fun ordered(lastObserved: Instant?, lastFetched: Instant?, lastState: String?): RadiusUpdate? =
        create(group, schedule?.takeIf { lastFetched == null || it.fetchedAt >= lastFetched },
            reading?.takeIf { lastObserved == null || it.observed > lastObserved ||
                (it.observed == lastObserved && it.state == lastState) })

    fun readingOnly(): RadiusUpdate? = create(group, null, reading)

    companion object {
        private fun create(group: String, schedule: RadiusPlan?, reading: RadiusReading?) =
            if (schedule == null && reading == null) null else RadiusUpdate(group, schedule, reading)

        fun encode(plan: JSONObject?, status: JSONObject, selection: String, now: Instant): RadiusUpdate? {
            val group = status.opt("sensor_schedule_group") as? String ?: return null
            if (!group.matches(RadiusPlan.groupPattern) || (selection != "default" && selection != group)) return null
            val meta = status.optJSONObject("schedule")
            if (meta != null && !meta.isNull("group") && meta.opt("group") != group) return null
            val schedule = plan?.let { runCatching { RadiusPlan.encode(it, status, selection, now) }.getOrNull() }
            return create(group, schedule, RadiusReading.read(status, now))
        }
    }
}
