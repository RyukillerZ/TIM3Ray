package com.v2ray.ang.handler

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI

class HotspotShareServerTest {

    @AfterEach
    fun tearDown() {
        HotspotShareServer.stop()
    }

    @Test
    fun resolveHostAcceptsOnlyPlainHosts() {
        assertEquals("192.168.43.1", HotspotShareServer.resolveHost("192.168.43.1:10809", "10.0.0.1"))
        assertEquals("192.168.43.1", HotspotShareServer.resolveHost("x\";return \"PROXY evil:1\";//", "192.168.43.1"))
        assertEquals("192.168.43.1", HotspotShareServer.resolveHost("[fe80::1]:10809", "192.168.43.1"))
        assertEquals("127.0.0.1", HotspotShareServer.resolveHost(null, null))
    }

    @Test
    fun pacSendsPublicHostsToProxyAndKeepsLanDirect() {
        val pac = HotspotShareServer.buildPac("192.168.43.1", 10808)
        assertTrue(pac.contains("function FindProxyForURL(url, host)"))
        assertTrue(pac.contains("return \"PROXY 192.168.43.1:10808\";"))
        assertTrue(pac.contains("return \"DIRECT\";"))
    }

    @Test
    fun helpPageOffersAllAppsSocksServerWithoutTheLogin() {
        val page = HotspotShareServer.buildHelpPage("192.168.43.1", 10808, 10809)
        assertTrue(page.contains("Semua app (VPN penuh)"))
        assertTrue(page.contains("Server <span class=\"v\">192.168.43.1</span> &nbsp; Port <span class=\"v\">10808</span> &nbsp; UDP: hidup"))
        // The page is served to anyone on the LAN, so it never carries the SOCKS login.
        assertFalse(page.contains("socks://"))
        assertTrue(page.contains("http://192.168.43.1:10809/proxy.pac"))
        assertTrue(page.contains("Shadowrocket"))
    }

    @Test
    fun lanClientCheck() {
        assertTrue(HotspotShareServer.isLanClient(InetAddress.getByName("192.168.43.77")))
        assertTrue(HotspotShareServer.isLanClient(InetAddress.getByName("10.1.2.3")))
        assertTrue(HotspotShareServer.isLanClient(InetAddress.getByName("127.0.0.1")))
        assertFalse(HotspotShareServer.isLanClient(InetAddress.getByName("8.8.4.4")))
        assertFalse(HotspotShareServer.isLanClient(null))
    }

    @Test
    fun servesPacAndHelpPageOverHttp() {
        assertTrue(HotspotShareServer.start(0, 10808))
        val port = HotspotShareServer.boundPort

        val pac = get("http://127.0.0.1:$port/proxy.pac")
        assertEquals(200, pac.first)
        assertTrue(pac.second.contains("PROXY 127.0.0.1:10808"))

        val page = get("http://127.0.0.1:$port/")
        assertEquals(200, page.first)
        assertTrue(page.second.contains("http://127.0.0.1:$port/proxy.pac"))

        assertEquals(404, get("http://127.0.0.1:$port/nope").first)

        HotspotShareServer.stop()
        assertFalse(HotspotShareServer.isRunning)
    }

    private fun get(url: String): Pair<Int, String> {
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = 3000
        conn.readTimeout = 3000
        return try {
            val code = conn.responseCode
            val body = if (code == 200) conn.inputStream.bufferedReader().readText() else ""
            code to body
        } finally {
            conn.disconnect()
        }
    }
}
