package com.example.powerwatchviewer

import android.animation.ValueAnimator
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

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
internal fun Modifier.dashboardAtmosphere(state: String, scroll: () -> Int): Modifier {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val accent = dashboardColor(state)
    val time = remember { mutableFloatStateOf(20f) }
    val animate = ValueAnimator.areAnimatorsEnabled() && Build.VERSION.SDK_INT >= 33
    LaunchedEffect(lifecycle, animate) {
        if (!animate) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val start = withInfiniteAnimationFrameNanos { it }
            var previous = start
            while (true) withInfiniteAnimationFrameNanos { frame ->
                if (frame - previous >= 40_000_000L) {
                    time.floatValue = 20f + (frame - start) / 1_000_000_000f
                    previous = frame
                }
            }
        }
    }

    return background(DashboardBackground).drawWithCache {
        val frame = Size(size.width, minOf(size.height, 700.dp.toPx()))
        val glow = Brush.radialGradient(
            colors = listOf(accent.copy(alpha = .20f), Color.Transparent),
            center = Offset(frame.width / 2, 0f), radius = frame.width.coerceAtLeast(1f)
        )
        val mode = when (state) {
            "POWER_ON" -> 1f
            "POWER_OFF" -> 0f
            else -> -1f
        }
        val atmosphere = if (Build.VERSION.SDK_INT >= 33 && frame.width > 0f && frame.height > 0f)
            makeDashboardShader(frame, mode, accent) else null
        onDrawBehind {
            val shift = scroll().toFloat() * .45f
            if (shift < frame.height) {
                if (Build.VERSION.SDK_INT >= 33 && atmosphere != null) {
                    atmosphere.setFloatUniform("time", time.floatValue)
                    atmosphere.setFloatUniform("scroll", shift)
                    drawRect(ShaderBrush(atmosphere), size = Size(frame.width, frame.height - shift))
                } else {
                    drawRect(glow, size = Size(frame.width, frame.height - shift))
                }
            }
        }
    }
}

@RequiresApi(33)
private fun makeDashboardShader(frame: Size, state: Float, accent: Color): RuntimeShader? = runCatching {
    RuntimeShader(DashboardShader).apply {
        setFloatUniform("frame", frame.width, frame.height)
        setFloatUniform("mode", state)
        setFloatUniform("accent", accent.red, accent.green, accent.blue)
        setFloatUniform("time", 20f)
        setFloatUniform("scroll", 0f)
    }
}.getOrNull()

private const val DashboardShader = """
uniform float2 frame;
uniform float time;
uniform float mode;
uniform float scroll;
uniform float3 accent;

float grain(float2 p) {
    float2 seed = fract(p * float2(.1031, .11369));
    return fract(52.9829189 * fract(dot(seed, float2(.06711056, .00583715))));
}

float noise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(grain(i), grain(i + float2(1., 0.)), f.x),
               mix(grain(i + float2(0., 1.)), grain(i + float2(1., 1.)), f.x), f.y);
}

float field(float2 p) {
    return noise(p) * .55 + noise(p * 2.03 + 5.2) * .27 + noise(p * 4.1 + 9.2) * .13;
}

half4 main(float2 pixel) {
    float2 uv = (pixel + float2(0., scroll)) / frame;
    float2 p = float2(uv.x * frame.x / frame.y, 1.0 - uv.y);
    float powerOn = max(mode, 0.0);
    float pace = time * mix(.035, .13, powerOn);
    float2 bend = float2(field(p * 3.0 + pace), field(p * 3.0 - pace + 5.2));
    float energy = field(p * 3.8 + bend * 2.5);
    float top = smoothstep(.04, .94, p.y);
    half3 base = half3(.024, .028, .04);
    half3 deep = half3(pow(accent, float3(2.2)) * mix(.29, .39, powerOn));
    half3 bright = half3(accent);
    if (mode < 0.0) {
        deep = half3(.10, .13, .17);
        bright = half3(.49, .54, .65);
    }
    half3 color = mix(base, deep, smoothstep(.2, .82, energy) * top);
    color = mix(color, bright, pow(smoothstep(.47, .97, energy), 2.5) * top * .37);
    float stream = p.y * 3.5 + p.x * .84 + .32 * sin(p.x * 4.8 + time * .15)
        + .36 * sin(p.y * 4.2 - p.x * 2.3 - time * .11);
    float ridge = 1. - smoothstep(.020, .105, abs(fract(stream * 7.) - .5));
    float flicker = pow(.5 + .5 * cos(stream * 3. + p.x * 7. - time * .62), 3.);
    color += bright * ridge * (.04 + .17 * smoothstep(.08, .52, abs(uv.x - .5))) * (.48 + .52 * flicker);
    return half4(mix(color, base, smoothstep(.57, 1., uv.y)), 1.);
}
"""
