package com.example.powerwatchviewer

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import kotlin.math.roundToLong

internal enum class HomeScheduleChangeKind { PUBLISHED, SHIFTED, DURATION_CHANGED }
internal data class HomeScheduleChange(
    val kind: HomeScheduleChangeKind,
    val deltaMinutes: Long = 0,
    val deltaMillis: Long = deltaMinutes * 60_000
)

internal fun homeScheduleChange(state: ViewerState, date: String): HomeScheduleChange? {
    val versions = homePlanVersions(state, date)
    if (versions != null) {
        val change = versions.optJSONObject("change") ?: return null
        return when (change.optString("kind")) {
            "duration_changed" -> durationChange(change)
            "shifted" -> HomeScheduleChange(HomeScheduleChangeKind.SHIFTED)
            "published" -> HomeScheduleChange(HomeScheduleChangeKind.PUBLISHED)
            else -> null
        }
    }
    val latest = historicalDayChanges(state, date).firstOrNull { (_, day) ->
        day.optBoolean("comparable") && day.optJSONArray("changes")?.length()?.let { it > 0 } == true
    }?.second
    if (latest != null) {
        val delta = latest.optDouble("delta_minutes")
        return if (delta == 0.0) HomeScheduleChange(HomeScheduleChangeKind.SHIFTED) else durationChange(latest)
    }
    return publishedFromCompleteHistory(state, date)
}

internal fun homeDayBaseline(state: ViewerState, date: String): HomeDayBaseline? {
    val versions = homePlanVersions(state, date)
    if (versions != null) {
        val plan = versions.optJSONObject("initial") ?: return null
        return HomeDayBaseline(plan, plan.optBoolean("first_publication_fallback"))
    }
    val midnight = runCatching { LocalDate.parse(date).atStartOfDay(Kyiv).toInstant() }.getOrNull() ?: return null
    val confirmed = confirmedRevisions(state, date)
    val baseline = confirmed.firstOrNull { (_, at) -> at <= midnight }
        ?: confirmed.lastOrNull()?.takeIf { state.revisionCursor == null }
        ?: return null
    val id = baseline.first
    val plan = state.timeline?.takeIf {
        it.optString("date_local") == date && it.optString("revision") == id && confirmedStatus(it.optString("day_status"))
    } ?: historicalDayChanges(state, date).firstNotNullOfOrNull { (change, day) ->
        when (id) {
            change.optString("revision_id") -> revisionDayPlan(day.optJSONObject("after"), date)
            change.optString("previous_revision_id") -> revisionDayPlan(day.optJSONObject("before"), date)
            else -> null
        }
    } ?: return null
    return HomeDayBaseline(plan, baseline.second > midnight)
}

private fun homePlanVersions(state: ViewerState, date: String): JSONObject? =
    state.homePlanHistory?.takeIf { (it.opt("group") as? String).orEmpty() == state.group }
        ?.optJSONObject("days")?.optJSONObject(date)

private fun durationChange(change: JSONObject): HomeScheduleChange? {
    val minutes = change.optDouble("delta_minutes")
    if (!minutes.isFinite() || minutes == 0.0) return null
    return HomeScheduleChange(HomeScheduleChangeKind.DURATION_CHANGED, minutes.roundToLong(), (minutes * 60_000).roundToLong())
}

private fun confirmedStatus(status: String): Boolean = status == "ScheduleApplies" || status == "NoOutages"

private fun historicalDayChanges(state: ViewerState, date: String): Sequence<Pair<JSONObject, JSONObject>> =
    state.changes.asSequence().filter { it.optString("group") == state.group }
        .mapNotNull { item ->
            item.optJSONArray("days")?.objects()?.firstOrNull { it.optString("date_local") == date }?.let { item to it }
        }

private fun confirmedRevisions(state: ViewerState, date: String): List<Pair<String, Instant>> =
    state.revisions.mapNotNull { revision ->
        val id = revision.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val known = revision.optJSONArray("days")?.objects()?.any {
            it.optString("date_local") == date && confirmedStatus(it.optString("status"))
        } == true
        val at = runCatching { Instant.parse(revision.optString("fetched_at")) }.getOrNull()
        if (known && at != null) id to at else null
    }

private fun publishedFromCompleteHistory(state: ViewerState, date: String): HomeScheduleChange? {
    // Legacy APIs cannot prove that a confirmed snapshot is the first one while earlier metadata is paged out.
    if (state.revisionCursor != null || confirmedRevisions(state, date).size != 1) return null
    return HomeScheduleChange(HomeScheduleChangeKind.PUBLISHED)
}

private fun revisionDayPlan(item: JSONObject?, date: String): JSONObject? {
    if (item?.optString("date_local") != date) return null
    val status = item.optString("status")
    val slots = item.optJSONArray("slots")
    if (!confirmedStatus(status) || slots == null) return null
    return JSONObject().put("date_local", date).put("day_status", status).put("planned", slots)
}
