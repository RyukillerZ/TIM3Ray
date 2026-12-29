package com.v2ray.ang.hotspot

import android.annotation.SuppressLint
import android.content.Context

/**
 * A context for the helper process that Android's services accept: they check that the calling package
 * belongs to the calling user, and for the shell user that is com.android.shell, not TIM3Ray.
 * Same approach as Shizzi (MIT, see assets/licenses/hotspot.txt).
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi")
internal object ShellContext {

    const val PACKAGE = "com.android.shell"

    fun ofSystem(): Context {
        val activityThread = Class.forName("android.app.ActivityThread")
        val main = activityThread.getMethod("systemMain").invoke(null)
        return activityThread.getMethod("getSystemContext").invoke(main) as Context
    }

    fun from(context: Context): Context {
        val shell = context.createPackageContext(PACKAGE, 0)
        val field = shell.javaClass.getDeclaredField("mAttributionSource").apply { isAccessible = true }
        val source = checkNotNull(field.get(shell)) { "no attribution source" }
        field.set(shell, source.javaClass.getMethod("withPackageName", String::class.java).invoke(source, PACKAGE))
        return shell
    }
}
