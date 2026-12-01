package com.v2ray.ang.handler

import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * TIM3Ray hotspot sharing helper.
 *
 * Android does not route hotspot (tethering) traffic through a VpnService, so devices on the
 * phone's hotspot reach the VPN through the local proxy port instead. This tiny HTTP server
 * makes that easy to set up on the other device:
 *   GET /proxy.pac  -> proxy auto-config file (iOS / Windows / macOS / Android "Auto" proxy)
 *   GET /           -> a setup page with the right IP and port filled in
 *
 * It has no Android dependencies so it can be unit-tested on a plain JVM.
 * Only clients with a private (LAN) or loopback address are served.
 */
object HotspotShareServer {

    data class LanAddress(val interfaceName: String, val ip: String)

    private val HOST_RE = Regex("^[A-Za-z0-9.-]{1,253}$")
    private val TETHER_PREFIXES = listOf("ap", "swlan", "softap", "wlan", "rndis", "usb", "bt-pan", "ncm")

    @Volatile
    private var serverSocket: ServerSocket? = null
    private var pool: ExecutorService? = null

    @Volatile
    var proxyPort: Int = 0
        private set

    val isRunning: Boolean get() = serverSocket?.isClosed == false

    /** Port of the running server (useful when started with port 0 in tests), or -1. */
    val boundPort: Int get() = serverSocket?.localPort ?: -1

    /** Starts (or restarts) the server. Returns false if the port could not be bound. */
    @Synchronized
    fun start(port: Int, proxyPort: Int): Boolean {
        stop()
        return try {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(port))
            serverSocket = socket
            this.proxyPort = proxyPort
            val workers = Executors.newFixedThreadPool(2) { r -> Thread(r, "tim3-hotspot-http").apply { isDaemon = true } }
            pool = workers
            Thread({ acceptLoop(socket, workers) }, "tim3-hotspot-accept").apply { isDaemon = true }.start()
            true
        } catch (e: Exception) {
            serverSocket = null
            false
        }
    }

    @Synchronized
    fun stop() {
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        pool?.shutdownNow()
        pool = null
    }

    private fun acceptLoop(socket: ServerSocket, workers: ExecutorService) {
        while (!socket.isClosed) {
            try {
                val client = socket.accept()
                workers.execute { handle(client) }
            } catch (_: Exception) {
                // closed by stop(), or the pool was shut down
            }
        }
    }

    private fun handle(client: Socket) {
        client.use { c ->
            try {
                if (!isLanClient(c.inetAddress)) return
                c.soTimeout = 3000
                val reader = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val requestLine = reader.readLine() ?: return
                var hostHeader: String? = null
                var headerCount = 0
                while (headerCount++ < 64) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("host:", ignoreCase = true)) hostHeader = line.substring(5).trim()
                }
                val parts = requestLine.split(" ")
                val method = parts.getOrNull(0).orEmpty()
                val path = parts.getOrNull(1).orEmpty().substringBefore('?')
                val host = resolveHost(hostHeader, c.localAddress?.hostAddress)

                val (status, type, body) = when {
                    method != "GET" && method != "HEAD" -> Triple("405 Method Not Allowed", "text/plain; charset=utf-8", "")
                    path == "/proxy.pac" || path == "/wpad.dat" ->
                        Triple("200 OK", "application/x-ns-proxy-autoconfig", buildPac(host, proxyPort))

                    path == "/" || path == "/index.html" ->
                        Triple("200 OK", "text/html; charset=utf-8", buildHelpPage(host, proxyPort, c.localPort))

                    else -> Triple("404 Not Found", "text/plain; charset=utf-8", "")
                }
                val bytes = body.toByteArray(Charsets.UTF_8)
                val head = "HTTP/1.1 $status\r\n" +
                        "Content-Type: $type\r\n" +
                        "Content-Length: ${bytes.size}\r\n" +
                        "Cache-Control: no-store\r\n" +
                        "Connection: close\r\n\r\n"
                val out = c.getOutputStream()
                out.write(head.toByteArray(Charsets.ISO_8859_1))
                if (method != "HEAD") out.write(bytes)
                out.flush()
            } catch (_: Exception) {
                // slow or broken client: drop it
            }
        }
    }

    /** True for loopback and private (RFC 1918 / link-local) client addresses. */
    fun isLanClient(address: InetAddress?): Boolean {
        if (address == null) return false
        return address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress
    }

    /**
     * The address the client used to reach us (from the Host header) is the address it can use for
     * the proxy too. Anything that is not a plain host name or IP is rejected to keep the PAC safe.
     */
    fun resolveHost(hostHeader: String?, fallback: String?): String {
        val candidate = hostHeader?.trim()?.let {
            if (it.startsWith("[")) "" else it.substringBefore(':')
        }.orEmpty()
        if (HOST_RE.matches(candidate)) return candidate
        val fb = fallback.orEmpty()
        return if (HOST_RE.matches(fb)) fb else "127.0.0.1"
    }

    /** PAC file: local/private destinations go direct, everything else through the phone's proxy. */
    fun buildPac(host: String, proxyPort: Int): String = """
        |function FindProxyForURL(url, host) {
        |  if (isPlainHostName(host) || host === "localhost" || shExpMatch(host, "*.local") ||
        |      /^(10\.|127\.|192\.168\.|169\.254\.|172\.(1[6-9]|2[0-9]|3[01])\.)/.test(host)) {
        |    return "DIRECT";
        |  }
        |  return "PROXY $host:$proxyPort";
        |}
        |""".trimMargin()

    fun buildHelpPage(host: String, proxyPort: Int, infoPort: Int): String {
        val pac = "http://$host:$infoPort/proxy.pac"
        return """
            |<!DOCTYPE html>
            |<html lang="ms"><head><meta charset="utf-8">
            |<meta name="viewport" content="width=device-width, initial-scale=1">
            |<title>TIM3Ray Hotspot</title>
            |<style>
            |body{margin:0;background:#000;color:#ededed;font-family:system-ui,sans-serif;line-height:1.6}
            |main{max-width:520px;margin:0 auto;padding:24px 20px 48px}
            |h1{font-size:20px;font-weight:500}h2{font-size:16px;font-weight:500;margin:28px 0 6px}
            |p,li{color:#b4b2a9;font-size:14px}code,.v{color:#5dcaa5;font-family:ui-monospace,monospace;word-break:break-all}
            |.box{border:1px solid #2c2c2c;border-radius:12px;padding:12px 16px;margin:12px 0}
            |</style></head><body><main>
            |<h1>TIM3Ray Hotspot</h1>
            |<p>Peranti ini sedang guna hotspot telefon. Ada dua cara untuk lalu VPN.</p>
            |<h2>Semua app (VPN penuh) &mdash; disyorkan</h2>
            |<p>Untuk WhatsApp, Telegram, YouTube, panggilan dan game. App VPN pada peranti ini hantar semua trafik (TCP dan UDP) ke telefon. Jangan tetapkan proxy Wi-Fi bila guna cara ini.</p>
            |<div class="box"><p>Pelayan SOCKS5:<br>Server <span class="v">$host</span> &nbsp; Port <span class="v">$proxyPort</span> &nbsp; UDP: hidup</p>
            |<p>Username / password: jika ada, lihat skrin Hotspot dalam TIM3Ray di telefon utama. Jika tiada, biarkan kosong.</p></div>
            |<ol><li>Android: buka TIM3Ray atau v2rayNG &rarr; + &rarr; Import from QR code &rarr; imbas kod kedua di skrin Hotspot telefon utama &rarr; sambung.</li>
            |<li>iPhone / iPad (Shadowrocket): tekan ikon imbas (QR) &rarr; imbas kod <b>iPhone</b> di skrin Hotspot telefon utama &rarr; hidupkan sambungan. Jika kod tak diterima: tambah pelayan SOCKS5 dengan Server dan Port di atas, username/password yang sama, UDP hidup.</li></ol>
            |<h2>Proxy Wi-Fi (browser dan kebanyakan app)</h2>
            |<div class="box"><p>Cara mudah (Auto / PAC):<br><span class="v">$pac</span></p>
            |<p>Cara manual (HTTP proxy):<br>Server <span class="v">$host</span> &nbsp; Port <span class="v">$proxyPort</span></p></div>
            |<h2>iPhone / iPad</h2>
            |<ol><li>Settings &rarr; Wi-Fi &rarr; tekan (i) pada hotspot ini</li>
            |<li>Configure Proxy &rarr; Automatic</li><li>URL: <code>$pac</code> &rarr; Save</li></ol>
            |<h2>Android</h2>
            |<ol><li>Settings &rarr; Wi-Fi &rarr; tekan hotspot ini &rarr; Edit / Advanced</li>
            |<li>Proxy &rarr; Manual</li><li>Hostname <code>$host</code>, Port <code>$proxyPort</code> &rarr; Save</li></ol>
            |<h2>Windows</h2>
            |<ol><li>Settings &rarr; Network &amp; internet &rarr; Proxy</li>
            |<li>Use setup script &rarr; On</li><li>Script address: <code>$pac</code> &rarr; Save</li></ol>
            |<h2>Mac</h2>
            |<ol><li>System Settings &rarr; Wi-Fi &rarr; Details &rarr; Proxies</li>
            |<li>Automatic proxy configuration &rarr; On</li><li>URL: <code>$pac</code> &rarr; OK</li></ol>
            |<h2>Perlu tahu</h2>
            |<ul><li>Proxy Wi-Fi: hanya app yang ikut tetapan proxy lalu VPN. App yang abaikan proxy perlukan cara Semua app.</li>
            |<li>Bila VPN di telefon dimatikan, internet pada peranti ini berhenti sehingga proxy ditutup semula (Off / None).</li></ul>
            |</main></body></html>
            |""".trimMargin()
    }

    /**
     * IPv4 LAN addresses of this device that another device could use, hotspot-like interfaces first.
     * VPN tunnel interfaces are skipped.
     */
    fun localAddresses(): List<LanAddress> {
        val result = mutableListOf<LanAddress>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (nif in interfaces) {
                val name = nif.name.orEmpty()
                if (!nif.isUp || nif.isLoopback || name.startsWith("tun") || name.startsWith("ppp")) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && addr.isSiteLocalAddress) {
                        result.add(LanAddress(name, addr.hostAddress.orEmpty()))
                    }
                }
            }
        } catch (_: Exception) {
        }
        return result.sortedBy { a -> if (TETHER_PREFIXES.any { a.interfaceName.startsWith(it) }) 0 else 1 }
    }
}
