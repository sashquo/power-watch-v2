package com.example.powerwatchviewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal enum class DashboardPalette(val key: String, val label: String, val light: Color, val outage: Color) {
    // The persisted keys identify the user's selection across palette updates.
    AmberIce("amber_ice", "Бурштин і лід", Color(0xFFFFB23E), Color(0xFF6FD3FF)),
    MintCoral("mint_coral", "Мʼята й корал", Color(0xFF70E2BA), Color(0xFFFF937F)),
    LemonLavender("lemon_lavender", "Лимон і лаванда", Color(0xFFEBDB73), Color(0xFFBDABF5)),
    PeachJade("peach_jade", "Персик і нефрит", Color(0xFFFFB89B), Color(0xFF68D8C0)),
    RoseSapphire("rose_sapphire", "Троянда й сапфір", Color(0xFFFF9EC2), Color(0xFF88ACFF));

    fun color(state: String): Color = when (state) {
        "POWER_ON" -> light
        "POWER_OFF" -> outage
        else -> DashboardMuted
    }

    companion object {
        fun fromKey(key: String?): DashboardPalette = entries.firstOrNull { it.key == key } ?: PeachJade
    }
}

internal val LocalDashboardPalette = staticCompositionLocalOf { DashboardPalette.AmberIce }

@Composable
internal fun DashboardPalettePicker(onSelect: (DashboardPalette) -> Unit) {
    val selected = LocalDashboardPalette.current
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(
            Modifier.widthIn(max = 260.dp).fillMaxWidth().selectableGroup()
                .semantics { contentDescription = "Акцентні кольори" },
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (palette in DashboardPalette.entries) {
                val active = palette == selected
                val shape = RoundedCornerShape(12.dp)
                Box(
                    Modifier.weight(1f).height(48.dp).clip(shape)
                        .border(1.dp, if (active) DashboardMuted else Color.Transparent, shape)
                        .selectable(selected = active, role = Role.RadioButton, onClick = { onSelect(palette) })
                        .semantics { contentDescription = palette.label },
                    contentAlignment = Alignment.Center
                ) {
                    Row(Modifier.size(width = 26.dp, height = 14.dp).clip(RoundedCornerShape(8.dp))) {
                        Box(Modifier.weight(1f).height(14.dp).background(palette.light))
                        Box(Modifier.weight(1f).height(14.dp).background(palette.outage))
                    }
                }
            }
        }
    }
}
