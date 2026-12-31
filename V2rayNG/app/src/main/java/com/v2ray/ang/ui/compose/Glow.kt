package com.v2ray.ang.ui.compose

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

/**
 * TIM3Ray's look: what is in use glows, what is off is flat and grey.
 *
 * Battery: a glow is a gradient, not a blur, and it is drawn once. Turning on or off fades it for
 * [GLOW_FADE_MS]; nothing here repeats.
 */
@Immutable
data class GlowColors(
    val light: Color,
    /** Border of something in use. */
    val edgeOn: Color,
    val edgeOff: Color,
    /** Surface of a card. */
    val card: Color,
    /** Middle and rim of the lit connect button. */
    val core: Color,
    val coreRim: Color,
    /** Symbol on the lit connect button. */
    val coreInk: Color,
)

/** From the colour scheme, so that the light theme and Android's own colours glow in theirs. */
@Composable
fun glowColors(): GlowColors {
    val colors = MaterialTheme.colorScheme
    val isDark = LocalDarkTheme.current
    return remember(colors, isDark) {
        val light = if (isDark) colors.primary else colors.inversePrimary
        GlowColors(
            light = light,
            edgeOn = if (isDark) lerp(colors.surface, light, 0.6f) else lerp(colors.surface, colors.primary, 0.7f),
            edgeOff = colors.outlineVariant,
            card = colors.surfaceContainerLow,
            core = lerp(colors.surface, light, 0.36f),
            coreRim = lerp(colors.surface, light, 0.10f),
            coreInk = if (isDark) lerp(light, Color.White, 0.55f) else colors.primary,
        )
    }
}

/** The dot of a quick ping, readable on both themes. */
@Composable
fun pingGoodColor(): Color = if (LocalDarkTheme.current) Color(0xFF5FD38D) else Color(0xFF1B7F45)

/** Where a card's glow comes from, in shares of its size. */
enum class GlowFrom(internal val x: Float, internal val y: Float, internal val width: Float, internal val height: Float, internal val strength: Float) {
    /** A row: from its start. */
    START(0f, 0.5f, 0.70f, 1.30f, 0.34f),

    /** A tile or a tab: from below. */
    BOTTOM(0.5f, 1.08f, 1.10f, 0.95f, 0.46f),

    /** A large card: from behind its symbol. */
    TOP(0.5f, 0.34f, 0.62f, 0.80f, 0.50f),
}

const val GLOW_FADE_MS = 240

/** A card that glows while [isLit]; [isMarked] keeps the lit border without the glow (chosen, but not in use). */
@Composable
fun Modifier.glowCard(
    isLit: Boolean,
    shape: Shape,
    from: GlowFrom = GlowFrom.START,
    isMarked: Boolean = false,
): Modifier {
    val colors = glowColors()
    val glow by animateFloatAsState(if (isLit) 1f else 0f, tween(GLOW_FADE_MS), label = "glow")
    return this
        .clip(shape)
        .background(colors.card)
        .drawWithCache {
            val radius = (size.width * from.width).coerceAtLeast(1f)
            val center = Offset(size.width * from.x, size.height * from.y)
            val brush = Brush.radialGradient(
                0f to colors.light.copy(alpha = from.strength),
                0.55f to colors.light.copy(alpha = from.strength * 0.27f),
                1f to colors.light.copy(alpha = 0f),
                center = center,
                radius = radius,
            )
            onDrawBehind {
                if (glow > 0f) drawGlow(brush, center, radius, flatten = size.height * from.height / radius, alpha = glow)
            }
        }
        .border(1.dp, if (isLit || isMarked) colors.edgeOn else colors.edgeOff, shape)
}

/** Drawn a little short of the gradient's end: right at it, some graphics drivers leave bright specks. */
internal const val GLOW_DRAWN = 0.99f

/** Draws the round gradient [brush] around [center], [flatten] times as high as it is wide. */
internal fun DrawScope.drawGlow(brush: Brush, center: Offset, radius: Float, flatten: Float = 1f, alpha: Float = 1f) {
    withTransform({ scale(1f, flatten, pivot = center) }) {
        drawCircle(brush = brush, radius = radius * GLOW_DRAWN, center = center, alpha = alpha)
    }
}
