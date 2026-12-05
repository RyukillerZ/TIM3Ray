package com.v2ray.ang.core.ssh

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
 * Ed25519 signature checks for SSH host keys (ssh-ed25519), on every Android version.
 *
 * sshlib checks the server's ed25519 host key with `Signature.getInstance("Ed25519")`. Android's
 * providers either have no Ed25519 (before API 33) or accept only their own key classes, so the
 * login failed with "No installed provider supports this key" (seen on the API 34 and 36
 * emulators). This verify-only provider uses Tink's pure-Java Ed25519, which sshlib already
 * depends on, and is added last: JCA uses it only for a key no platform provider takes.
 */
internal object Ed25519Jca {
    const val NAME = "TIM3Ray-Ed25519"

    /** DER prefix of an Ed25519 SubjectPublicKeyInfo: SEQUENCE { SEQUENCE { OID 1.3.101.112 }, BIT STRING }. */
    private val X509_PREFIX = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00,
    )
    private const val KEY_SIZE = 32

    /** Adds the provider once per process; later calls do nothing. */
    fun install() {
        synchronized(this) {
            if (Security.getProvider(NAME) == null) Security.addProvider(VerifyProvider())
        }
    }

    /** The 32-byte Ed25519 key inside [key]'s X.509 encoding, or null when [key] is not one. */
    fun rawKey(key: Key?): ByteArray? {
        if (key !is PublicKey) return null
        val algorithm = key.algorithm.orEmpty()
        if (!algorithm.equals("Ed25519", ignoreCase = true) && !algorithm.equals("EdDSA", ignoreCase = true)) return null
        if (!key.format.equals("X.509", ignoreCase = true)) return null
        val encoded = key.encoded ?: return null
        if (encoded.size != X509_PREFIX.size + KEY_SIZE) return null
        for (i in X509_PREFIX.indices) if (encoded[i] != X509_PREFIX[i]) return null
        return encoded.copyOfRange(X509_PREFIX.size, encoded.size)
    }

    private class VerifyProvider : Provider {
        // Provider(String, double, String) is deprecated on desktop Java 9+, but it is the
        // constructor every supported Android version has. Remove the suppression when minSdk's
        // android.jar offers Provider(String, String, String).
        @Suppress("DEPRECATION")
        constructor() : super(NAME, 1.0, "Ed25519 signature verification (Tink) for SSH host keys")

        init {
            // A Service that builds the SPI itself, so nothing is looked up by class name (R8-safe).
            putService(VerifyService(this))
        }
    }

    private class VerifyService(provider: Provider) :
        Provider.Service(provider, "Signature", "Ed25519", VerifySpi::class.java.name, listOf("EdDSA"), null) {
        override fun newInstance(constructorParameter: Any?): Any = VerifySpi()

        override fun supportsParameter(parameter: Any?): Boolean = rawKey(parameter as? Key) != null
    }

    class VerifySpi : SignatureSpi() {
        private var verifier: Ed25519Verify? = null
        private val data = ByteArrayOutputStream()

        override fun engineInitVerify(publicKey: PublicKey?) {
            val raw = rawKey(publicKey) ?: throw InvalidKeyException("not an Ed25519 public key")
            verifier = Ed25519Verify(raw)
            data.reset()
        }

        override fun engineInitSign(privateKey: PrivateKey?) {
            throw InvalidKeyException("this provider only verifies Ed25519 signatures")
        }

        override fun engineUpdate(b: Byte) {
            data.write(b.toInt())
        }

        override fun engineUpdate(b: ByteArray, off: Int, len: Int) {
            data.write(b, off, len)
        }

        override fun engineSign(): ByteArray = throw SignatureException("this provider only verifies Ed25519 signatures")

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
