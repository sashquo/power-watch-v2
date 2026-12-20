package com.example.powerwatchviewer

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val DarkViewerColors = darkColorScheme(
    primary = Color(0xFFE5C49C), onPrimary = Color(0xFF2D1D0D),
    secondary = Color(0xFFEB9A9E), onSecondary = Color(0xFF351519),
    tertiary = Color(0xFFA5DCB8),
    background = Color(0xFF101013), onBackground = Color(0xFFF4F0EC),
    surface = Color(0xFF1A1A1E), onSurface = Color(0xFFF4F0EC),
    surfaceVariant = Color(0xFF252428), onSurfaceVariant = Color(0xFFB4B0B5),
    outline = Color(0xFF8F8A92), outlineVariant = Color(0xFF3D3A40),
    primaryContainer = Color(0xFF3D2F24), onPrimaryContainer = Color(0xFFF6DAC0),
    secondaryContainer = Color(0xFF40282C), onSecondaryContainer = Color(0xFFFFDADF),
    surfaceContainer = Color(0xFF242327), surfaceContainerHigh = Color(0xFF2A292E)
)

private val LightViewerColors = lightColorScheme(
    primary = Color(0xFF765021), onPrimary = Color.White,
    secondary = Color(0xFFA13443), onSecondary = Color.White,
    tertiary = Color(0xFF256746),
    background = Color(0xFFF2EFEA), onBackground = Color(0xFF242121),
    surface = Color(0xFFFFFCF8), onSurface = Color(0xFF242121),
    surfaceVariant = Color(0xFFF0EAE4), onSurfaceVariant = Color(0xFF605955),
    outline = Color(0xFF716861), outlineVariant = Color(0xFFD8CFC7),
    primaryContainer = Color(0xFFF3E1CA), onPrimaryContainer = Color(0xFF462E14),
    secondaryContainer = Color(0xFFF9DDE0), onSecondaryContainer = Color(0xFF662230),
    surfaceContainer = Color(0xFFF1EAE2), surfaceContainerHigh = Color(0xFFEBE2D9)
)

private val ViewerTypography = Typography(
    displaySmall = TextStyle(fontSize = 42.sp, lineHeight = 46.sp, fontWeight = FontWeight.Medium),
    headlineLarge = TextStyle(fontSize = 32.sp, lineHeight = 38.sp),
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontSize = 21.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 24.sp),
    titleSmall = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
    labelLarge = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp)
)

internal val LocalViewerDark = staticCompositionLocalOf { true }

@Composable
fun PowerTheme(dark: Boolean = true, content: @Composable () -> Unit) {
    val palette = LocalDashboardPalette.current
    CompositionLocalProvider(LocalViewerDark provides dark) {
        MaterialTheme(
            colorScheme = if (dark) DarkViewerColors.copy(
                secondary = palette.outage, tertiary = palette.light
            ) else LightViewerColors,
            typography = ViewerTypography,
            content = content
        )
    }
}

val Blue: Color @Composable get() = MaterialTheme.colorScheme.primary
val PowerOn: Color @Composable get() = MaterialTheme.colorScheme.tertiary
val PowerOff: Color @Composable get() = MaterialTheme.colorScheme.secondary
val NoData: Color @Composable get() = MaterialTheme.colorScheme.outline
val Amber: Color @Composable get() = PowerOff
val Muted: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
val Quiet: Color @Composable get() = Muted
val Ink: Color @Composable get() = MaterialTheme.colorScheme.background
val SurfaceColor: Color @Composable get() = MaterialTheme.colorScheme.surface
val Hairline: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant
val ChartSurface: Color @Composable get() = MaterialTheme.colorScheme.surfaceVariant

@Composable
fun powerColor(state: String): Color = when (state) {
    "POWER_ON" -> PowerOn
    "POWER_OFF" -> PowerOff
    else -> NoData
}

/** Capture the palette before entering a non-composable drawing callback. */
@Composable
fun powerColors(): Map<String, Color> = mapOf(
    "POWER_ON" to PowerOn,
    "POWER_OFF" to PowerOff,
    "UNKNOWN" to NoData
)
