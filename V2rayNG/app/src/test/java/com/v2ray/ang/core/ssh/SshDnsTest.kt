package com.v2ray.ang.core.ssh

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SshDnsTest {

    @Test
    fun plainIps_goOverTcp() {
        assertEquals("tcp://1.1.1.1:53", SshDns.toTcp("1.1.1.1"))
        assertEquals("tcp://8.8.8.8:5353", SshDns.toTcp(" 8.8.8.8:5353 "))
        assertEquals("tcp://[2606:4700:4700::1111]:53", SshDns.toTcp("2606:4700:4700::1111"))
        assertEquals("tcp://[2606:4700:4700::1111]:53", SshDns.toTcp("[2606:4700:4700::1111]"))
        assertEquals("tcp://[2606:4700:4700::1111]:853", SshDns.toTcp("[2606:4700:4700::1111]:853"))
    }

    @Test
    fun otherForms_unchanged() {
        listOf(
            "https://cloudflare-dns.com/dns-query", "tcp://1.1.1.1:53", "tcp+local://8.8.8.8",
            "quic+local://dns.adguard.com", "localhost", "fakedns",
        ).forEach { assertEquals(it, SshDns.toTcp(it)) }
    }
}
