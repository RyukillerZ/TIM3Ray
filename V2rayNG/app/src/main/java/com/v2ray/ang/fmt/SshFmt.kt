package com.v2ray.ang.fmt

import com.v2ray.ang.core.ssh.SshLink
import com.v2ray.ang.core.ssh.SshSettings
import com.v2ray.ang.core.ssh.SshTlsMode
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType

/** TIM3Ray: SSH profiles <-> ssh:// links and the tunnel's [SshSettings]. */
object SshFmt {

    fun parse(str: String): ProfileItem? {
        val parsed = SshLink.parse(str) ?: return null
        return fromSettings(parsed.settings, parsed.remarks.ifEmpty { parsed.settings.host })
    }

    fun toUri(config: ProfileItem): String {
        val settings = toSettings(config) ?: return ""
        // The scheme is added by AngConfigManager.shareConfig, like the other formats.
        return SshLink.format(settings, config.remarks).removePrefix(SshLink.SCHEME)
    }

    fun fromSettings(settings: SshSettings, remarks: String): ProfileItem =
        ProfileItem.create(EConfigType.SSH).apply {
            this.remarks = remarks
            server = settings.host
            serverPort = settings.port.toString()
            username = settings.username
            password = settings.password
            sshPayload = settings.payload.ifEmpty { null }
            sshProxy = if (settings.hasProxy) "${settings.proxyHost}:${settings.proxyPort}" else null
            sshTls = settings.tls.takeIf { it != SshTlsMode.OFF }?.value
            sshSni = settings.sni.ifBlank { null }
            // null = the default port (7300); 0 = UDP off.
            sshUdpgw = settings.udpgwPort.takeIf { it != SshSettings.DEFAULT_UDPGW_PORT }
            sshPrivateKey = settings.privateKey.ifBlank { null }
            sshKeyPassphrase = settings.keyPassphrase.ifEmpty { null }
            sshHostKey = settings.hostKey.ifBlank { null }
        }

    /** The tunnel settings of an SSH profile; null when it is not one or is incomplete. */
    fun toSettings(config: ProfileItem): SshSettings? {
        if (config.configType != EConfigType.SSH) return null
        val host = config.server?.trim().orEmpty()
        val port = config.serverPort?.trim()?.toIntOrNull() ?: return null
        if (host.isEmpty() || port !in 1..65535) return null
        val proxy = config.sshProxy?.trim().orEmpty()
        val proxyColon = proxy.lastIndexOf(':')
        val proxyHost = if (proxyColon > 0) proxy.substring(0, proxyColon).trim().removePrefix("[").removeSuffix("]") else ""
        val proxyPort = if (proxyColon > 0) proxy.substring(proxyColon + 1).trim().toIntOrNull() ?: 0 else 0
        return SshSettings(
            host = host,
            port = port,
            username = config.username.orEmpty(),
            password = config.password.orEmpty(),
            proxyHost = proxyHost,
            proxyPort = proxyPort,
            payload = config.sshPayload.orEmpty(),
            tls = SshTlsMode.from(config.sshTls),
            sni = config.sshSni.orEmpty(),
            // 1.0.1 stored null for a blank field (UDP off); since 1.0.2 null means port 7300.
            udpgwPort = SshSettings.resolveUdpgw(config.sshUdpgw),
            privateKey = config.sshPrivateKey.orEmpty(),
            keyPassphrase = config.sshKeyPassphrase.orEmpty(),
            hostKey = config.sshHostKey.orEmpty(),
        )
    }
}
