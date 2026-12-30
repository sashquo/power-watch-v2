package com.example.powerwatchviewer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DashboardObservation(day: DashboardDay, interval: ChartInterval, onClose: () -> Unit) {
    val last = day.actual.firstOrNull { it.start == interval.start && it.state == interval.state } ?: interval
    val active = day.active(last)
    val from = intervalClock(Instant.ofEpochMilli(last.start).toString(), day.date.toString())
    val to = if (active) "зараз" else intervalClock(Instant.ofEpochMilli(last.end).toString(), day.date.toString())
    val color = dashboardColor(last.state)
    ModalBottomSheet(onDismissRequest = onClose, containerColor = DashboardBackground,
        contentColor = DashboardText) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DashboardPowerIcon(last.state, color, Modifier.size(18.dp))
                DashboardHeading(powerLabel(last.state))
            }
            DashboardText("$from — $to")
            val duration = dashboardDuration(last.end - last.start)
            DashboardText(if (active) "Виміряно $duration" else duration, color = color)
            TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
                DashboardText("Зрозуміло")
            }
        }
    }
}

@Composable
private fun DashboardHeading(title: String) {
    Text(title, color = DashboardText, fontFamily = DashboardDisplay, fontSize = 13.sp)
}

@Composable
private fun DashboardText(
    text: String, modifier: Modifier = Modifier, color: Color = DashboardText,
    size: TextUnit = 12.sp, align: TextAlign = TextAlign.Start
) {
    Text(text, modifier, color = color, fontFamily = DashboardMono, fontSize = size,
        lineHeight = size * 1.45f, textAlign = align)
}
