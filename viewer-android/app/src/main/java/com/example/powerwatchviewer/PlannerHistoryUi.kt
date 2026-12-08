package com.example.powerwatchviewer

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun PlannerHistory(s: ViewerState, model: ViewerModel?, onDay: (String) -> Unit) {
    val reference = today()
    val days = remember(s.analytics, s.days, reference) { datedAnalytics(s.analytics, s.days, reference) }
    val measured = days.mapNotNull(::measuredDuration)
    val total = measured.takeIf { it.isNotEmpty() }?.sum()
    val partial = total != null && days.any { !measurementComplete(it, reference) }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(7, 30).forEach { count ->
            CompactFilter(s.days == count, "$count днів") { model?.selectDays(count) }
        }
    }
    Panel {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Без світла", color = Muted, style = MaterialTheme.typography.labelMedium)
            Text(minutes(total), style = MaterialTheme.typography.headlineSmall)
            if (partial) Text("Неповні вимірювання", color = Muted, style = MaterialTheme.typography.labelSmall)
        }
        PairedWeekBars(days, onDay)
    }
}
