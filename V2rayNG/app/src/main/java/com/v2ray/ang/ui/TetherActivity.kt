package com.v2ray.ang.ui

import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.R
import com.v2ray.ang.ui.base.BaseComponentActivity

/** TIM3Ray "Hotspot without setup" as a screen of its own; the main screen's Hotspot tab shows the same. */
class TetherActivity : BaseComponentActivity() {

    private val viewModel: TetherViewModel by viewModels()

    @Composable
    override fun ScreenContent() {
        TetherRoute(
            viewModel = viewModel,
            title = stringResource(R.string.tim3_tether_title),
            onBackClick = { finish() },
        )
    }
}
