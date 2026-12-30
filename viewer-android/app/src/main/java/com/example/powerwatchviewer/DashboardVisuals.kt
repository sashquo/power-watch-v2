package com.example.powerwatchviewer

import androidx.compose.foundation.Canvas
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

internal val DashboardDisplay = FontFamily(
    Font(R.font.unbounded_semibold, FontWeight.SemiBold),
    Font(R.font.unbounded_bold, FontWeight.ExtraBold)
)
internal val DashboardMono = FontFamily(Font(R.font.jetbrains_mono_medium, FontWeight.Medium))
internal val DashboardBackground = Color(0xFF06070A)
internal val DashboardText = Color(0xFFECE8E1)
internal val DashboardMuted = Color(0xFF9FA6B0)
internal val DashboardLine = DashboardText.copy(alpha = .13f)
internal val DashboardPanel = Color(0xFF0A0C10).copy(alpha = .75f)

@Composable
internal fun dashboardColor(state: String): Color = LocalDashboardPalette.current.color(state)

@Composable
internal fun DashboardPowerIcon(state: String, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val unit = size.minDimension / 24
        fun p(x: Float, y: Float) = Offset(x * unit, y * unit)
        if (state == "UNKNOWN") {
            drawLine(color, p(7f, 12f), p(17f, 12f), 2 * unit, StrokeCap.Round)
        } else {
            val bolt = Path().apply {
                moveTo(13 * unit, 2 * unit)
                lineTo(4 * unit, 14 * unit)
                lineTo(10.5f * unit, 14 * unit)
                lineTo(9 * unit, 22 * unit)
                lineTo(20 * unit, 9 * unit)
                lineTo(13 * unit, 9 * unit)
                close()
            }
            if (state == "POWER_ON") drawPath(bolt, color)
            else {
                drawPath(bolt, color, style = Stroke(1.6f * unit))
                drawLine(color, p(3f, 21f), p(21f, 3f), 1.9f * unit, StrokeCap.Round)
            }
        }
    }
}
