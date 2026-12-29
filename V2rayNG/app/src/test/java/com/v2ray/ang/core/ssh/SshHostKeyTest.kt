package com.v2ray.ang.core.ssh

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SshHostKeyTest {

    // printf 'abc' | sha256sum, and the same as Base64
    private val hex = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val b64 = "SHA256:ungWv48Bz+pBQUDeXa4iI7ADYaOWF3qctBD/YfIAFa0"

    @Test
    fun fingerprint_isWhatSshKeygenPrints() {
        assertEquals(b64, SshHostKey.fingerprint("abc".toByteArray()))
    }

    @Test
    fun normalize_takesTheUsualForms() {
        assertEquals(b64, SshHostKey.normalize(b64))
        assertEquals(b64, SshHostKey.normalize("  $b64=\n"))
        assertEquals(b64, SshHostKey.normalize(b64.removePrefix("SHA256:")))
        assertEquals(b64, SshHostKey.normalize(hex))
        assertEquals(b64, SshHostKey.normalize(hex.uppercase().chunked(2).joinToString(":")))
        assertEquals(b64, SshHostKey.normalize("256 $b64 root@server (ED25519)"))
    }

    @Test
    fun normalize_refusesOtherText() {
        listOf("", "SHA256:", "SHA256:short", "16:27:ac:a5:76:28:2d:36:63:1b:56:4d:eb:df:a6:48", "hello world", b64.dropLast(1) + "!")
            .forEach { assertNull(SshHostKey.normalize(it), it) }
    }

    @Test
    fun accepts_anyKeyWhenNothingIsPinned_onlyThatKeyOtherwise() {
        assertTrue(SshHostKey.accepts("", b64))
        assertTrue(SshHostKey.accepts("  ", b64))
        assertTrue(SshHostKey.accepts(hex, b64))
        assertFalse(SshHostKey.accepts(b64, SshHostKey.fingerprint("abd".toByteArray())))
        // a pin that cannot be read must refuse, not accept everything
        assertFalse(SshHostKey.accepts("garbage", b64))
    }

    private val body = "b3BlbnNzaC1rZXktdjEAAAAABG5vbmUAAAAEbm9uZQAAAAAAAAABAAAAMwAAAAtzc2gtZWQyNTUxOQAAACA="
    private val key = "-----BEGIN OPENSSH PRIVATE KEY-----\n${body.chunked(70).joinToString("\n")}\n-----END OPENSSH PRIVATE KEY-----\n"

    @Test
    fun privateKey_brokenByAChatApp_isRepaired() {
        assertEquals(key, SshPrivateKeyText.clean(key))
        assertEquals(key, SshPrivateKeyText.clean(key.replace("\n", " ")))
        assertEquals(key, SshPrivateKeyText.clean(key.replace("\n", "\\n")))
        assertEquals(key, SshPrivateKeyText.clean("my key:\r\n" + key.replace("\n", "\r\n") + "thanks"))
    }

    @Test
    fun privateKey_oldEncryptedPem_keepsItsHeaders() {
        val pem = "-----BEGIN RSA PRIVATE KEY-----\nProc-Type: 4,ENCRYPTED\nDEK-Info: AES-128-CBC,AB12\n\n${body}\n-----END RSA PRIVATE KEY-----\n"
        assertEquals(pem, SshPrivateKeyText.clean(pem))
    }

    @Test
    fun privateKey_firstCheck() {
        assertTrue(SshPrivateKeyText.looksValid(key))
        assertTrue(SshPrivateKeyText.looksValid(key.replace("OPENSSH ", "")))
        listOf("", "abc", "-----BEGIN OPENSSH PRIVATE KEY-----", key.replace("PRIVATE", "PUBLIC"), "PuTTY-User-Key-File-3: ssh-ed25519",
            "-----BEGIN PRIVATE KEY-----\n-----END PRIVATE KEY-----").forEach { assertFalse(SshPrivateKeyText.looksValid(it), it) }
    }
}
