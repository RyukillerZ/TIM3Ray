package com.v2ray.ang.ui.main

import android.content.Context
import android.os.PowerManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.ui.compose.GLOW_DRAWN
import com.v2ray.ang.ui.compose.GlowColors
import com.v2ray.ang.ui.compose.glowColors
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** How far the ring goes while the connection is not there yet; it waits here, still. */
private const val RING_WAITING = 0.75f
private const val RING_MS = 1_700
private const val RING_CLOSE_MIN_MS = 450
private const val GLOW_MS = 700
private const val RIPPLE_MS = 900
private const val OFF_MS = 260

/** The button's radius: this, or less in a low [ConnectButton] area; glow and symbol go with it. */
private val RADIUS_MAX = 78.dp
private const val RADIUS_OF_AREA = 0.42f
private const val GLOW_OF_RADIUS = 1.82f
private const val SYMBOL_OF_RADIUS = 0.80f

/**
 * TIM3Ray: the round connect button. Grey while off. While connecting, a ring runs to three quarters
 * and waits there. Only once the VPN is really up does it close and the button light up.
 *
 * Battery: every movement plays once and ends in a still picture. Nothing is drawn again while waiting
 * or while connected. With Android's animations off, or in its battery saver, the end picture comes at once.
 */
@Composable
internal fun ConnectButton(phase: ConnectPhase, areaHeight: Dp, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val buttonRadius = minOf(RADIUS_MAX, areaHeight * RADIUS_OF_AREA)
    val context = LocalContext.current
    val look = phase.look
    val light = remember { ConnectLight(look) }
    // By the look, not the phase: going from connecting to checking must not start the ring again.
    LaunchedEffect(look) { light.follow(look, isStill = context.isSavingBattery()) }

    val label = stringResource(if (phase.isStop) R.string.acc_stop else R.string.acc_start)
    val colors = glowColors()
    val scheme = MaterialTheme.colorScheme
    val symbol = painterResource(R.drawable.ic_glow_power_24dp)

    Box(modifier.fillMaxWidth().height(areaHeight), contentAlignment = Alignment.Center) {
        // Drawn once; lighting up only fades and stretches the finished picture.
        Spacer(
            Modifier
                .matchParentSize()
                .graphicsLayer {
                    val bloom = light.bloom.value
                    alpha = bloom.coerceIn(0f, 1f)
                    scaleX = 0.55f + 0.45f * bloom
                    scaleY = scaleX
                    // Wider than its box on a small screen, so no buffer of the box's size.
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }
                .drawWithCache {
                    val middle = Offset(size.width / 2, size.height / 2)
                    val radius = buttonRadius.toPx() * GLOW_OF_RADIUS
                    val glow = Brush.radialGradient(
                        0.42f to colors.light.copy(alpha = 0.50f),
                        0.60f to colors.light.copy(alpha = 0.24f),
                        0.80f to colors.light.copy(alpha = 0.07f),
                        1f to colors.light.copy(alpha = 0f),
                        center = middle,
                        radius = radius,
                    )
                    onDrawBehind { drawCircle(glow, radius * GLOW_DRAWN, middle) }
                }
        )
        // Read inside the drawing only, so that a movement draws again but composes nothing.
        Spacer(
            Modifier
                .matchParentSize()
                .drawWithCache {
                    val radius = buttonRadius.toPx()
                    val side = radius * SYMBOL_OF_RADIUS
                    val middle = Offset(size.width / 2, size.height / 2)
                    val core = Brush.radialGradient(0f to colors.core, 1f to colors.coreRim, center = middle, radius = radius / GLOW_DRAWN)
                    val offRing = scheme.outline.copy(alpha = 0.55f)
                    onDrawBehind {
                        drawLight(light, radius, colors, core, offRing, track = scheme.outlineVariant)
                        val ink = lerp(
                            lerp(scheme.onSurfaceVariant, scheme.onSurface, light.ring.value.coerceIn(0f, 1f)),
                            colors.coreInk,
                            light.lit.value,
                        )
                        translate(middle.x - side / 2, middle.y - side / 2) {
                            with(symbol) { draw(Size(side, side), colorFilter = ColorFilter.tint(ink)) }
                        }
                    }
                }
        )
        Box(
            Modifier
                .size(buttonRadius * 2)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label }
        )
    }
}

private fun DrawScope.drawLight(
    light: ConnectLight,
    radius: Float,
    colors: GlowColors,
    core: Brush,
    offRing: Color,
    track: Color,
) {
    val lit = light.lit.value
    val ripple = light.ripple.value
    if (ripple in 0.001f..0.999f) {
        drawCircle(colors.light, radius * (1f + 0.8f * ripple), center, alpha = 0.7f * (1f - ripple), style = Stroke(3.dp.toPx()))
    }
    drawCircle(colors.card, radius, center)
    if (lit > 0f) drawCircle(core, radius, center, alpha = lit)

    val ring = light.ring.value
    val ringAlpha = light.ringAlpha.value
    val width = 4.dp.toPx()
    val inner = radius - width / 2
    drawCircle(lerp(offRing, track, ringAlpha), inner, center, style = Stroke(if (ringAlpha > 0f) width else 2.dp.toPx()))
    if (ring > 0f && ringAlpha > 0f) {
        drawArc(
            color = colors.light,
            startAngle = -90f,
            sweepAngle = 360f * ring,
            useCenter = false,
            topLeft = Offset(center.x - inner, center.y - inner),
            size = Size(inner * 2, inner * 2),
            alpha = ringAlpha,
            style = Stroke(width, cap = StrokeCap.Round),
        )
    }
}

private enum class ButtonLook { DARK, WAITING, LIT }

/** Lit only when the VPN really carries traffic. */
private val ConnectPhase.look: ButtonLook
    get() = when (this) {
        ConnectPhase.IDLE, ConnectPhase.FAILED -> ButtonLook.DARK
        ConnectPhase.CONNECTING, ConnectPhase.CHECKING, ConnectPhase.NO_INTERNET -> ButtonLook.WAITING
        ConnectPhase.CONNECTED -> ButtonLook.LIT
    }

/** What moves in the button. Starts in the end picture of [look], so opening the screen moves nothing. */
@Stable
private class ConnectLight(look: ButtonLook) {
    private val isLitAtFirst = look == ButtonLook.LIT

    /** Share of the ring that is drawn. */
    val ring = Animatable(
        when (look) {
            ButtonLook.LIT -> 1f
            ButtonLook.WAITING -> RING_WAITING
            ButtonLook.DARK -> 0f
        }
    )
    val ringAlpha = Animatable(if (isLitAtFirst || look == ButtonLook.WAITING) 1f else 0f)

    /** The light around the button; goes a little over 1 once. */
    val bloom = Animatable(if (isLitAtFirst) 1f else 0f)

    /** The light in the button. */
    val lit = Animatable(if (isLitAtFirst) 1f else 0f)
    val ripple = Animatable(0f)

    suspend fun follow(look: ButtonLook, isStill: Boolean) = when (look) {
        ButtonLook.WAITING -> if (isStill) show(RING_WAITING, 1f, 0f) else wait()
        ButtonLook.LIT -> if (isStill) show(1f, 1f, 1f) else lightUp()
        ButtonLook.DARK -> if (isStill) show(0f, 0f, 0f) else goDark()
    }

    private suspend fun show(ring: Float, ringAlpha: Float, light: Float) {
        this.ring.snapTo(ring)
        this.ringAlpha.snapTo(ringAlpha)
        bloom.snapTo(light)
        lit.snapTo(light)
        ripple.snapTo(0f)
    }

    private suspend fun wait() {
        if (ring.value == RING_WAITING && ringAlpha.value == 1f && lit.value == 0f) return
        coroutineScope {
            launch { bloom.animateTo(0f, tween(OFF_MS)) }
            launch { lit.animateTo(0f, tween(OFF_MS)) }
            launch {
                ripple.snapTo(0f)
                ring.snapTo(0f)
                ringAlpha.snapTo(1f)
                ring.animateTo(RING_WAITING, tween(RING_MS, easing = FastOutSlowInEasing))
            }
        }
    }

    private suspend fun lightUp() {
        if (ring.value == 1f && bloom.value == 1f && lit.value == 1f) return
        ringAlpha.snapTo(1f)
        // From wherever it is, at the pace it had: a quick connect does not make it rush.
        val closing = ((1f - ring.value) * RING_MS).toInt().coerceAtLeast(RING_CLOSE_MIN_MS)
        ring.animateTo(1f, tween(closing, easing = FastOutSlowInEasing))
        coroutineScope {
            launch { lit.animateTo(1f, tween(OFF_MS)) }
            launch {
                bloom.animateTo(1f, keyframes {
                    durationMillis = GLOW_MS
                    1.08f at (GLOW_MS * 0.6f).toInt() using FastOutSlowInEasing
                })
            }
            launch {
                ripple.snapTo(0f)
                ripple.animateTo(1f, tween(RIPPLE_MS, easing = LinearOutSlowInEasing))
            }
        }
    }

    private suspend fun goDark() {
        if (ringAlpha.value == 0f && bloom.value == 0f) return
        coroutineScope {
            launch { bloom.animateTo(0f, tween(OFF_MS)) }
            launch { lit.animateTo(0f, tween(OFF_MS)) }
            launch { ringAlpha.animateTo(0f, tween(OFF_MS)) }
        }
        ring.snapTo(0f)
        ripple.snapTo(0f)
    }
}

private fun Context.isSavingBattery(): Boolean =
    (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true
