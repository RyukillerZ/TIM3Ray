package com.v2ray.ang.core

/**
 * TIM3Ray SSH: when the core tells the UI that a start succeeded or failed. Pure, so the
 * decisions have JVM tests; [CoreServiceManager] acts on them.
 */
internal object SshStartReport {

    /** launchCore reports START_SUCCESS itself only for a first start of a non-SSH profile. */
    fun successWhenCoreStarts(isReload: Boolean, isSsh: Boolean): Boolean = !isReload && !isSsh

    /** An SSH start reports START_SUCCESS when the first login succeeds; a reload reports nothing. */
    fun successWhenLoggedIn(isReload: Boolean): Boolean = !isReload

    /**
     * A failed first login shows the start-failure dialog and stops the service, unless this was a
     * reload (the tunnel reconnects on demand) or the user already stopped the service.
     */
    fun failWhenLoginFails(isReload: Boolean, serviceActive: Boolean): Boolean = !isReload && serviceActive

    /** Run mode for logs: VPN when the core has a tun descriptor, else root or proxy-only. */
    fun runMode(hasVpnInterface: Boolean, rootMode: Boolean): String = when {
        hasVpnInterface -> "vpn"
        rootMode -> "root"
        else -> "proxy-only"
    }
}
