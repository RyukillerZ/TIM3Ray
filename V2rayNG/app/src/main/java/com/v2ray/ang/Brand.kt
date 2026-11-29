package com.v2ray.ang

/**
 * TIM3Ray branding — the one file to edit for links and brand text in code.
 *
 * Other brand knobs (see BRANDING.md at the repo root):
 *  - App name / notification text: res/values/strings.xml (app_name, notification_channel_service)
 *  - Icon: res/mipmap-* (ic_launcher, ic_launcher_round) and res/drawable/ic_stat_name.xml (status bar)
 *  - Colours: ui/compose/Theme.kt (BrandAccent and the colour schemes)
 */
object Brand {
    /** GitHub "owner/repo" of this fork. Used for update checks and the source link (GPL-3.0 requires offering source). */
    const val REPO = "RyukillerZ/TIM3Ray"

    /** Support channel shown in About (Telegram, WhatsApp link, etc). Leave empty to hide the item. */
    const val SUPPORT_URL = ""

    /** Upstream project this app is based on — keep for GPL attribution. */
    const val UPSTREAM_URL = "https://github.com/2dust/v2rayNG"

    /** Promotion link in the side menu. Leave empty to hide the menu item. */
    const val PROMOTION_URL = ""

    /** Custom URL scheme for one-tap import links, e.g. tim3ray://install-sub?url=...&connect=1 */
    const val URL_SCHEME = "tim3ray"
}
