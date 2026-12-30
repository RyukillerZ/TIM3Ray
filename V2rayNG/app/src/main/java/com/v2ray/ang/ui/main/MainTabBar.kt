package com.v2ray.ang.ui.main

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.ui.compose.drawGlow
import com.v2ray.ang.ui.compose.glowColors

/** TIM3Ray: the four parts of the main screen. */
enum class MainTab(@DrawableRes val iconRes: Int, @StringRes val labelRes: Int) {
    HOME(R.drawable.ic_glow_home_24dp, R.string.tim3_tab_home),
    CONFIG(R.drawable.ic_glow_config_24dp, R.string.title_server),
    HOTSPOT(R.drawable.ic_glow_hotspot_24dp, R.string.tim3_tab_hotspot),
    MORE(R.drawable.ic_glow_more_24dp, R.string.tim3_tab_more),
}

@Composable
internal fun MainTabBar(selected: MainTab, onSelect: (MainTab) -> Unit, modifier: Modifier = Modifier) {
    val light = glowColors().light
    Row(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding()
            .padding(horizontal = 12.dp)
            .heightIn(min = 64.dp)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MainTab.entries.forEach { tab ->
            val isSelected = tab == selected
            val color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            Column(
                Modifier
                    .weight(1f)
                    .selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(tab) })
                    .drawWithCache {
                        val middle = Offset(size.width / 2, size.height * 0.42f)
                        val radius = 38.dp.toPx()
                        val glow = Brush.radialGradient(
                            0f to light.copy(alpha = 0.30f),
                            1f to light.copy(alpha = 0f),
                            center = middle,
                            radius = radius,
                        )
                        onDrawBehind { if (isSelected) drawGlow(glow, middle, radius, flatten = size.height * 0.41f / radius) }
                    }
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(painterResource(tab.iconRes), contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
                Spacer(Modifier.height(4.dp))
                Text(stringResource(tab.labelRes), style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
            }
        }
    }
}
