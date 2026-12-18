package com.v2ray.ang.ui.server

import com.v2ray.ang.core.ssh.SshLink
import com.v2ray.ang.core.ssh.SshSettings
import com.v2ray.ang.core.ssh.SshTlsMode
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType

/**
 * TIM3Ray: what the SSH editor shows, as typed (uncommitted input). [errors] validates it,
 * [toProfile] turns it into the stored profile and [fill] reads a pasted account or ssh:// link.
 */
data class SshEditorForm(
    val remarks: String = "",
    val host: String = "",
    val port: String = "22",
    val username: String = "",
    val password: String = "",
    val payload: String = "",
    val proxy: String = "",
    val tls: String = SshTlsMode.OFF.value,
    val sni: String = "",
    val udpgw: String = "",
) {
    enum class Field { REMARKS, HOST, PORT, USERNAME, PASSWORD, PROXY, UDPGW }

    fun errors(): Set<Field> {
        val e = HashSet<Field>()
        if (remarks.isBlank()) e += Field.REMARKS
        if (host.isBlank()) e += Field.HOST
        if (!isPort(port)) e += Field.PORT
        if (username.isBlank()) e += Field.USERNAME
        if (password.isEmpty()) e += Field.PASSWORD
        if (proxy.isNotBlank() && proxyParts(proxy) == null) e += Field.PROXY
        if (udpgw.isNotBlank() && !isPortOrOff(udpgw)) e += Field.UDPGW
        return e
    }

    /** The profile to store, keeping [base]'s identity fields (subscription, added time). */
    fun toProfile(base: ProfileItem): ProfileItem = base.copy(
        configType = EConfigType.SSH,
        remarks = remarks.trim(),
        server = host.trim(),
        serverPort = port.trim(),
        username = username.trim(),
        password = password,
        sshPayload = payload.ifEmpty { null },
        sshProxy = proxyParts(proxy)?.let { (h, p) -> "$h:$p" },
        sshTls = SshTlsMode.from(tls).takeIf { it != SshTlsMode.OFF }?.value,
        sshSni = sni.trim().ifEmpty { null },
        // Blank = the default port (7300), stored as null; 0 = UDP off.
        sshUdpgw = udpgw.trim().toIntOrNull()?.takeIf { it in 0..65535 && it != SshSettings.DEFAULT_UDPGW_PORT },
    )

    /**
     * A pasted ssh:// link fills every field; account text (host:port@user:pass and the like)
     * fills server, port, username and password. Null when [text] is neither.
     */
    fun fill(text: String): SshEditorForm? {
        SshLink.parse(text)?.let { parsed ->
            val s = parsed.settings
            return copy(
                remarks = parsed.remarks.ifEmpty { remarks.ifBlank { s.host } },
                host = s.host,
                port = s.port.toString(),
                username = s.username,
                password = s.password,
                payload = s.payload,
                proxy = if (s.hasProxy) "${s.proxyHost}:${s.proxyPort}" else "",
                tls = s.tls.value,
                sni = s.sni,
                udpgw = if (s.udpgwPort == SshSettings.DEFAULT_UDPGW_PORT) "" else s.udpgwPort.toString(),
            )
        }
        val parts = SshLink.parseAccountText(text) ?: return null
        return copy(
            remarks = remarks.ifBlank { parts[0] },
            host = parts[0],
            port = parts[1].trim(),
            username = parts[2],
            password = parts[3],
        )
    }

    companion object {
        fun from(profile: ProfileItem): SshEditorForm = SshEditorForm(
            remarks = profile.remarks,
            host = profile.server.orEmpty(),
            port = profile.serverPort ?: "22",
            username = profile.username.orEmpty(),
            password = profile.password.orEmpty(),
            payload = profile.sshPayload.orEmpty(),
            proxy = profile.sshProxy.orEmpty(),
            tls = SshTlsMode.from(profile.sshTls).value,
            sni = profile.sshSni.orEmpty(),
            udpgw = profile.sshUdpgw?.toString().orEmpty(),
        )

        private fun isPort(s: String): Boolean = s.trim().toIntOrNull()?.let { it in 1..65535 } == true

        private fun isPortOrOff(s: String): Boolean = s.trim().toIntOrNull()?.let { it in 0..65535 } == true

        private fun proxyParts(s: String): Pair<String, Int>? {
            val v = s.trim()
            val c = v.lastIndexOf(':')
            if (c <= 0) return null
            val host = v.substring(0, c).trim()
            val port = v.substring(c + 1).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return if (host.isEmpty()) null else host to port
        }
    }
}
