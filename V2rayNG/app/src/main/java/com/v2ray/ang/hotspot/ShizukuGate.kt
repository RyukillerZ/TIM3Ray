package com.v2ray.ang.hotspot

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import rikka.shizuku.Shizuku

enum class ShizukuState { NOT_INSTALLED, NOT_RUNNING, NOT_ALLOWED, READY }

/** Shizuku, the app that starts the hotspot helper with the shell user's rights. */
object ShizukuGate {

    private const val MANAGER = "moe.shizuku.privileged.api"
    private const val SITE = "https://shizuku.rikka.app/"
    private const val REQUEST_CODE = 4119

    /** The state now and on every change, for as long as it is collected. No polling. */
    fun states(context: Context): Flow<ShizukuState> = callbackFlow {
        val received = Shizuku.OnBinderReceivedListener { trySend(current(context)) }
        val dead = Shizuku.OnBinderDeadListener { trySend(current(context)) }
        val answered = Shizuku.OnRequestPermissionResultListener { _, _ -> trySend(current(context)) }
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(answered)
        trySend(current(context))
        awaitClose {
            Shizuku.removeBinderReceivedListener(received)
            Shizuku.removeBinderDeadListener(dead)
            Shizuku.removeRequestPermissionResultListener(answered)
        }
    }.distinctUntilChanged()

    fun current(context: Context): ShizukuState = when {
        !isRunning() -> if (isInstalled(context)) ShizukuState.NOT_RUNNING else ShizukuState.NOT_INSTALLED
        !isAllowed() -> ShizukuState.NOT_ALLOWED
        else -> ShizukuState.READY
    }

    /** The next step towards READY: get Shizuku, start it, or allow TIM3Ray. */
    fun resolve(context: Context) {
        when (current(context)) {
            ShizukuState.NOT_INSTALLED -> open(context, Intent(Intent.ACTION_VIEW, SITE.toUri()))
            ShizukuState.NOT_RUNNING -> open(context, context.packageManager.getLaunchIntentForPackage(MANAGER))
            // Shizuku asks at most twice; after a permanent refusal only its own screen can allow it.
            ShizukuState.NOT_ALLOWED ->
                if (Shizuku.shouldShowRequestPermissionRationale()) {
                    open(context, context.packageManager.getLaunchIntentForPackage(MANAGER))
                } else {
                    Shizuku.requestPermission(REQUEST_CODE)
                }

            ShizukuState.READY -> Unit
        }
    }

    private fun isRunning() = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)

    private fun isAllowed() =
        runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    private fun isInstalled(context: Context) =
        runCatching { context.packageManager.getPackageInfo(MANAGER, 0) }.isSuccess

    private fun open(context: Context, intent: Intent?) {
        try {
            context.startActivity(checkNotNull(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "Hotspot: could not open Shizuku (component=tim3-tether)", e)
        }
    }
}
