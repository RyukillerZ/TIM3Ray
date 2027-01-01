package com.v2ray.ang.ui.main

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.ui.compose.pingGoodColor

/** What Battery saver gives and what it costs, before it is turned on. Turning it off asks nothing. */
@Composable
internal fun BatterySaverDialog(isShowingSpeed: Boolean, onTurnOn: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_glow_battery_24dp), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(stringResource(R.string.tim3_tile_battery_saver)) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Points(R.string.tim3_saver_good, pingGoodColor(), listOf(R.string.tim3_saver_good_idle, R.string.tim3_saver_good_pages))
                Points(
                    R.string.tim3_saver_know, MaterialTheme.colorScheme.primary,
                    listOfNotNull(
                        R.string.tim3_saver_know_download,
                        R.string.tim3_saver_know_types,
                        R.string.tim3_saver_know_speed.takeIf { isShowingSpeed },
                        R.string.tim3_saver_know_server,
                    ),
                )
                Text(
                    stringResource(R.string.tim3_saver_stays),
                    Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onTurnOn) { Text(stringResource(R.string.tim3_saver_turn_on)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.tim3_saver_not_now)) } },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

@Composable
private fun Points(@StringRes title: Int, dot: Color, points: List<Int>) {
    Text(
        stringResource(title),
        Modifier.padding(top = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
    )
    points.forEach { point ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.padding(top = 7.dp).size(6.dp).background(dot, CircleShape))
            Text(stringResource(point), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
