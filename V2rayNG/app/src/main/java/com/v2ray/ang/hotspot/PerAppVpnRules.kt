package com.v2ray.ang.hotspot

/** Per-app VPN and the hotspot: which apps the VPN takes. */
object PerAppVpnRules {

    const val HELPER_PACKAGE = "com.android.shell"

    /**
     * The hotspot helper runs as the shell user. With only chosen apps in the VPN it would be left out
     * and full-VPN hotspot devices would get nothing, so it is added once the user has used that mode.
     * A list of apps kept out of the VPN needs nothing: the helper is not on it.
     */
    fun appsForVpn(apps: Set<String>, isBypassList: Boolean, usesFullVpnHotspot: Boolean): Set<String> =
        if (!isBypassList && usesFullVpnHotspot) apps + HELPER_PACKAGE else apps

    /** Whether a running VPN must restart to take the helper in. */
    fun needsRestart(isPerAppOn: Boolean, apps: Set<String>, isBypassList: Boolean, usesFullVpnHotspot: Boolean): Boolean =
        isPerAppOn && apps.isNotEmpty() && !isBypassList && !usesFullVpnHotspot && HELPER_PACKAGE !in apps
}
