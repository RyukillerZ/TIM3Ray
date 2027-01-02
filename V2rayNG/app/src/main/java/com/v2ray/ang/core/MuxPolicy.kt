package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.NetworkType

/** How app connections share connections to the server; the values of the core's "mux" block. */
internal data class MuxChoice(val concurrency: Int, val xudpConcurrency: Int, val quic: String?)

/**
 * TIM3Ray Battery saver: app connections share a few connections to the server, so that silent ones do not each
 * wake the phone's radio. It is the same mux the user can set in Settings, with values that were measured;
 * the user's own values are kept and count again when the saver is off.
 */
internal object MuxPolicy {

    /** Eight to a connection: two or four saved no more, 32 was slower on a weak line. */
    val SAVER = MuxChoice(concurrency = 8, xudpConcurrency = AppConfig.DEFAULT_MUX_XUDP_CONCURRENCY.toInt(), quic = "reject")

    /** Protocols the core can share connections for. Others, such as SSH, carry everything in one already or cannot. */
    fun canShare(type: EConfigType?, network: String?): Boolean =
        (type == EConfigType.VLESS || type == EConfigType.VMESS) && network != NetworkType.XHTTP.type

    /** A VLESS flow (Vision) needs a connection for each app connection, so the saver would change nothing useful. */
    fun saverHelps(type: EConfigType?, network: String?, flow: String?): Boolean =
        // A group or chain is run as its member configs, each with its own sharing: take it as useful.
        type == EConfigType.POLICYGROUP || type == EConfigType.PROXYCHAIN ||
            canShare(type, network) && (type != EConfigType.VLESS || flow.isNullOrEmpty())

    /**
     * What a config is run with, or null for no sharing.
     * @param isShareable the config's protocol and transport allow sharing at all
     * @param own the user's own choice in Settings, or null when switched off there
     */
    fun choose(isShareable: Boolean, hasFlow: Boolean, isSaverOn: Boolean, own: MuxChoice?): MuxChoice? = when {
        !isShareable -> null
        isSaverOn && !hasFlow -> SAVER
        hasFlow -> own?.copy(concurrency = -1)
        else -> own
    }
}
