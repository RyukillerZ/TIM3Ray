package com.v2ray.ang.core.ssh

import com.google.crypto.tink.subtle.Ed25519Sign
import com.google.crypto.tink.subtle.Ed25519Verify
import java.io.ByteArrayOutputStream
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.InvalidParameterException
import java.security.Key
import java.security.PrivateKey
import java.security.Provider
import java.security.PublicKey
import java.security.Security
import java.security.SignatureException
import java.security.SignatureSpi

/**
 * Ed25519 signatures for SSH, on every Android version: checking host keys (ssh-ed25519) and, since
 * 1.0.6, signing the login with an ed25519 private key.
 *
 * sshlib checks the server's ed25519 host key with `Signature.getInstance("Ed25519")`. Android's
 * providers either have no Ed25519 (before API 33) or accept only their own key classes, so the
 * login failed with "No installed provider supports this key" (seen on the API 34 and 36
 * emulators). A private key read by sshlib fails the same way when it has to sign. This provider
 * uses Tink's pure-Java Ed25519, which sshlib already depends on, and is added last: JCA uses it
 * only for a key no platform provider takes.
 */
internal object Ed25519Jca {
    const val NAME = "TIM3Ray-Ed25519"

    /** DER prefix of an Ed25519 SubjectPublicKeyInfo: SEQUENCE { SEQUENCE { OID 1.3.101.112 }, BIT STRING }. */
    private val X509_PREFIX = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00,
    )
    /** DER prefix of an Ed25519 PKCS#8 private key: SEQUENCE { 0, SEQUENCE { OID }, OCTET STRING { OCTET STRING } }. */
    private val PKCS8_PREFIX = byteArrayOf(
        0x30, 0x2e, 0x02, 0x01, 0x00, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x04, 0x22, 0x04, 0x20,
    )
    private const val KEY_SIZE = 32

    /** Adds the provider once per process; later calls do nothing. */
    fun install() {
        synchronized(this) {
            if (Security.getProvider(NAME) == null) Security.addProvider(Ed25519TinkProvider())
        }
    }

    /** The 32-byte Ed25519 key inside [key]'s X.509 encoding, or null when [key] is not one. */
    fun rawKey(key: Key?): ByteArray? = if (key is PublicKey) unwrap(key, "X.509", X509_PREFIX) else null

    /** The 32-byte seed inside [key]'s PKCS#8 encoding, or null when [key] is not an Ed25519 private key. */
    fun rawSeed(key: Key?): ByteArray? = if (key is PrivateKey) unwrap(key, "PKCS#8", PKCS8_PREFIX) else null

    private fun unwrap(key: Key, format: String, prefix: ByteArray): ByteArray? {
        val algorithm = key.algorithm.orEmpty()
        if (!algorithm.equals("Ed25519", ignoreCase = true) && !algorithm.equals("EdDSA", ignoreCase = true)) return null
        if (!key.format.equals(format, ignoreCase = true)) return null
        val encoded = key.encoded ?: return null
        if (encoded.size != prefix.size + KEY_SIZE) return null
        for (i in prefix.indices) if (encoded[i] != prefix[i]) return null
        return encoded.copyOfRange(prefix.size, encoded.size)
    }

    private class Ed25519TinkProvider : Provider {
        // Provider(String, double, String) is deprecated on desktop Java 9+, but it is the
        // constructor every supported Android version has. Remove the suppression when minSdk's
        // android.jar offers Provider(String, String, String).
        @Suppress("DEPRECATION")
        constructor() : super(NAME, 1.0, "Ed25519 signatures (Tink) for SSH")

        init {
            // A Service that builds the SPI itself, so nothing is looked up by class name (R8-safe).
            putService(SignatureService(this))
        }
    }

    private class SignatureService(provider: Provider) :
        Provider.Service(provider, "Signature", "Ed25519", Ed25519Spi::class.java.name, listOf("EdDSA"), null) {
        override fun newInstance(constructorParameter: Any?): Any = Ed25519Spi()

        override fun supportsParameter(parameter: Any?): Boolean =
            (parameter as? Key).let { rawKey(it) != null || rawSeed(it) != null }
    }

    class Ed25519Spi : SignatureSpi() {
        private var verifier: Ed25519Verify? = null
        private var signer: Ed25519Sign? = null
        private val data = ByteArrayOutputStream()

        override fun engineInitVerify(publicKey: PublicKey?) {
            val raw = rawKey(publicKey) ?: throw InvalidKeyException("not an Ed25519 public key")
            verifier = Ed25519Verify(raw)
            signer = null
            data.reset()
        }

        override fun engineInitSign(privateKey: PrivateKey?) {
            val seed = rawSeed(privateKey) ?: throw InvalidKeyException("not an Ed25519 private key")
            signer = Ed25519Sign(seed)
            verifier = null
            data.reset()
        }

        override fun engineUpdate(b: Byte) {
            data.write(b.toInt())
        }

        override fun engineUpdate(b: ByteArray, off: Int, len: Int) {
            data.write(b, off, len)
        }

        override fun engineSign(): ByteArray {
            val s = signer ?: throw SignatureException("not initialized for signing")
            return try {
                s.sign(data.toByteArray())
            } catch (e: GeneralSecurityException) {
                throw SignatureException("Ed25519 signing failed", e)
            } finally {
                data.reset()
            }
        }

        override fun engineVerify(sigBytes: ByteArray): Boolean {
            val v = verifier ?: throw SignatureException("not initialized for verification")
            return try {
                v.verify(sigBytes, data.toByteArray())
                true
            } catch (e: GeneralSecurityException) {
                false
            } finally {
                data.reset()
            }
        }

        @Deprecated("Required by SignatureSpi; this provider has no parameters.")
        override fun engineSetParameter(param: String?, value: Any?) {
            throw InvalidParameterException("no parameters")
        }

        @Deprecated("Required by SignatureSpi; this provider has no parameters.")
        override fun engineGetParameter(param: String?): Any? = throw InvalidParameterException("no parameters")
    }
}
