package com.example.powerwatchviewer

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

internal data class DashboardDay(
    val date: LocalDate,
    val frame: JSONObject,
    val start: Long,
    val end: Long,
    val now: Long,
    val actual: List<ChartInterval>,
    val planned: List<ChartInterval>,
    val run: StoryPeriod?
) {
    val elapsed = now - start
    val light = actual.filter { it.state == "POWER_ON" }.sumOf { it.end - it.start }
    val outage = actual.filter { it.state == "POWER_OFF" }.sumOf { it.end - it.start }
    val unmeasured = (elapsed - light - outage).coerceAtLeast(0)
    val hasMeasurements = light + outage > 0
}

internal fun dashboardDay(plan: JSONObject, timeline: JSONObject?, device: JSONObject?, time: Long): DashboardDay {
    val date = LocalDate.parse(plan.getString("date_local"))
    val start = date.atStartOfDay(Kyiv).toInstant().toEpochMilli()
    val end = date.plusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()
    val now = time.coerceIn(start, end)
    val measured = timeline?.takeIf {
        it.optString("date_local") == date.toString() &&
            (device?.isNull("device_id") != false || !it.has("device_id") ||
                it.opt("device_id") == device.opt("device_id"))
    }
    val frame = JSONObject((measured ?: plan).toString())
        .put("start", Instant.ofEpochMilli(start).toString())
        .put("end", Instant.ofEpochMilli(end).toString())
    val actual = chartIntervals(frame, measured?.optJSONArray("segments")?.objects().orEmpty(), planned = false)
        .mapNotNull { period ->
            val clippedEnd = minOf(period.end, now)
            if (clippedEnd <= period.start) null else period.copy(end = clippedEnd)
        }
    val planned = homePlanIntervals(plan).mapNotNull { period ->
        val clippedStart = maxOf(period.start, now)
        if (period.end <= clippedStart) null else period.copy(start = clippedStart)
    }
    return DashboardDay(date, frame, start, end, now, actual, planned, currentRun(measured?.let { frame }, device, now))
}

internal fun DashboardDay.active(period: ChartInterval): Boolean =
    run?.let { period.state == it.state && period.end == it.end && period.start >= it.start } == true

internal data class DashboardBalance(
    val dayLength: Long,
    val light: DashboardBalanceHours,
    val outage: DashboardBalanceHours,
    val unmeasured: Long
)

internal data class DashboardBalanceHours(val measured: Long?, val remaining: Long?) {
    fun total(elapsed: Long): Long? =
        remaining?.let { future -> if (elapsed == 0L) future else measured?.plus(future) }
}

internal fun dashboardBalance(day: DashboardDay, planVerified: Boolean, selectedDevice: String): DashboardBalance {
    val reportedDevice = day.frame.optString("device_id")
    val actual = day.actual.takeIf {
        selectedDevice.isEmpty() || reportedDevice.isEmpty() || reportedDevice == selectedDevice
    }.orEmpty()
    val measuredUntil = (timestamp(day.frame.optString("measured_until")) ?: day.now).coerceIn(day.start, day.now)
    fun measured(state: String) = actual.filter { it.state == state }
        .sumOf { (minOf(it.end, measuredUntil) - it.start).coerceAtLeast(0L) }
    val light = measured("POWER_ON")
    val outage = measured("POWER_OFF")
    val observed = light + outage
    val future = day.end - day.now
    val completePlan = future == 0L || planVerified &&
        day.planned.all { it.state == "POWER_ON" || it.state == "POWER_OFF" } &&
        day.planned.sumOf { it.end - it.start } == future
    fun remaining(state: String) = day.planned.filter { it.state == state }
        .sumOf { it.end - it.start }.takeIf { completePlan }
    return DashboardBalance(
        day.end - day.start,
        DashboardBalanceHours(light.takeIf { observed > 0 }, remaining("POWER_ON")),
        DashboardBalanceHours(outage.takeIf { observed > 0 }, remaining("POWER_OFF")),
        (day.elapsed - observed).coerceAtLeast(0L)
    )
}

internal data class DashboardDialTick(val at: Long, val hourMark: Boolean, val labelHour: Int?)

internal fun dashboardDialTicks(start: Long, end: Long): List<DashboardDialTick> =
    generateSequence(start) { it + 10 * 60_000L }.takeWhile { it < end }.map { at ->
        val local = Instant.ofEpochMilli(at).atZone(Kyiv)
        val hourMark = local.minute == 0
        DashboardDialTick(at, hourMark, local.hour.takeIf { hourMark && it % 6 == 0 })
    }.toList()

internal fun dashboardDuration(milliseconds: Long): String {
    val total = milliseconds / 60_000
    return when {
        milliseconds in 1 until 60_000 -> "Менше хвилини"
        total % 60 == 0L && total >= 60 -> "${total / 60} год"
        else -> minutes(total.toDouble())
    }
}
