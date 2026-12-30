package com.v2ray.ang.hotspot

import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi

/**
 * The entry point the embedded starter (libtim3starter.so) launches with app_process, as the shell
 * user. It builds the hotspot helper and hands its binder to the app, then stays alive. The helper's
 * own start()/callback death-link (see [TetherHelper]) makes it exit when the app goes away.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU) // only TetherService starts it, which checks
object BootstrapMain {

    private const val TAG = HELPER_LOG_TAG

    @JvmStatic
    fun main(args: Array<String>) {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
        try {
            val helper = TetherHelper() // builds its own shell context
            helper.markBuiltIn()
            val appPackage = args.firstOrNull { it.startsWith("--pkg=") }?.removePrefix("--pkg=")
                ?: "my.tim3.ray"
            val version = args.firstOrNull { it.startsWith("--v=") }?.removePrefix("--v=")?.toIntOrNull() ?: 0
            val accepted = BinderHandover.sendToApp(appPackage, version, helper.asBinder())
            Log.i(TAG, "handover to $appPackage accepted=$accepted")
            if (!accepted) {
                helper.destroy()
                return
            }
        } catch (t: Throwable) {
            Log.e(TAG, "bootstrap failed", t)
            return
        }
        Looper.loop()
    }
}
