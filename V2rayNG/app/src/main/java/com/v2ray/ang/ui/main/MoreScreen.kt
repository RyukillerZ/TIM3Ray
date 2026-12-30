package com.v2ray.ang.ui.main

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.Brand
import com.v2ray.ang.R
import com.v2ray.ang.ui.compose.AppTopBar
import com.v2ray.ang.ui.compose.PreferenceGroupHeader
import com.v2ray.ang.ui.compose.SettingsMenuItem

enum class MainDestination(@DrawableRes val iconRes: Int, @StringRes val labelRes: Int) {
    Subscriptions(R.drawable.ic_subscriptions_24dp, R.string.title_sub_setting),
    PerAppProxy(R.drawable.ic_per_apps_24dp, R.string.per_app_proxy_settings),
    Routing(R.drawable.ic_routing_24dp, R.string.routing_settings_title),
    AutoSwitch(R.drawable.ic_glow_switch_24dp, R.string.tim3_title_auto_switch),
    Hotspot(R.drawable.ic_share_24dp, R.string.title_tim3_hotspot),
    UserAssets(R.drawable.ic_file_24dp, R.string.title_user_asset_setting),
    Settings(R.drawable.ic_settings_24dp, R.string.title_settings),
    Promotion(R.drawable.ic_promotion_24dp, R.string.title_pref_promotion),
    Logcat(R.drawable.ic_logcat_24dp, R.string.title_logcat),
    CheckUpdate(R.drawable.ic_check_update_24dp, R.string.update_check_for_update),
    BackupRestore(R.drawable.ic_restore_24dp, R.string.title_configuration_backup_restore),
    About(R.drawable.ic_about_24dp, R.string.title_about)
}

/** The More screen's groups, in order. The proxy hotspot (Hotspot mode) is on the Hotspot screen. */
internal fun moreGroups(showLogcat: Boolean, hasPromotion: Boolean): List<Pair<Int, List<MainDestination>>> = listOf(
    R.string.tim3_more_connection to listOf(
        MainDestination.Settings,
        MainDestination.PerAppProxy,
        MainDestination.Routing,
        MainDestination.AutoSwitch,
    ),
    R.string.tim3_more_configs to listOf(
        MainDestination.Subscriptions,
        MainDestination.UserAssets,
        MainDestination.BackupRestore,
    ),
    R.string.tim3_more_app to listOfNotNull(
        // TIM3Ray: promotion item only when Brand.PROMOTION_URL is set
        MainDestination.Promotion.takeIf { hasPromotion },
        // TIM3Ray: Logcat stays hidden from users; admin mode (7 taps on the version in About) shows it.
        MainDestination.Logcat.takeIf { showLogcat },
        MainDestination.CheckUpdate,
        MainDestination.About,
    ),
)

/** TIM3Ray: everything that is not used every day. */
@Composable
internal fun MoreScreen(showLogcat: Boolean, onNavigate: (MainDestination) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        AppTopBar(title = stringResource(R.string.tim3_tab_more), onBackClick = {}, navigationIcon = {})
        Column(Modifier.verticalScroll(rememberScrollState())) {
            moreGroups(showLogcat, Brand.PROMOTION_URL.isNotBlank()).forEach { (title, items) ->
                PreferenceGroupHeader(stringResource(title))
                items.forEach { item ->
                    SettingsMenuItem(
                        icon = painterResource(item.iconRes),
                        title = stringResource(item.labelRes),
                        onClick = { onNavigate(item) },
                    )
                }
            }
        }
    }
}
