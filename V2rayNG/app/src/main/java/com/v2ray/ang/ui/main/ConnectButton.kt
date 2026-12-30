package com.v2ray.ang.ui.main

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.ui.compose.colorFabActive
import com.v2ray.ang.ui.compose.colorFabInactiveDark
import com.v2ray.ang.ui.compose.colorFabInactiveLight

internal val CONNECT_BUTTON_SIZE = 56.dp
private const val COLOR_MS = 250

/**
 * TIM3Ray: the round connect button. Grey while off and while connecting (the bar says which), teal once
 * connected. Battery: that one short change of colour is all that moves; nothing is redrawn while waiting.
 */
@Composable
internal fun ConnectButton(
    phase: ConnectPhase,
    isDarkTheme: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val showsStop = phase == ConnectPhase.CONNECTED || phase == ConnectPhase.CONNECTING
    val color by animateColorAsState(
        targetValue = when {
            phase == ConnectPhase.CONNECTED -> colorFabActive
            isDarkTheme -> colorFabInactiveDark
            else -> colorFabInactiveLight
        },
        animationSpec = tween(COLOR_MS),
        label = "connect-color",
    )
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier.size(CONNECT_BUTTON_SIZE),
        shape = CircleShape,
        containerColor = color,
    ) {
        Icon(
            painter = painterResource(if (showsStop) R.drawable.ic_stop_24dp else R.drawable.ic_play_24dp),
            contentDescription = stringResource(if (showsStop) R.string.acc_stop else R.string.acc_start),
            tint = Color.White,
            modifier = Modifier.size(24.dp),
        )
    }
}
