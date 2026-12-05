package com.v2ray.ang.core.ssh

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withTimeoutOrNull
import org.connectbot.sshlib.AuthResult
import org.connectbot.sshlib.ConnectResult
import org.connectbot.sshlib.HostKeyVerifier
import org.connectbot.sshlib.KeyboardInteractiveCallback
import org.connectbot.sshlib.PublicKey
import org.connectbot.sshlib.SshClient
import org.connectbot.sshlib.SshClientConfig
import org.connectbot.sshlib.transport.TransportFactory
import java.security.MessageDigest

/** Opens and logs in one SSH session over [SshConnector]'s stream. */
internal object SshLogin {
    private const val CLIENT_VERSION = "SSH-2.0-OpenSSH_9.6"
    private const val STRICT_KEX = ",kex-strict-c-v00@openssh.com"

    /** Whole connect + key exchange, including the payload and a 1 s [delay_split] or two. */
    const val CONNECT_TIMEOUT_MS = 45_000L
    const val AUTH_TIMEOUT_MS = 30_000L

    /**
     * SSH_MSG_IGNORE every minute while connected, so carrier NAT does not silently drop the idle
     * TCP connection (the usual value in SSH tunnel apps; no reply, no wake-up of its own).
     */
    const val KEEPALIVE_MS = 60_000L

    /**
     * Connects and logs in, or throws [SshTunnelException]. [onTransport] receives the stream as
     * soon as it exists, so the caller can close it to abort.
     */
    suspend fun connect(
        settings: SshSettings,
        dispatcher: CoroutineDispatcher,
        log: SshLogger,
        onTransport: (SocketTransport) -> Unit,
    ): SshClient {
        Ed25519Jca.install()
        val config = SshClientConfig {
            transportFactory = TransportFactory { SshConnector.open(settings, dispatcher, log).also(onTransport) }
            hostKeyVerifier = AcceptAnyHostKey(log)
            clientVersion = CLIENT_VERSION
            // Accounts come from many providers, often on old dropbear or OpenSSH: keep the modern
            // defaults first and add the older algorithms after them, for compatibility only.
            kexAlgorithms = kexAlgorithms.replace(
                STRICT_KEX,
                ",diffie-hellman-group14-sha1,diffie-hellman-group-exchange-sha1,diffie-hellman-group1-sha1$STRICT_KEX",
            )
            hostKeyAlgorithms = "$hostKeyAlgorithms,ssh-rsa"
            encryptionAlgorithms = SshAlgorithms.ciphers(encryptionAlgorithms)
            macAlgorithms = "$macAlgorithms,hmac-sha2-256,hmac-sha2-512,hmac-sha1-etm@openssh.com,hmac-sha1"
            keepAliveIntervalMs = KEEPALIVE_MS
            autoDisconnectOnLastChannelClose = false
            handshakeTimeoutMs = 20_000L
        }
        val client = SshClient(config)
        val result = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { client.connect() }
            ?: run {
                client.disconnect()
                throw SshTunnelException(SshFailure.TIMEOUT, "no SSH handshake within ${CONNECT_TIMEOUT_MS / 1000} s")
            }
        when (result) {
            is ConnectResult.Success -> Unit
            is ConnectResult.TransportError -> throw SshTunnelException.find(result.cause)
                ?: SshTunnelException(SshFailure.HANDSHAKE_FAILED, result.cause.message ?: result.cause.javaClass.simpleName, result.cause)
            is ConnectResult.AlgorithmMismatch -> throw SshTunnelException(SshFailure.HANDSHAKE_FAILED, result.message)
            is ConnectResult.ProtocolError -> throw SshTunnelException(SshFailure.HANDSHAKE_FAILED, result.message, result.cause)
            is ConnectResult.HostKeyRejected -> throw SshTunnelException(SshFailure.HANDSHAKE_FAILED, "host key rejected")
        }

        try {
            var auth = withTimeoutOrNull(AUTH_TIMEOUT_MS) { client.authenticatePassword(settings.username, settings.password) }
                ?: throw SshTunnelException(SshFailure.TIMEOUT, "login took more than ${AUTH_TIMEOUT_MS / 1000} s")
            // OpenSSH with PAM often allows only keyboard-interactive; answer its prompts with the password.
            // The library may report no method list after a refused password, so an empty list means "try it".
            if (auth is AuthResult.Failure && (auth.allowedMethods.isEmpty() || "keyboard-interactive" in auth.allowedMethods)) {
                auth = withTimeoutOrNull(AUTH_TIMEOUT_MS) {
                    client.authenticateKeyboardInteractive(settings.username, PasswordPrompts(settings.password))
                } ?: throw SshTunnelException(SshFailure.TIMEOUT, "login took more than ${AUTH_TIMEOUT_MS / 1000} s")
            }
            when (auth) {
                is AuthResult.Success -> return client
                is AuthResult.Failure -> throw SshTunnelException(
                    SshFailure.AUTH_FAILED,
                    "server refused the username or password (server allows: ${auth.allowedMethods.joinToString()})",
                )
                is AuthResult.Error -> throw SshTunnelException(SshFailure.AUTH_FAILED, auth.message, auth.cause)
            }
        } catch (e: Exception) {
            client.disconnect()
            throw e
        }
    }

    /**
     * Accepts every server key and logs its fingerprint. Accounts are typed in from any provider
     * with no known_hosts to compare against; HTTP Injector does the same.
     */
    private class AcceptAnyHostKey(private val log: SshLogger) : HostKeyVerifier {
        override suspend fun verify(key: PublicKey): Boolean {
            val digest = MessageDigest.getInstance("SHA-256").digest(key.encoded)
            // Hex, not java.util.Base64 (API 26+; this app supports API 24).
            log("SSH: server key ${key.type} sha256 ${digest.joinToString("") { "%02x".format(it) }}", null)
            return true
        }
    }

    private class PasswordPrompts(private val password: String) : KeyboardInteractiveCallback {
        override suspend fun onInfoRequest(
            name: String,
            instruction: String,
            prompts: List<KeyboardInteractiveCallback.Prompt>,
            respond: suspend (responses: List<String>) -> Unit,
        ) {
            respond(prompts.map { password })
        }
    }
}
