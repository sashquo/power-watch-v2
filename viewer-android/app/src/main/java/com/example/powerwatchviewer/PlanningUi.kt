package com.example.powerwatchviewer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToInt

fun deltaLabel(value: Double?,verb: String): String = when {
    value==null->"Межу не зафіксовано"
    value==0.0->"$verb вчасно"
    abs(value)<1->"$verb у межах хвилини"
    else->"$verb на ${minutes(abs(value).roundToInt().toDouble())} ${if(value<0)"раніше" else "пізніше"}"
}
@Composable fun KeyDot(color: Color,label: String) {
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {Box(Modifier.size(7.dp).background(color,CircleShape));Text(label,color=Muted,style=MaterialTheme.typography.labelSmall)}
}
data class ObservationPeriod(val start: String,val end: String,val state: String,val records: List<JSONObject>,val gap: Boolean=false)
fun observationPeriods(events: List<JSONObject>): List<ObservationPeriod> {
    val output=mutableListOf<ObservationPeriod>()
    for(e in events.sortedWith(compareBy({it.optString("observed_at")},{it.optString("event_id")}))) {
        val at=e.optString("observed_at");val last=output.lastOrNull()
        val gap=last?.let {runCatching {Instant.parse(at).toEpochMilli()-Instant.parse(it.end).toEpochMilli()}.getOrDefault(Long.MAX_VALUE)}?:0
        if(last!=null&&gap>15*60000)output.add(ObservationPeriod(last.end,at,"UNKNOWN",emptyList(),true))
        if(last!=null&&gap in 0..15*60000&&last.state==e.optString("state")&&e.optString("kind")!="startup")output[output.lastIndex]=last.copy(end=at,records=last.records+e)
        else output.add(ObservationPeriod(at,at,e.optString("state"),listOf(e)))
    }
    return output.reversed()
}
