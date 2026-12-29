package com.example.powerwatchviewer

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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

private fun emptyStudioEnergy() = JSONObject()
    .put("fresh", false).put("current", JSONObject.NULL)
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

private suspend fun Repository.studioSnapshot(origin: String): JSONObject = withContext(Dispatchers.IO) {
    val token = vault.get("session")
    if (token.isBlank() || server != origin) return@withContext emptyStudioEnergy()
    val response = request("/v1/ecoflow/studio", origin = origin, token = token,
        timeoutMillis = 6_000, cacheResponse = false)
    if (server != origin || vault.get("session") != token) return@withContext emptyStudioEnergy()
    projectStudioEnergy(response, Instant.now())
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
    var generation by remember { mutableStateOf(0) }
    DisposableEffect(context) {
        val prefs = context.getSharedPreferences("secure", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "session") generation++
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val origin = state.server
    val requested by rememberUpdatedState(refreshKey)
    val result = remember(repository, origin, generation, lifecycle) { mutableStateOf(empty) }
    LaunchedEffect(result) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                while (isActive) {
                    val startedWith = requested
                    result.value = try {
                        withTimeoutOrNull(12_000) { repository.studioSnapshot(origin) } ?: empty
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Includes 401/403/404 while the optional feed is disabled.
                        empty
                    }
                    // Coalesce pulls, including ones made while a request was in flight.
                    delay(COOLDOWN_MS)
                    withTimeoutOrNull(REFRESH_MS - COOLDOWN_MS) {
                        snapshotFlow { requested }.first { it != startedWith }
                    }
                }
            } finally {
                result.value = empty
            }
        }
    }
    val snapshot = result.value
    // Expiry also runs while the next HTTP call is pending.
    LaunchedEffect(result, snapshot, state.sessionExpires) {
        val expiry = state.sessionExpires?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val observed = snapshot.optJSONObject("current")?.timestamp("observed_at")
        val staleAt = observed?.plusSeconds(snapshot.optLong("fresh_for_s"))?.plusMillis(1)
        val next = listOfNotNull(expiry, staleAt).minOrNull() ?: return@LaunchedEffect
        if (snapshot === empty) return@LaunchedEffect
        delay((next.toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(0L))
        if (result.value === snapshot) {
            result.value = if (expiry == next) empty else JSONObject(snapshot.toString())
                .put("fresh", false).put("current", JSONObject.NULL)
        }
    }
    return snapshot
}
