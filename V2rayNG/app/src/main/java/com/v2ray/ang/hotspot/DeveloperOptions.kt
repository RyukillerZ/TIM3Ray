package com.v2ray.ang.hotspot

/** Whether Android's Developer options still have to be turned on, as far as an app can tell. */
object DeveloperOptions {

    /** From Android 17 on every app may read 0 for this setting, see [DebugSwitch]. */
    private const val HIDDEN_SINCE_SDK = 37

    /**
     * @param screen the activity Android opens for its Developer options, null if unknown.
     * @param setting `development_settings_enabled`, null if it was never set.
     */
    fun isOff(screen: String?, setting: Int?, sdk: Int): Boolean = when {
        // Android's Settings swap the screen for one that only says to turn them on first.
        screen != null && screen.endsWith("DisabledActivity") -> true
        sdk >= HIDDEN_SINCE_SDK -> false
        else -> setting == 0
    }
}
