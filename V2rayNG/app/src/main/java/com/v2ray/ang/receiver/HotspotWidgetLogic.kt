package com.v2ray.ang.receiver

/** What one tap on the Hotspot widget does. Pure, so it is tested on the JVM. */
object HotspotWidgetLogic {

    enum class Action {
        /** Sharing just turned on and the VPN is off: connect so there is something to share. */
        START_VPN,

        /** The VPN is running: restart it so the proxy listens on (or leaves) the hotspot address. */
        RESTART_VPN,

        /** Sharing turned off while the VPN is off: nothing to apply. */
        NONE,
    }

    data class Step(val sharing: Boolean, val action: Action)

    fun onTap(sharing: Boolean, vpnRunning: Boolean): Step {
        val next = !sharing
        val action = when {
            vpnRunning -> Action.RESTART_VPN
            next -> Action.START_VPN
            else -> Action.NONE
        }
        return Step(next, action)
    }
}
