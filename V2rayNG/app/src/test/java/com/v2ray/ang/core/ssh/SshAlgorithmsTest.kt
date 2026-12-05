package com.v2ray.ang.core.ssh

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SshAlgorithmsTest {

    @Test
    fun chachaGoesLast_cbcAddedAfterIt_onlyOnce() {
        assertEquals(
            "aes128-gcm@openssh.com,aes256-ctr,chacha20-poly1305@openssh.com,aes256-cbc,aes128-cbc",
            SshAlgorithms.ciphers("chacha20-poly1305@openssh.com,aes128-gcm@openssh.com,aes256-ctr"),
        )
        assertEquals("aes128-ctr,aes128-cbc,aes256-cbc", SshAlgorithms.ciphers("aes128-ctr,aes128-cbc"))
    }
}
