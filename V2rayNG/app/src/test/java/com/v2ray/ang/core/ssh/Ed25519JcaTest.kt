package com.v2ray.ang.core.ssh

import com.google.crypto.tink.subtle.Ed25519Sign
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.InvalidKeyException
import java.security.PublicKey
import java.security.Security
import java.security.Signature

class Ed25519JcaTest {

    /** A key object no platform provider knows, like sshlib's own Ed25519PublicKey on Android. */
    private class ForeignKey(private val raw: ByteArray, private val alg: String = "EdDSA") : PublicKey {
        override fun getAlgorithm() = alg
        override fun getFormat() = "X.509"
        override fun getEncoded(): ByteArray = byteArrayOf(
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00,
        ) + raw
    }

    @Test
    fun verifiesGoodSignatures_rejectsBadOnes() {
        val pair = Ed25519Sign.KeyPair.newKeyPair()
        val data = "ssh exchange hash".toByteArray()
        val sig = Ed25519Sign(pair.privateKey).sign(data)

        Ed25519Jca.install()
        Ed25519Jca.install() // idempotent
        val provider = Security.getProvider(Ed25519Jca.NAME)
        assertNotNull(provider)
        assertEquals(1, Security.getProviders().count { it.name == Ed25519Jca.NAME })

        val ok = Signature.getInstance("Ed25519", provider)
        ok.initVerify(ForeignKey(pair.publicKey))
        ok.update(data)
        assertTrue(ok.verify(sig))

        val tampered = sig.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        val bad = Signature.getInstance("EdDSA", provider)
        bad.initVerify(ForeignKey(pair.publicKey, "Ed25519"))
        bad.update(data)
        assertFalse(bad.verify(tampered))
    }

    @Test
    fun onlyEd25519X509Keys_areTaken() {
        val raw = ByteArray(32) { it.toByte() }
        assertArrayEquals(raw, Ed25519Jca.rawKey(ForeignKey(raw)))
        assertNull(Ed25519Jca.rawKey(ForeignKey(raw, "RSA")))
        assertNull(Ed25519Jca.rawKey(ForeignKey(ByteArray(31))))
        assertNull(Ed25519Jca.rawKey(null))

        Ed25519Jca.install()
        val s = Signature.getInstance("Ed25519", Security.getProvider(Ed25519Jca.NAME))
        assertThrows(InvalidKeyException::class.java) { s.initVerify(ForeignKey(raw, "RSA")) }
    }
}
