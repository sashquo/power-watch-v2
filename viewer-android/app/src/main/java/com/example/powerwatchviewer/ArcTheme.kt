package com.example.powerwatchviewer

import android.animation.ValueAnimator
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

internal val ArcDisplay = FontFamily(
    Font(R.font.arc_unbounded_semibold, FontWeight.SemiBold),
    Font(R.font.arc_unbounded_bold, FontWeight.Bold)
)
internal val ArcBody = FontFamily(
    Font(R.font.arc_manrope_medium, FontWeight.Medium),
    Font(R.font.arc_manrope_bold, FontWeight.Bold)
)

internal data class ArcPalette(
    val dark: Boolean,
    val background: Color,
    val surface: Color,
    val text: Color,
    val muted: Color,
    val edge: Color,
    val on: Color,
    val off: Color,
    val onInk: Color,
    val offInk: Color
) {
    fun color(state: String) = when (state) {
        "POWER_ON" -> on
        "POWER_OFF" -> off
        else -> muted
    }

    fun ink(state: String) = when (state) {
        "POWER_ON" -> onInk
        "POWER_OFF" -> offInk
        else -> muted
    }
}

@Composable
internal fun arcPalette(): ArcPalette = if (LocalViewerDark.current) ArcPalette(
    true, Color(0xFF0B0A09), Color(0xFF171412), Color(0xFFF4EEE8), Color(0xFFB2A59B),
    Color(0xFF3A302B), Color(0xFF4EF2C3), Color(0xFFFF5B1F), Color(0xFF4EF2C3), Color(0xFFFF8354)
) else ArcPalette(
    false, Color(0xFFFAF1E7), Color(0xFFFFF9F3), Color(0xFF2B1912), Color(0xFF66574F),
    Color(0xFFD8BDB0), Color(0xFF008269), Color(0xFFBD3E16), Color(0xFF00634F), Color(0xFF9B3215)
)

@Composable
internal fun arcMotion(active: Boolean): State<Float> {
    val time = remember { mutableFloatStateOf(8f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val animate = active && ValueAnimator.areAnimatorsEnabled()
    LaunchedEffect(animate, lifecycle) {
        if (!animate) {
            time.floatValue = 8f
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var previous = withInfiniteAnimationFrameNanos { it }
            while (true) withInfiniteAnimationFrameNanos { frame ->
                val delta = frame - previous
                if (delta >= 32_000_000L) {
                    time.floatValue += (delta / 1_000_000_000f).coerceAtMost(.09f)
                    previous = frame
                }
            }
        }
    }
    return time
}

@Composable
internal fun Modifier.arcBackdrop(palette: ArcPalette, scrollOffset: () -> Int): Modifier {
    val time = arcMotion(active = palette.dark && Build.VERSION.SDK_INT >= 33)
    return background(palette.background).drawWithCache {
        val frame = Size(size.width, minOf(size.height * .78f, 538.dp.toPx()))
        val glow = Brush.radialGradient(
            colors = listOf(
                Color(0xFFFF6A30).copy(alpha = if (palette.dark) .74f else .36f),
                Color(0xFFE04412).copy(alpha = if (palette.dark) .36f else .17f),
                Color.Transparent
            ),
            center = Offset(size.width * .30f, 0f),
            radius = minOf(size.width * 1.13f, 520.dp.toPx()).coerceAtLeast(1f)
        )
        val shader = if (palette.dark && Build.VERSION.SDK_INT >= 33 && frame.width > 0f && frame.height > 0f)
            arcShader(frame) else null
        onDrawBehind {
            val shift = scrollOffset().toFloat() * .62f
            if (shift < frame.height) {
                translate(top = -shift) {
                    if (Build.VERSION.SDK_INT >= 33 && shader != null) drawArcBackdrop(shader, time.value, frame)
                    else drawRect(glow, size = frame)
                }
            }
        }
    }
}

@RequiresApi(33)
private fun arcShader(frame: Size): RuntimeShader? = runCatching {
    RuntimeShader(ArcShaderSource).apply { setFloatUniform("frame", frame.width, frame.height) }
}.getOrNull()

@RequiresApi(33)
private fun DrawScope.drawArcBackdrop(shader: RuntimeShader, time: Float, frame: Size) {
    shader.setFloatUniform("time", time)
    drawRect(ShaderBrush(shader), size = frame)
}

// The glowing field is purely decorative. The chart and all text are drawn separately.
private const val ArcShaderSource = """
uniform float2 frame;
uniform float time;

float hash(float2 p) {
    return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453);
}

float noise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1, 0)), f.x),
               mix(hash(i + float2(0, 1)), hash(i + float2(1, 1)), f.x), f.y);
}

float field(float2 p) {
    float value = 0.0;
    float amplitude = 0.5;
    for (int octave = 0; octave < 4; octave++) {
        value += amplitude * noise(p);
        p = p * 2.03 + float2(1.7, 9.2);
        amplitude *= 0.5;
    }
    return value;
}

half4 main(float2 pixel) {
    float2 uv = pixel / frame;
    float2 p = float2(uv.x * frame.x / frame.y, 1.0 - uv.y) * 3.6;
    float2 flow = float2(field(p + float2(0, time * .06)),
                         field(p + float2(5.2, 1.3) - time * .05));
    float energy = field(p + 2.2 * flow + float2(time * .03, -time * .12));
    energy = pow(energy * (.22 + 1.30 * smoothstep(.10, 1.04, 1.0 - uv.y)), 1.45) * 1.48;
    half3 base = half3(.043, .039, .035);
    half3 color = mix(base, half3(.36, .06, .02), smoothstep(.12, .50, energy));
    color = mix(color, half3(1., .36, .12), smoothstep(.45, .90, energy));
    color = mix(color, half3(1., .80, .52), smoothstep(.86, 1.30, energy));
    float glow = pow(max(0.0, 1.0 - length((uv - float2(.45, 0.)) * float2(1., 1.75))), 3.);
    color += half3(.32, .07, .02) * glow;
    color += half3((hash(pixel) - .5) * .035);
    return half4(mix(color, base, smoothstep(.36, 1., uv.y)), 1.);
}
"""
