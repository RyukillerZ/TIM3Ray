package com.v2ray.ang.ui.main

/**
 * TIM3Ray: turns a failed start into text the user can read in full and copy to support.
 * A toast cuts a long core error off; this keeps every line of it.
 */
object StartFailureReport {

    /**
     * @param message error reported by the service; blank or null means no detail is known
     * @return the report, or null when there is no detail worth a dialog
     */
    fun build(
        message: String?,
        appVersion: String,
        distribution: String,
        androidRelease: String,
        sdkInt: Int,
        device: String,
    ): String? {
        val detail = message?.trim().orEmpty()
        if (detail.isEmpty()) return null
        return "TIM3Ray $appVersion ($distribution), Android $androidRelease (API $sdkInt), $device\n\n$detail"
    }
}
