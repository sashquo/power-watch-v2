package com.example.powerwatchviewer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleArchiveSheet(s: ViewerState, model: ViewerModel?, date: String? = null, onClose: () -> Unit) {
    val repository = model?.repository
    var group by remember(s.group, date) { mutableStateOf<String?>(null) }
    var day by remember(s.group, date) { mutableStateOf<JSONObject?>(null) }
    var rows by remember(s.group, date) { mutableStateOf(emptyList<JSONObject>()) }
    var selected by remember(s.group, date) { mutableStateOf<JSONObject?>(null) }
    var cursor by remember(s.group, date) { mutableStateOf<String?>(null) }
    var next by remember(s.group, date) { mutableStateOf<String?>(null) }
    var attempt by remember(s.group, date) { mutableIntStateOf(0) }
    var loading by remember(s.group, date) { mutableStateOf(repository != null) }
    var failed by remember(s.group, date) { mutableStateOf(false) }
    var unavailable by remember(s.group, date) { mutableStateOf(false) }

    LaunchedEffect(repository, s.group, date, cursor, attempt) {
        if (repository == null) return@LaunchedEffect
        val path = if (date != null) "/v1/schedule/archive?date=$date"
            else "/v1/schedule/archive?limit=20" +
                (cursor?.let { "&cursor=${URLEncoder.encode(it, "UTF-8")}" } ?: "")
        loading = true
        failed = false
        unavailable = false

        fun applyPage(page: JSONObject) {
            group = page.getString("group")
            day = page.optJSONObject("day")
            val items = page.optJSONArray("changes")?.objects().orEmpty()
            rows = if (cursor == null) items else (rows + items).distinctBy { it.optString("id") }
            next = page.optString("next_cursor").takeIf { it.isNotBlank() && it != "null" }
        }
        try {
            withContext(Dispatchers.IO) { repository.cached(path) }?.let(::applyPage)
            applyPage(repository.request(path))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            unavailable = error.status == 404 && group == null
            failed = !unavailable
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }

    val detail = selected
    if (detail != null) {
        ChangeGraphicSheet(detail) { selected = null }
    } else {
        ModalBottomSheet(
            onDismissRequest = onClose,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = SurfaceColor
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Архів графіка", style = MaterialTheme.typography.titleLarge)
                group?.let { Text("Попередня черга · $it", color = Muted) }
                if (date != null) Text(dayLabel(date), style = MaterialTheme.typography.titleMedium)
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (unavailable) Text("Архів для цієї черги недоступний", color = Muted)
                if (date != null) {
                    day?.let { ArchiveDay(it, date) }
                    if (day == null && !loading && group != null) Text("На цей день плану в архіві немає", color = Muted)
                } else {
                    rows.forEach { change -> ChangeEntry(change, { selected = change }) }
                    if (rows.isEmpty() && !loading && group != null) Text("Змін в архіві немає", color = Muted)
                    if (next != null) TextButton(onClick = { cursor = next }, enabled = !loading && !failed) { Text("Раніші зміни") }
                }
                if (failed) {
                    if (group != null) Text("Збережені дані", color = Muted)
                    TextButton(onClick = { attempt++ }) { Text("Спробувати ще раз") }
                }
            }
        }
    }
}

@Composable
private fun ArchiveDay(saved: JSONObject, date: String) {
    val status = saved.optString("status")
    if (status in listOf("ScheduleApplies", "NoOutages")) {
        val day = graphicDay(saved).put("day_status", status)
        val from = timestamp(day.getString("start")) ?: return
        val to = timestamp(day.getString("end")) ?: return
        val intervals = chartIntervals(day, day.optJSONArray("planned")?.objects().orEmpty(), true)
        TimelineStrip("План", intervals, from, to)
        GraphicAxis(from, to)
        intervals.filter { it.state == "POWER_OFF" }.forEach { period ->
            val start = intervalClock(java.time.Instant.ofEpochMilli(period.start).toString(), date)
            val end = intervalClock(java.time.Instant.ofEpochMilli(period.end).toString(), date)
            Text("$start–$end", color = PowerOff)
        }
        if (status == "NoOutages") Text("Планових відключень не було", color = Muted)
    } else {
        Text("Планових годин у цій версії немає", color = Muted)
    }
}
