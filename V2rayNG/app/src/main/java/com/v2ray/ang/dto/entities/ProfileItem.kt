package com.v2ray.ang.dto.entities

import com.v2ray.ang.AppConfig
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isNotNullEmpty
import com.v2ray.ang.util.Utils

data class ProfileItem(
    val configVersion: Int = 4,
    val configType: EConfigType,
    var subscriptionId: String = "",
    var addedTime: Long = System.currentTimeMillis(),

    var remarks: String = "",
    var description: String? = null,
    var server: String? = null,
    var serverPort: String? = null,

    var password: String? = null,
    var method: String? = null,
    var flow: String? = null,
    var username: String? = null,

    var network: String? = null,
    var headerType: String? = null,
    var host: String? = null,
    var path: String? = null,
    var headers: String? = null,
    var seed: String? = null,
    var kcpMtu: Int? = null,
    var kcpTti: Int? = null,

    var quicSecurity: String? = null,
    var quicKey: String? = null,
    var mode: String? = null,
    var serviceName: String? = null,
    var authority: String? = null,
    var xhttpMode: String? = null,
    var xhttpExtra: String? = null,
    var finalMask: String? = null,

    var security: String? = null,
    var sni: String? = null,
    var alpn: String? = null,
    var fingerPrint: String? = null,
    var insecure: Boolean? = null,
    var echConfigList: String? = null,
    var verifyPeerCertByName: String? = null,
    var pinnedCA256: String? = null,

    var publicKey: String? = null,
    var shortId: String? = null,
    var spiderX: String? = null,
    var mldsa65Verify: String? = null,

    var secretKey: String? = null,
    var preSharedKey: String? = null,
    var localAddress: String? = null,
    var reserved: String? = null,
    var mtu: Int? = null,
    var remoteDNS: String? = null,

    var obfs: String? = null,
    var obfsPassword: String? = null,
    var minPacketSize: String? = null,
    var maxPacketSize: String? = null,
    var portHopping: String? = null,
    var portHoppingInterval: String? = null,
    @Deprecated("Use pinnedCA256")
    var pinSHA256: String? = null,
    var bandwidthDown: String? = null,
    var bandwidthUp: String? = null,

    var policyGroupType: String? = null,
    var policyGroupSubscriptionId: String? = null,
    var policyGroupFilter: String? = null,
    var policyGroupTestOutbounds: Boolean? = null,
    var policyGroupFallbackTag: String? = null,
    @Deprecated("Use proxyChainProfileList")
    var proxyChainProfiles: String? = null,
    var proxyChainProfileList: List<String>? = null,

    var browserDialerMode: String? = null,

    // TIM3Ray SSH profile (configType SSH) only; server/serverPort/username/password hold the account.
    /** HTTP Injector style payload; null or blank = none. */
    var sshPayload: String? = null,
    /** HTTP proxy "host:port" to connect through; null or blank = direct. */
    var sshProxy: String? = null,
    /** [com.v2ray.ang.core.ssh.SshTlsMode] value; null = no TLS. */
    var sshTls: String? = null,
    /** TLS server name; null or blank = the SSH host. */
    var sshSni: String? = null,
    /** badvpn-udpgw port on the SSH server; null or 0 = UDP off. */
    var sshUdpgw: Int? = null,
    /** Private key text (OpenSSH or PEM); null = password login only. Since 1.0.6. */
    var sshPrivateKey: String? = null,
    /** Passphrase of the private key; null = none. */
    var sshKeyPassphrase: String? = null,
    /** SHA-256 fingerprint the server key must have; null = any key. */
    var sshHostKey: String? = null,
) {

    companion object {
        fun create(configType: EConfigType): ProfileItem =
            ProfileItem(configType = configType)
    }

    fun getServerAddressAndPort(): String {
        if (server.isNullOrEmpty() && configType == EConfigType.CUSTOM) {
            return "${AppConfig.LOOPBACK}:${AppConfig.PORT_SOCKS}"
        }
        return "${Utils.getIpv6Address(server)}:$serverPort"
    }

    fun isGeckoObfs(): Boolean =
        obfs.equals("gecko", ignoreCase = true)
            || minPacketSize.isNotNullEmpty()
            || maxPacketSize.isNotNullEmpty()

    /**
     * Dedicated identity for "remove duplicate configurations".
     *
     * Ignores metadata that does not affect connection:
     * - configVersion
     * - subscriptionId
     * - addedTime
     * - remarks
     * - description
     *
     * All other fields, including configType, are included in the comparison.
     *
     * Returns a copy; the caller must not modify it further.
     */
    fun duplicateIdentity(): ProfileItem =
        copy(
            configVersion = 0,
            subscriptionId = "",
            addedTime = 0L,
            remarks = "",
            description = null
        )
}
