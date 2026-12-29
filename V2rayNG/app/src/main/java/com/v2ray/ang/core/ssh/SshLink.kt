package com.v2ray.ang.core.ssh

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * TIM3Ray share link for an SSH account, and the plain account text that sellers send.
 *
 * Link: `ssh://user:pass@host:port?payload=..&proxy=host:port&tls=tls|payload-tls&sni=..&udpgw=7300#name`
 * plus `key=` (private key), `keypass=` (its passphrase) and `hostkey=` (server key fingerprint) since 1.0.6
 * (every value URL-encoded; IPv6 hosts in brackets). Pure JVM so it is unit-tested directly.
 * Since 1.0.2 a link without `udpgw` means port 7300 and `udpgw=0` means UDP off.
 */
object SshLink {
    const val SCHEME = "ssh://"

    class Parsed(val settings: SshSettings, val remarks: String)

    fun format(settings: SshSettings, remarks: String): String {
        val query = ArrayList<String>()
        if (settings.payload.isNotEmpty()) query += "payload=${enc(settings.payload)}"
        if (settings.hasProxy) query += "proxy=${enc(SshPayload.hostPort(settings.proxyHost, settings.proxyPort))}"
        if (settings.tls != SshTlsMode.OFF) query += "tls=${settings.tls.value}"
        if (settings.sni.isNotBlank()) query += "sni=${enc(settings.sni)}"
        if (settings.udpgwPort != SshSettings.DEFAULT_UDPGW_PORT) query += "udpgw=${settings.udpgwPort.coerceIn(0, 65535)}"
        if (settings.hasPrivateKey) query += "key=${enc(SshPrivateKeyText.clean(settings.privateKey))}"
        if (settings.keyPassphrase.isNotEmpty()) query += "keypass=${enc(settings.keyPassphrase)}"
        if (settings.hostKey.isNotBlank()) query += "hostkey=${enc(settings.hostKey.trim())}"
        val auth = "${enc(settings.username)}:${enc(settings.password)}"
        val host = if (settings.host.contains(':')) "[${settings.host}]" else settings.host
        val q = if (query.isEmpty()) "" else "?" + query.joinToString("&")
        val name = if (remarks.isEmpty()) "" else "#" + enc(remarks)
        return "$SCHEME$auth@$host:${settings.port}$q$name"
    }

    /** Parses a link; null when it is not a usable SSH link. */
    fun parse(link: String): Parsed? {
        val text = link.trim()
        if (!text.startsWith(SCHEME, ignoreCase = true)) return null
        var rest = text.substring(SCHEME.length)
        var remarks = ""
        rest.indexOf('#').takeIf { it >= 0 }?.let {
            remarks = dec(rest.substring(it + 1))
            rest = rest.substring(0, it)
        }
        val params = HashMap<String, String>()
        rest.indexOf('?').takeIf { it >= 0 }?.let { q ->
            rest.substring(q + 1).split('&').filter { it.isNotEmpty() }.forEach { pair ->
                val eq = pair.indexOf('=')
                if (eq > 0) params[pair.substring(0, eq).lowercase()] = dec(pair.substring(eq + 1))
            }
            rest = rest.substring(0, q)
        }
        rest = rest.trimEnd('/')
        val at = rest.lastIndexOf('@')
        if (at <= 0) return null
        val userInfo = rest.substring(0, at)
        val colon = userInfo.indexOf(':')
        if (colon <= 0) return null
        val (host, port) = splitHostPort(rest.substring(at + 1)) ?: return null
        val (proxyHost, proxyPort) = params["proxy"]?.let { splitHostPort(it) } ?: ("" to 0)
        val settings = SshSettings(
            host = host,
            port = port,
            username = dec(userInfo.substring(0, colon)),
            password = dec(userInfo.substring(colon + 1)),
            proxyHost = proxyHost,
            proxyPort = proxyPort,
            payload = params["payload"].orEmpty(),
            tls = SshTlsMode.from(params["tls"]),
            sni = params["sni"].orEmpty(),
            udpgwPort = SshSettings.resolveUdpgw(params["udpgw"]?.trim()?.toIntOrNull()),
            privateKey = params["key"].orEmpty(),
            keyPassphrase = params["keypass"].orEmpty(),
            hostKey = params["hostkey"].orEmpty(),
        )
        return Parsed(settings, remarks)
    }

    /**
     * Account details pasted as sellers write them: `host:port@user:pass`, `user:pass@host:port` or
     * `host:port:user:pass`. Returns (host, port, user, pass) or null.
     */
    fun parseAccountText(text: String): List<String>? {
        val t = text.trim().removePrefix(SCHEME)
        val at = t.lastIndexOf('@')
        if (at > 0) {
            val left = t.substring(0, at).split(':', limit = 2)
            val right = t.substring(at + 1).split(':', limit = 2)
            if (left.size == 2 && right.size == 2) {
                if (isPort(left[1])) return listOf(left[0], left[1], right[0], right[1])
                if (isPort(right[1])) return listOf(right[0], right[1], left[0], left[1])
            }
            return null
        }
        val parts = t.split(':', limit = 4)
        if (parts.size == 4 && isPort(parts[1]) && parts[0].isNotEmpty()) return parts
        return null
    }

    private fun isPort(s: String): Boolean = s.trim().toIntOrNull()?.let { it in 1..65535 } == true

    private fun splitHostPort(value: String): Pair<String, Int>? {
        val v = value.trim()
        val host: String
        val portText: String
        if (v.startsWith("[")) {
            val end = v.indexOf(']')
            if (end < 0 || end + 1 >= v.length || v[end + 1] != ':') return null
            host = v.substring(1, end)
            portText = v.substring(end + 2)
        } else {
            val c = v.lastIndexOf(':')
            if (c <= 0) return null
            host = v.substring(0, c)
            portText = v.substring(c + 1)
        }
        val port = portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        if (host.isBlank()) return null
        return host to port
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun dec(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (_: IllegalArgumentException) {
        s
    }
}
