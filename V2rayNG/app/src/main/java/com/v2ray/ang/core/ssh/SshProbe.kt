package com.v2ray.ang.core.ssh

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors

/**
 * Delay test for an SSH profile (the server list "test" action): time to connect, send the
 * payload, log in and open one forwarded connection to [testHost]:[testPort] through the server.
 */
object SshProbe {
    private const val OPEN_TIMEOUT_MS = 10_000L

    /** Milliseconds, or -1 when any step fails. */
    suspend fun measure(settings: SshSettings, testHost: String, testPort: Int, log: SshLogger): Long {
        val executor = Executors.newCachedThreadPool { r -> Thread(r, "tim3-ssh-probe").apply { isDaemon = true } }
        val dispatcher = executor.asCoroutineDispatcher()
        var transport: SocketTransport? = null
        val started = System.nanoTime()
        try {
            val client = SshLogin.connect(settings, dispatcher, log) { transport = it }
            try {
                val channel = withTimeoutOrNull(OPEN_TIMEOUT_MS) {
                    client.openDirectTcpipTransport(testHost, testPort)?.create()
                } ?: return -1L
                val elapsedMs = (System.nanoTime() - started) / 1_000_000
                withTimeoutOrNull(2_000L) { channel.close() }
                return elapsedMs
            } finally {
                withTimeoutOrNull(2_000L) { client.disconnect() }
            }
        } catch (e: SshTunnelException) {
            log("SSH test: ${e.message}", null)
            return -1L
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("SSH test failed: ${e.message}", e)
            return -1L
        } finally {
            transport?.closeNow()
            dispatcher.close()
        }
    }
}
