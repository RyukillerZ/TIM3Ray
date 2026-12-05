package com.v2ray.ang.core

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.ssh.SshFailure
import com.v2ray.ang.core.ssh.SshSettings
import com.v2ray.ang.core.ssh.SshTunnel
import com.v2ray.ang.core.ssh.SshTunnelException
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.fmt.SshFmt
import com.v2ray.ang.util.LogUtil

/**
 * TIM3Ray: owns the SSH tunnel of the running SSH profile, in the core (daemon) process.
 *
 * [CoreServiceManager] calls [prepare] before building the Xray config (the config points Xray's
 * proxy outbound at the tunnel's loopback SOCKS port) and [stop] with the core. Shared by the VPN,
 * proxy-only and root modes, like the rest of the core lifecycle. A non-SSH profile never creates
 * a tunnel, so VLESS and the other types run exactly as before.
 */
object SshTunnelManager {

    /** Where Xray's SOCKS outbound connects for a running tunnel. */
    data class Endpoint(val port: Int, val user: String, val pass: String)

    /** Lifecycle callbacks for the core; called on a tunnel thread, only for the current tunnel. */
    interface Events {
        fun onReady()
        fun onFailed(message: String)
    }

    private val lock = Any()

    @Volatile
    private var tunnel: SshTunnel? = null

    /**
     * Stops any previous tunnel. For an SSH profile, binds a new tunnel's loopback port (local and
     * quick) and starts its login in the background, then returns true. Throws when the SSH
     * profile is incomplete. Returns false for every other profile type.
     */
    fun prepare(context: Context, profile: ProfileItem, events: Events): Boolean {
        synchronized(lock) {
            stopLocked()
            if (profile.configType != EConfigType.SSH) return false
            val settings = SshFmt.toSettings(profile) ?: error(context.getString(R.string.tim3_ssh_error_incomplete))
            val holder = arrayOfNulls<SshTunnel>(1)
            val created = SshTunnel(settings, ::log, object : SshTunnel.Listener {
                override fun onConnected() {
                    if (holder[0] != null && tunnel === holder[0]) events.onReady()
                }

                override fun onFirstConnectFailed(error: SshTunnelException) {
                    if (holder[0] != null && tunnel === holder[0]) events.onFailed(message(context, error))
                }
            })
            holder[0] = created
            // Current before start(): the login may finish before start() returns.
            tunnel = created
            try {
                created.start()
            } catch (e: Exception) {
                tunnel = null
                created.stop()
                throw e
            }
            return true
        }
    }

    /** Stops the running tunnel, if any. Quick (closes sockets); repeatable. */
    fun stop() {
        synchronized(lock) { stopLocked() }
    }

    private fun stopLocked() {
        tunnel?.stop()
        tunnel = null
    }

    /** The running tunnel's endpoint when it serves exactly [settings]; null otherwise. */
    fun endpointFor(settings: SshSettings): Endpoint? =
        tunnel?.takeIf { it.settings == settings && it.localPort > 0 }?.let { Endpoint(it.localPort, it.socksUser, it.socksPass) }

    /** Message for the start-failure dialog: what went wrong in plain words, then the detail. */
    fun message(context: Context, error: SshTunnelException): String {
        val res = when (error.failure) {
            SshFailure.HOST_NOT_FOUND -> R.string.tim3_ssh_error_host
            SshFailure.CONNECT_FAILED -> R.string.tim3_ssh_error_connect
            SshFailure.TIMEOUT -> R.string.tim3_ssh_error_timeout
            SshFailure.TLS_FAILED -> R.string.tim3_ssh_error_tls
            SshFailure.NO_SSH_REPLY -> R.string.tim3_ssh_error_not_ssh
            SshFailure.HANDSHAKE_FAILED -> R.string.tim3_ssh_error_handshake
            SshFailure.AUTH_FAILED -> R.string.tim3_ssh_error_auth
        }
        return context.getString(res, error.detail)
    }

    private fun log(message: String, error: Throwable?) {
        if (error != null) {
            LogUtil.w(AppConfig.TAG, "$message (component=tim3-ssh)", error)
        } else {
            LogUtil.i(AppConfig.TAG, "$message (component=tim3-ssh)")
        }
    }
}
