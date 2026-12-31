package com.v2ray.ang.hotspot

import android.content.Context
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.util.Log

/**
 * Runs in the shell helper process. Hands the helper's binder to the app's [TetherProvider] through
 * the system's getContentProviderExternal + IContentProvider.call, the same path Shizuku/RLight use.
 * Shell uid is not under the hidden-API block, so plain reflection works here.
 */
internal object BinderHandover {

    const val KEY_BINDER = "binder"
    const val KEY_VERSION = "version"
    const val KEY_ACCEPTED = "accepted"
    const val METHOD_PUBLISH = "publish"
    const val SHELL_PACKAGE = "com.android.shell"
    private const val TAG = HELPER_LOG_TAG

    /** @return true when the app accepted the binder. */
    fun sendToApp(appPackage: String, versionCode: Int, binder: IBinder): Boolean {
        val authority = "$appPackage.tim3tether"
        val userId = Process.myUid() / 100000
        val activityManager = Class.forName("android.app.ActivityManager")
            .getMethod("getService").invoke(null)
        val iActivityManager = Class.forName("android.app.IActivityManager")
        val token = Binder()
        val holder = iActivityManager.getMethod(
            "getContentProviderExternal", String::class.java, Int::class.javaPrimitiveType, IBinder::class.java, String::class.java
        ).invoke(activityManager, authority, userId, token, "TIM3Shell") ?: run {
            Log.e(TAG, "getContentProviderExternal returned null for $authority")
            return false
        }
        try {
            val provider = holder.javaClass.getField("provider").get(holder)
            val extras = Bundle().apply {
                putBinder(KEY_BINDER, binder)
                putInt(KEY_VERSION, versionCode)
            }
            val reply = callProvider(provider, authority, extras)
            return reply != null && reply.getBoolean(KEY_ACCEPTED) && reply.getInt(KEY_VERSION) == versionCode
        } finally {
            runCatching {
                iActivityManager.getMethod(
                    "removeContentProviderExternalAsUser", String::class.java, IBinder::class.java, Int::class.javaPrimitiveType
                ).invoke(activityManager, authority, token, userId)
            }
        }
    }

    private fun callProvider(provider: Any, authority: String, extras: Bundle): Bundle? {
        val iContentProvider = Class.forName("android.content.IContentProvider")
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                val sourceClass = Class.forName("android.content.AttributionSource")
                val builder = Class.forName("android.content.AttributionSource\$Builder")
                    .getConstructor(Int::class.javaPrimitiveType).newInstance(Process.myUid())
                builder.javaClass.getMethod("setPackageName", String::class.java).invoke(builder, SHELL_PACKAGE)
                val source = builder.javaClass.getMethod("build").invoke(builder)
                iContentProvider.getMethod(
                    "call", sourceClass, String::class.java, String::class.java, String::class.java, Bundle::class.java
                ).invoke(provider, source, authority, METHOD_PUBLISH, null, extras) as? Bundle
            }
            // Android 11: package, feature, authority, method, argument
            else -> iContentProvider.getMethod(
                "call", String::class.java, String::class.java, String::class.java, String::class.java, String::class.java,
                Bundle::class.java
            ).invoke(provider, SHELL_PACKAGE, null, authority, METHOD_PUBLISH, null, extras) as? Bundle
        }
    }
}
