package com.v2ray.ang.core.ssh

/**
 * TIM3Ray SSH tunnel: where TLS sits relative to the payload.
 *
 * - [OFF]: plain TCP (direct or to the HTTP proxy).
 * - [BEFORE_PAYLOAD]: TLS first (stunnel / "SSL" mode), then the payload inside TLS.
 * - [AFTER_PAYLOAD]: payload first (e.g. CONNECT through an HTTP proxy), then TLS inside it.
 */
enum class SshTlsMode(val value: String) {
    OFF("off"),
    BEFORE_PAYLOAD("tls"),
    AFTER_PAYLOAD("payload-tls");

    companion object {
        fun from(value: String?): SshTlsMode = entries.firstOrNull { it.value == value } ?: OFF
    }
}

/**
 * One SSH account as the tunnel uses it (the user's own server, HTTP Injector style).
 *
 * The engine under core/ssh has no Android dependency, so it can be tested on a plain JVM
 * against a real SSH server. [toString] never contains the password.
 */
data class SshSettings(
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    /** HTTP proxy (or "bug host") to connect to instead of the SSH server; blank = direct. */
    val proxyHost: String = "",
    val proxyPort: Int = 0,
    /** HTTP Injector style payload with [crlf], [split], [host] ... placeholders; blank = none. */
    val payload: String = "",
    val tls: SshTlsMode = SshTlsMode.OFF,
    /** TLS server name; blank = the SSH host. */
    val sni: String = "",
    /** badvpn-udpgw port on the SSH server (UDP for calls and games); 0 = UDP off. */
    val udpgwPort: Int = 0,
) {
    val hasProxy: Boolean get() = proxyHost.isNotBlank() && proxyPort in 1..65535

    /** The payload actually sent: the user's, or a plain CONNECT when an HTTP proxy is set without one. */
    fun effectivePayload(): String = when {
        payload.isNotBlank() -> payload
        hasProxy -> SshPayload.DEFAULT_PROXY_PAYLOAD
        else -> ""
    }

    /** TLS server name actually sent. */
    fun effectiveSni(): String = sni.trim().ifEmpty { host }

    override fun toString(): String =
        "SshSettings(host=$host, port=$port, user=$username, proxy=${if (hasProxy) "$proxyHost:$proxyPort" else "none"}, " +
            "payload=${if (payload.isBlank()) "none" else "${payload.length} chars"}, tls=${tls.value}, udpgw=$udpgwPort)"
}
