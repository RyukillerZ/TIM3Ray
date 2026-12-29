package com.v2ray.ang.ui.main

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.ui.compose.BrandAccent
import com.v2ray.ang.ui.compose.colorConnectFailed
import com.v2ray.ang.ui.compose.colorFabActive
import com.v2ray.ang.ui.compose.colorFabInactiveDark
import com.v2ray.ang.ui.compose.colorFabInactiveLight

/** The button with room for the ring around it. */
internal val CONNECT_BUTTON_SIZE = 66.dp
private val KNOB_SIZE = 52.dp
private val RING_STROKE = 3.dp

private const val RING_CONNECTING = 95f
private const val RING_FULL = 360f
private const val SPIN_MS = 1_100
private const val RING_MS = 450
private const val COLOR_MS = 300
private const val RIPPLE_MS = 700
private const val SHAKE_MS = 360

/**
 * TIM3Ray: the round connect button and its ring.
 *
 * Battery: the ring turns only while connecting ([spinning]); every other change is one short
 * animation, after which nothing is redrawn. Moving values are read in the draw and layer phases
 * only, so a frame never recomposes the bar. In battery saver, or with animations removed in
 * Android's settings, the button just switches between the still states.
 */
@Composable
internal fun ConnectButton(
    phase: ConnectPhase,
    spinning: Boolean,
    isDarkTheme: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val motion = remember(phase) { isMotionAllowed(context) }
    val showsStop = phase == ConnectPhase.CONNECTED || phase == ConnectPhase.CONNECTING

    val knobColor by animateColorAsState(
        targetValue = when (phase) {
            ConnectPhase.CONNECTED, ConnectPhase.CONNECTING -> colorFabActive
            else -> if (isDarkTheme) colorFabInactiveDark else colorFabInactiveLight
        },
        animationSpec = if (motion) tween(COLOR_MS) else snap(),
        label = "connect-knob",
    )
    val ringColor = if (phase == ConnectPhase.FAILED) colorConnectFailed else BrandAccent
    val sweep = animateFloatAsState(
        targetValue = when (phase) {
            ConnectPhase.IDLE -> 0f
            ConnectPhase.CONNECTING -> RING_CONNECTING
            ConnectPhase.CONNECTED, ConnectPhase.FAILED -> RING_FULL
        },
        animationSpec = if (motion) tween(RING_MS) else snap(),
        label = "connect-ring",
    )

    // 1 = finished (nothing drawn); runs once when a connection the user watched is up.
    val ripple = remember { Animatable(1f) }
    val shake = remember { Animatable(0f) }
    var previous by remember { mutableStateOf(phase) }
    LaunchedEffect(phase) {
        val from = previous
        previous = phase
        // An animation cut short by the next phase must not leave its last frame on screen.
        ripple.snapTo(1f)
        shake.snapTo(0f)
        if (!motion || from != ConnectPhase.CONNECTING) return@LaunchedEffect
        when (phase) {
            ConnectPhase.CONNECTED -> {
                ripple.snapTo(0f)
                ripple.animateTo(1f, tween(RIPPLE_MS))
            }

            ConnectPhase.FAILED -> shake.animateTo(
                targetValue = 0f,
                animationSpec = keyframes {
                    durationMillis = SHAKE_MS
                    -1f at SHAKE_MS / 4
                    1f at SHAKE_MS * 3 / 4
                },
            )

            else -> Unit
        }
    }

    Box(modifier.size(CONNECT_BUTTON_SIZE), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(KNOB_SIZE)) {
            val progress = ripple.value
            if (progress < 1f) {
                drawCircle(
                    color = BrandAccent.copy(alpha = 0.6f * (1f - progress)),
                    radius = size.minDimension / 2 * (1f + 0.6f * progress),
                    style = Stroke(2.dp.toPx()),
                )
            }
        }
        if (phase == ConnectPhase.CONNECTING && spinning && motion) {
            val angle = rememberInfiniteTransition(label = "connect-spin").animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(SPIN_MS, easing = LinearEasing)),
                label = "connect-spin-angle",
            )
            ConnectRing(ringColor, sweep = { sweep.value }, angle = { angle.value })
        } else {
            ConnectRing(ringColor, sweep = { sweep.value }, angle = { 0f })
        }
        FloatingActionButton(
            onClick = onClick,
            modifier = Modifier
                .size(KNOB_SIZE)
                .graphicsLayer { translationX = shake.value * 5.dp.toPx() },
            shape = CircleShape,
            containerColor = knobColor,
            elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp),
        ) {
            Icon(
                painter = painterResource(if (showsStop) R.drawable.ic_stop_24dp else R.drawable.ic_play_24dp),
                contentDescription = stringResource(if (showsStop) R.string.acc_stop else R.string.acc_start),
                tint = Color.White,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun ConnectRing(color: Color, sweep: () -> Float, angle: () -> Float) {
    Canvas(
        Modifier
            .fillMaxSize()
            .graphicsLayer { rotationZ = angle() }
    ) {
        val degrees = sweep()
        if (degrees <= 0f) return@Canvas
        val stroke = RING_STROKE.toPx()
        drawArc(
            color = color,
            startAngle = -90f,
            sweepAngle = degrees,
            useCenter = false,
            topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(size.width - stroke, size.height - stroke),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

private fun isMotionAllowed(context: Context): Boolean {
    val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val animators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        ValueAnimator.areAnimatorsEnabled()
    } else {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
    return ConnectPhasePolicy.motionAllowed(powerSave = power?.isPowerSaveMode == true, animatorsEnabled = animators)
}
