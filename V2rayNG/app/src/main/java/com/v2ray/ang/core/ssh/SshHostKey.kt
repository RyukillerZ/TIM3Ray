package com.v2ray.ang.core.ssh

import java.security.MessageDigest
import kotlin.io.encoding.Base64

/**
 * TIM3Ray SSH: the server key fingerprint a config may pin. Pinning is optional: with none set any
 * key is accepted, as before, because many accounts sit behind addresses whose servers change.
 */
object SshHostKey {

    /** What `ssh-keygen -lf` prints: "SHA256:" and unpadded Base64. */
    fun fingerprint(keyBlob: ByteArray): String =
        "SHA256:" + Base64.encode(MessageDigest.getInstance("SHA-256").digest(keyBlob)).trimEnd('=')

    /**
     * [text] as "SHA256:base64", or null when it is not a SHA-256 fingerprint. Also takes the plain
     * Base64 part, 64 hex digits (with or without colons) and a whole `ssh-keygen -l` line.
     */
    fun normalize(text: String): String? {
        val t = text.trim()
        val hex = t.replace(":", "").lowercase()
        if (hex.length == 64 && hex.all { it in "0123456789abcdef" }) {
            val bytes = ByteArray(32) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            return "SHA256:" + Base64.encode(bytes).trimEnd('=')
        }
        val word = t.split(' ', '\t').firstOrNull { it.startsWith("SHA256:", ignoreCase = true) } ?: t
        val body = (if (word.startsWith("SHA256:", ignoreCase = true)) word.substring(7) else word).trimEnd('=')
        if (body.length != 43 || !body.all { it.isLetterOrDigit() && it.code < 128 || it == '+' || it == '/' }) return null
        return "SHA256:$body"
    }

    /** True when [pinned] is blank (nothing pinned) or names the key with [actual] fingerprint. */
    fun accepts(pinned: String, actual: String): Boolean = pinned.isBlank() || normalize(pinned) == actual
}

/** TIM3Ray SSH: first look at a pasted private key, before the SSH library reads it for real. */
object SshPrivateKeyText {
    private val BEGIN = Regex("-----BEGIN ((OPENSSH|RSA|EC|ENCRYPTED) )?PRIVATE KEY-----")
    private val END = Regex("-----END ((OPENSSH|RSA|EC|ENCRYPTED) )?PRIVATE KEY-----")

    fun looksValid(text: String): Boolean {
        val begin = BEGIN.find(text) ?: return false
        val end = END.find(text, begin.range.last) ?: return false
        return end.range.first - begin.range.last > 32
    }

    /**
     * The key with real line breaks and nothing around it. Copying through chat apps often turns
     * line breaks into spaces or a literal "\n", which the SSH library cannot read.
     */
    fun clean(text: String): String {
        val t = text.replace("\\n", "\n").replace("\r", "")
        val begin = BEGIN.find(t) ?: return text.trim()
        val end = END.find(t, begin.range.last) ?: return text.trim()
        val inner = t.substring(begin.range.last + 1, end.range.first)
        // Old encrypted PEM keys carry headers ("Proc-Type: 4,ENCRYPTED") whose spaces matter.
        val body = if (inner.contains("Proc-Type:")) inner.trim('\n', ' ')
        else inner.filterNot { it.isWhitespace() }.chunked(70).joinToString("\n")
        return begin.value + "\n" + body + "\n" + end.value + "\n"
    }
}
