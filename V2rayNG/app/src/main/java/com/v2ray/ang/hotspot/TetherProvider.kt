package com.v2ray.ang.hotspot

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.util.LogUtil

/**
 * Receives the hotspot helper's binder from the shell process started by the embedded starter.
 * Exported so the shell (uid 2000) can reach it, but every call is refused unless it really comes
 * from the shell or the system.
 */
class TetherProvider : ContentProvider() {

    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != BinderHandover.METHOD_PUBLISH) return null
        val uid = Binder.getCallingUid()
        if (uid != SHELL_UID && uid != ROOT_UID && uid != SYSTEM_UID) {
            LogUtil.e(AppConfig.TAG, "Hotspot: refused publish from uid $uid (component=tim3-tether)")
            return Bundle().apply { putBoolean(BinderHandover.KEY_ACCEPTED, false) }
        }
        val binder = extras?.getBinder(BinderHandover.KEY_BINDER)
        if (binder == null) {
            return Bundle().apply { putBoolean(BinderHandover.KEY_ACCEPTED, false) }
        }
        EmbeddedHelper.deliver(binder)
        return Bundle().apply {
            putBoolean(BinderHandover.KEY_ACCEPTED, true)
            putInt(BinderHandover.KEY_VERSION, BuildConfig.VERSION_CODE)
        }
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int = 0

    private companion object {
        const val SHELL_UID = 2000
        const val ROOT_UID = 0
        const val SYSTEM_UID = 1000
    }
}
