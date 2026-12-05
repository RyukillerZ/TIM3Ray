package com.v2ray.ang.core.ssh

/**
 * SSH forwards TCP only; UDP needs udpgw on the server, which many accounts lack. So with an SSH
 * profile, Xray's remote DNS servers given as a plain IP are asked over TCP instead of UDP
 * ("1.1.1.1" -> "tcp://1.1.1.1:53"). DoH, DoT, "tcp://", "+local", "localhost" and "fakedns"
 * entries are left as they are. Domestic (direct) DNS does not go through SSH and is untouched.
 */
object SshDns {
    private val ipv4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private val ipv4Port = Regex("""\d{1,3}(\.\d{1,3}){3}:\d{1,5}""")

    fun toTcp(address: String): String {
        val a = address.trim()
        return when {
            a.contains("://") -> a
            a.matches(ipv4) -> "tcp://$a:53"
            a.matches(ipv4Port) -> "tcp://$a"
            a.startsWith("[") && a.contains("]:") -> "tcp://$a"
            a.startsWith("[") && a.endsWith("]") -> "tcp://$a:53"
            a.count { it == ':' } >= 2 && a.all { it.isLetterOrDigit() || it == ':' || it == '.' } -> "tcp://[$a]:53"
            else -> a
        }
    }
}
