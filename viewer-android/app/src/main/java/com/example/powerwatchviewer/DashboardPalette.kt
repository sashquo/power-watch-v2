package com.example.powerwatchviewer

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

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
