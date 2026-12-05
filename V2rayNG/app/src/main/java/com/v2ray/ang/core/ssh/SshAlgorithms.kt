package com.v2ray.ang.core.ssh

/** Algorithm lists the SSH client offers, adjusted for Android (no sshlib types, so testable anywhere). */
internal object SshAlgorithms {
    private const val CHACHA = "chacha20-poly1305@openssh.com"

    /**
     * sshlib's cipher defaults with chacha20-poly1305 moved last and the legacy CBC ciphers added
     * after everything else. Servers take the client's first match, so AES-GCM/CTR is used: Android
     * has AES in every supported version (with ARMv8 hardware AES on most phones), while ChaCha20
     * needs API 28+ and a parameter class Android does not ship.
     */
    fun ciphers(defaults: String): String {
        val names = defaults.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val ordered = names.filter { it != CHACHA } + names.filter { it == CHACHA }
        return (ordered + listOf("aes256-cbc", "aes128-cbc").filter { it !in names }).joinToString(",")
    }
}
