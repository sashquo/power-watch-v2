package com.example.powerwatchviewer

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import android.os.SystemClock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

private const val MAX_AGE_S = 150
private const val REFRESH_MS = 60_000L
private const val COOLDOWN_MS = 5_000L
private const val PEAK_WINDOW_MINUTES = 30L

private fun emptyStudioEnergy() = JSONObject()
    .put("fresh", false).put("current", JSONObject.NULL)
    .put("peakInputW", JSONObject.NULL).put("peakOutputW", JSONObject.NULL)
    .put("as_of", JSONObject.NULL).put("fresh_for_s", 0).put("items", JSONArray())

private fun JSONObject.timestamp(field: String): Instant? {
    val iso = opt(field) as? String ?: return null
    return runCatching { Instant.parse(iso) }.getOrNull()
}

private fun JSONObject.number(field: String, max: Double, min: Double = 0.0): Double? =
    (opt(field) as? Number)?.toDouble()?.takeIf { it in min..max }

private fun JSONObject.whole(field: String, max: Int): Int? =
    number(field, max.toDouble())?.takeIf { it % 1.0 == 0.0 }?.toInt()

// Only these fields may cross the native/HTML boundary. A partial USB read
// never inherits the missing channel's values from an older sample.
private fun JSONObject.projectSample(at: Instant): JSONObject {
    val online = opt("online") == true
    val hid = online && opt("hid_ok") == true
    val cdc = online && opt("cdc_ok") == true
    val direction = if (hid) whole("battery_direction", 2) else null
    return JSONObject().apply {
        put("observed_at", at.toString())
        put("online", hid || cdc)
        put("hid_ok", hid)
        put("cdc_ok", cdc)
        put("ac_present", (this@projectSample.opt("ac_present") as? Boolean)?.takeIf { hid } ?: JSONObject.NULL)
        put("battery_soc_pct", this@projectSample.number("battery_soc_pct", 100.0)?.takeIf { hid } ?: JSONObject.NULL)
        put("battery_direction", direction ?: JSONObject.NULL)
        put("discharge_remaining_min", this@projectSample.whole("discharge_remaining_min", 10_080)
            ?.takeIf { direction == 1 } ?: JSONObject.NULL)
        put("charge_remaining_min", this@projectSample.whole("charge_remaining_min", 10_080)
            ?.takeIf { direction == 2 } ?: JSONObject.NULL)
        fun metric(key: String, max: Double, min: Double = 0.0) {
            put(key, this@projectSample.number(key, max, min)?.takeIf { cdc } ?: JSONObject.NULL)
        }
        metric("input_total_w", 100_000.0)
        metric("output_total_w", 100_000.0)
        metric("battery_temperature_c", 120.0, -50.0)
        metric("ac_input_voltage_v", 500.0)
        metric("ac_input_frequency_hz", 100.0)
    }
}

internal fun projectStudioEnergy(response: JSONObject, now: Instant): JSONObject {
    if (response.whole("api_version", 1) != 1 || response.opt("provider") != "relay" ||
        response.opt("mode") != "shadow" || response.opt("device_id") != "delta-3-max-plus"
    ) return emptyStudioEnergy()
    val asOf = response.timestamp("as_of") ?: return emptyStudioEnergy()
    val rows = response.optJSONArray("items") ?: return emptyStudioEnergy()
    val ttl = response.whole("fresh_for_s", MAX_AGE_S) ?: return emptyStudioEnergy()
    if (ttl == 0 || rows.length() > 61) return emptyStudioEnergy()
    val history = JSONArray()
    var last: Instant? = null
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: return emptyStudioEnergy()
        val at = row.timestamp("observed_at") ?: return emptyStudioEnergy()
        // Reject a malformed tail instead of treating a previous reading as current.
        if (at > asOf || at > now || (last != null && at <= last)) return emptyStudioEnergy()
        last = at
        if (at >= now.minusSeconds(3600)) history.put(row.projectSample(at))
    }
    val latest = history.optJSONObject(history.length() - 1)
    val fresh = response.opt("fresh") == true && latest?.opt("online") == true &&
        last != null && last >= now.minusSeconds(ttl.toLong()) && last >= asOf.minusSeconds(ttl.toLong())
    return JSONObject()
        .put("fresh", fresh).put("current", if (fresh) latest else JSONObject.NULL)
        .put("as_of", asOf.toString()).put("fresh_for_s", ttl).put("items", history)
}

// Only the history endpoint provides a minute series. The live endpoint never
// rewrites the past, and it may temporarily lag a newer minute reading.
internal fun combineStudioEnergy(history: JSONObject, fast: JSONObject, ac: JSONObject?, now: Instant): JSONObject {
    // Do not resurrect an older healthy minute after a newer HID failure,
    // disconnect or expired rapid reading. Wait for the next actual sample.
    val latest = listOf(history, fast).mapNotNull { data ->
        val samples=data.optJSONArray("items") ?: return@mapNotNull null
        samples.optJSONObject(samples.length()-1)?.timestamp("observed_at")?.let { it to data }
    }.maxByOrNull { it.first }?.takeIf { (at,data) ->
        data.optBoolean("fresh") && at<=now && at.plusSeconds(data.optLong("fresh_for_s"))>=now
    }?.second
    val items = history.optJSONArray("items") ?: JSONArray()
    val current = latest?.optJSONObject("current")
    return JSONObject().put("current", current ?: JSONObject.NULL)
        .put("observed",items.length()>0 || (fast.optJSONArray("items")?.length() ?: 0)>0)
        .put("fresh", current != null).put("rapid", latest === fast)
        .put("fresh_for_s", latest?.optInt("fresh_for_s") ?: 0)
        .put("as_of", latest?.opt("as_of") ?: JSONObject.NULL)
        .put("items", items)
        .put("acDay", ac?.takeIf { it.optString("date") == now.atZone(Kyiv).toLocalDate().toString() } ?: JSONObject.NULL)
}

// Read the AC observation intervals independently of the Android Sensor. Keep
// gaps and the civil clock's repeated hour. Neither series can fill the other.
internal fun projectAcDay(doc: JSONObject, now: Instant): JSONObject? {
    val date = now.atZone(Kyiv).toLocalDate()
    val first = date.atStartOfDay(Kyiv).toInstant()
    val asOf = doc.timestamp("as_of") ?: return null
    val until = minOf(asOf, now)
    if (doc.whole("api_version",1)!=1 || doc.optString("date_local")!=date.toString() ||
        doc.timestamp("from") != first || until < first) return null
    val periods = doc.optJSONArray("periods") ?: return null
    if (periods.length()>1500) return null
    val start = first.toEpochMilli()
    val end = date.plusDays(1).atStartOfDay(Kyiv).toInstant().toEpochMilli()
    var prior = start
    val ranges = ArrayList<ChartInterval>()
    var on = 0L
    var off = 0L
    for (i in 0 until periods.length()) {
        val row = periods.optJSONArray(i) ?: return null
        val a = row.opt(0) as? Int ?: return null
        val b = row.opt(1) as? Int ?: return null
        val present = row.opt(2) as? Boolean ?: return null
        if (a !in 0..1499 || b !in (a+1)..1500) return null
        val from = start+a*60000L
        val to = minOf(start+b*60000L, until.toEpochMilli())
        if (from<prior || start+b*60000L>end || from>to) return null
        if (from==to) continue
        if (present) on+=to-from else off+=to-from
        ranges.add(ChartInterval(from,to,if(present) "POWER_ON" else "POWER_OFF",JSONObject()))
        prior=to
    }
    return JSONObject().put("date",date.toString()).put("rows",gridHistory(ranges))
        .put("on",on/60000).put("off",off/60000)
        .put("arcs",civilArcs(date,until.toEpochMilli(),ranges))
}

// Allow the minute upload to reach D1 before reading the history. Live watts
// use their own clock. Do not turn a missing/partial sample into a zero.
internal fun studioRefreshDelay(packet: JSONObject?): Long {
    val time = packet?.timestamp("as_of") ?: return 15_000L
    val elapsed = Math.floorMod(time.toEpochMilli(), REFRESH_MS)
    val items = packet.optJSONArray("items")
    val last = items?.optJSONObject(items.length() - 1)?.timestamp("observed_at")
    // A request at startup or a slow upload can still race the new minute.
    // Recheck once during the first few seconds, only for an adjacent minute.
    if (elapsed < COOLDOWN_MS && last != null &&
        Math.floorDiv(time.epochSecond, 60L) - Math.floorDiv(last.epochSecond, 60L) == 1L) {
        return COOLDOWN_MS
    }
    return (REFRESH_MS - elapsed + 3_000L).coerceAtLeast(COOLDOWN_MS)
}

/** In-memory only. Each successful response replaces its own channel. */
internal class StudioReadings {
    private val empty = emptyStudioEnergy()
    private var history = empty
    private var fast = empty
    private var ac: JSONObject? = null
    private var last = empty
    private var offsetMs: Long? = null
    private class Peaks(var inputW: Double? = null, var outputW: Double? = null)
    private val peaks = sortedMapOf<Long, Peaks>()

    fun clear(): JSONObject {
        history = empty
        fast = empty
        ac = null
        last = empty
        offsetMs = null
        peaks.clear()
        return empty
    }

    // Keep both endpoints of the chart's half hour, at most 31 UTC minutes.
    // A later live reading may replace the chart point but not a measured high.
    private fun recordPeak(projected: JSONObject) {
        val current = projected.optJSONObject("current") ?: return
        val minute = Math.floorDiv(current.timestamp("observed_at")?.epochSecond ?: return, 60L)
        val peak = peaks.getOrPut(minute) { Peaks() }
        (current.opt("input_total_w") as? Number)?.toDouble()?.let { peak.inputW = maxOf(peak.inputW ?: it, it) }
        (current.opt("output_total_w") as? Number)?.toDouble()?.let { peak.outputW = maxOf(peak.outputW ?: it, it) }
        peaks.headMap(peaks.lastKey() - PEAK_WINDOW_MINUTES).clear()
    }

    // Use the response clock only for small handset clock differences. Never
    // extend a lease on repeated reads or let a late response move time back.
    fun accept(path: String, packet: JSONObject, received: Instant, roundTripMs: Long = 0L) {
        if (path == "/ac") {
            projectAcDay(packet, received.plusMillis(offsetMs ?: 0L))?.let { ac = it }
            return
        }
        val server = packet.timestamp("as_of") ?: return
        val rapid = path == "/live"
        val previous = if (rapid) fast else history
        val previousServer = previous.timestamp("as_of")
        if (previousServer?.isAfter(server) == true) return
        val delta = server.toEpochMilli() + roundTripMs / 2 - received.toEpochMilli()
        val correction = offsetMs ?: delta.takeIf {
            server != previousServer && roundTripMs in 0..1_000 && it in -3_000..3_000
        }
        val next = projectStudioEnergy(packet, received.plusMillis(correction ?: 0L))
        if (next.isNull("as_of")) return
        if (rapid && (next.getInt("fresh_for_s") > 5 || next.getJSONArray("items").length() > 1)) return
        offsetMs = correction
        recordPeak(next)
        if (!rapid) {
            history = next
        } else if (next.getJSONArray("items").length() != 0) {
            fast = next
        } else if (fast.optBoolean("fresh")) {
            // A live slot can be empty on initial connection. After a live
            // sample, preserve its timestamp as a barrier to older minutes.
            fast = next.put("items", fast.getJSONArray("items"))
        }
    }

    fun snapshot(wall: Instant): JSONObject {
        if (history === empty && fast === empty && ac == null) return empty
        val now = wall.plusMillis(offsetMs ?: 0L)
        val next = combineStudioEnergy(history, fast, ac, now)
            .put("clockOffsetMs", offsetMs ?: 0L)
        val visible = next.optJSONObject("current")?.timestamp("observed_at")?.let {
            val end = Math.floorDiv(it.epochSecond, 60L)
            peaks.subMap(end - PEAK_WINDOW_MINUTES, end + 1).values
        }.orEmpty()
        next.put("peakInputW", visible.mapNotNull { it.inputW }.maxOrNull() ?: JSONObject.NULL)
            .put("peakOutputW", visible.mapNotNull { it.outputW }.maxOrNull() ?: JSONObject.NULL)
        if (last.opt("current") !== next.opt("current") || last.opt("items") !== next.opt("items") ||
            last.opt("observed") != next.opt("observed") || last.opt("acDay") !== next.opt("acDay") ||
            last.opt("clockOffsetMs") != next.opt("clockOffsetMs") ||
            last.opt("peakInputW") != next.opt("peakInputW") || last.opt("peakOutputW") != next.opt("peakOutputW") ||
            last.optBoolean("rapid") != next.optBoolean("rapid")) last = next
        return last
    }
}

private suspend fun Repository.studioRequest(origin: String, suffix: String): JSONObject = withContext(Dispatchers.IO) {
    val token = vault.get("session")
    if (token.isBlank() || server != origin) throw ApiException(401)
    val response = request("/v1/ecoflow/studio"+suffix, origin = origin, token = token,
        timeoutMillis = if (suffix=="/live") 3000 else 6000, cacheResponse = false)
    if (server != origin || vault.get("session") != token) throw ApiException(401)
    response
}

/** No background polls, persistent telemetry cache or dependency on the sensor sync outcome. */
@Composable
internal fun rememberStudioEnergy(
    repository: Repository?,
    state: ViewerState,
    refreshKey: Long = 0L
): JSONObject {
    val empty = remember { emptyStudioEnergy() }
    if (repository == null || !state.connected || !validServer(state.server)) return empty
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current.applicationContext
    // Re-pairing against the same origin must clear the previous grant immediately.
    var generation by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val prefs = context.getSharedPreferences("secure", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "session") generation++
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val origin = state.server
    val readings = remember(repository, origin, generation) { StudioReadings() }
    return studioFeed(readings, lifecycle, state.sessionExpires, refreshKey,
        authorized = { repository.connected && repository.server == origin },
        request = { repository.studioRequest(origin, it) })
}

@Composable
internal fun studioFeed(
    readings: StudioReadings,
    lifecycle: Lifecycle,
    expiresAt: String?,
    refreshKey: Long,
    authorized: () -> Boolean,
    request: suspend (String) -> JSONObject
): JSONObject {
    val requested by rememberUpdatedState(refreshKey)
    // Preferences can arrive after the first reading. Updating the deadline
    // must not tear down the active feed or clear the chart.
    val expiry by rememberUpdatedState(remember(expiresAt) {
        expiresAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
    })
    val result = remember(readings) { mutableStateOf(readings.snapshot(Instant.now())) }
    LaunchedEffect(readings, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var rejected = false
            fun publish() {
                val now = Instant.now()
                if (rejected || expiry?.let { now >= it } == true || !authorized()) {
                    rejected = true
                    result.value = readings.clear()
                } else {
                    result.value = readings.snapshot(now)
                }
            }
            suspend fun fetch(path: String): JSONObject? {
                try {
                    val sent = SystemClock.elapsedRealtime()
                    val packet = request(path)
                    if (!rejected) readings.accept(path, packet, Instant.now(), SystemClock.elapsedRealtime() - sent)
                    return packet
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiException) {
                    if (e.status == 401 || e.status == 403 || (path.isEmpty() && e.status == 404)) {
                        rejected = true
                    }
                } catch (_: Exception) {
                    // Keep each channel until its own expiry during a transport error.
                } finally {
                    publish()
                }
                return null
            }

            // Revalidate retained readings before resuming network requests.
            publish()
            launch {
                while (isActive && !rejected) {
                    val start = SystemClock.elapsedRealtime()
                    val packet = fetch("/live")
                    val interval = when {
                        packet == null -> 5000L
                        packet.optBoolean("fresh") -> 1000L
                        else -> 2000L
                    }
                    delay((interval - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(100L))
                }
            }
            for (path in listOf("", "/ac")) launch {
                while (isActive && !rejected) {
                    val startedWith = requested
                    val packet = fetch(path)
                    val cadence = studioRefreshDelay(packet)
                    delay(COOLDOWN_MS)
                    withTimeoutOrNull(cadence - COOLDOWN_MS) {
                        snapshotFlow { requested }.first { it != startedWith }
                    }
                }
            }
            while (isActive && !rejected) {
                delay(500L)
                publish()
            }
        }
    }
    return result.value
}
