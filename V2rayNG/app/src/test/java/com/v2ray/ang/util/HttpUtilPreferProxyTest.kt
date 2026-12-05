package com.v2ray.ang.util

import com.v2ray.ang.dto.UrlContentRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HttpUtilPreferProxyTest {

    private val url = "https://api.example.test/promo.json"

    /** Records each request and answers by whether it went through the proxy. */
    private class FakeFetch(
        private val viaProxy: String?,
        private val direct: String?,
    ) : (UrlContentRequest) -> String? {
        val calls = mutableListOf<UrlContentRequest>()
        override fun invoke(request: UrlContentRequest): String? {
            calls += request
            return if (request.httpPort != 0) viaProxy else direct
        }
    }

    @Test
    fun proxySuccess_returnsProxyBody_andSkipsDirect() {
        val fetch = FakeFetch(viaProxy = "tunnel", direct = "direct")
        val result = HttpUtil.getUrlContentPreferProxy(url, 8000, 10809, "u", "p", fetch)
        assertEquals("tunnel", result)
        assertEquals(1, fetch.calls.size)
        assertEquals(10809, fetch.calls[0].httpPort)
        assertEquals("u", fetch.calls[0].proxyUsername)
        assertEquals("p", fetch.calls[0].proxyPassword)
        assertEquals(8000, fetch.calls[0].timeout)
    }

    @Test
    fun proxyEmptyBody_countsAsSuccess_andSkipsDirect() {
        val fetch = FakeFetch(viaProxy = "", direct = "direct")
        assertEquals("", HttpUtil.getUrlContentPreferProxy(url, 8000, 10809, null, null, fetch))
        assertEquals(1, fetch.calls.size)
    }

    @Test
    fun proxyFails_fallsBackToDirect() {
        val fetch = FakeFetch(viaProxy = null, direct = "direct")
        assertEquals("direct", HttpUtil.getUrlContentPreferProxy(url, 8000, 10809, null, null, fetch))
        assertEquals(2, fetch.calls.size)
        assertEquals(0, fetch.calls[1].httpPort)
        assertNull(fetch.calls[1].proxyUsername)
    }

    @Test
    fun noProxyPort_goesDirectOnly() {
        val fetch = FakeFetch(viaProxy = "tunnel", direct = "direct")
        assertEquals("direct", HttpUtil.getUrlContentPreferProxy(url, 8000, 0, null, null, fetch))
        assertEquals(1, fetch.calls.size)
        assertEquals(0, fetch.calls[0].httpPort)
    }

    @Test
    fun file_tunnelFirst_thenDirect_withSameRequests() {
        val seen = mutableListOf<UrlContentRequest>()
        val target = java.io.File("unused.img")
        val viaTunnel = HttpUtil.getUrlToFilePreferProxy(url, 15000, 10809, "u", "p", target, 1000, 25000) { r ->
            seen += r; if (r.httpPort != 0) target else null
        }
        assertEquals(target, viaTunnel)
        assertEquals(1, seen.size)
        assertEquals(10809, seen[0].httpPort)

        seen.clear()
        val viaDirect = HttpUtil.getUrlToFilePreferProxy(url, 15000, 10809, null, null, target, 1000, 25000) { r ->
            seen += r; if (r.httpPort == 0) target else null
        }
        assertEquals(target, viaDirect)
        assertEquals(2, seen.size)
        assertEquals(0, seen[1].httpPort)

        assertNull(HttpUtil.getUrlToFilePreferProxy(url, 15000, 10809, null, null, target, 1000, 25000) { null })
    }

    @Test
    fun bothFail_returnsNull() {
        val fetch = FakeFetch(viaProxy = null, direct = null)
        assertNull(HttpUtil.getUrlContentPreferProxy(url, 8000, 10809, null, null, fetch))
        assertEquals(2, fetch.calls.size)
    }
}
