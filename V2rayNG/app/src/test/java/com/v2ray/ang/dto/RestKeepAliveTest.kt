package com.v2ray.ang.dto

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.V2rayConfig.OutboundBean
import com.v2ray.ang.dto.V2rayConfig.OutboundBean.StreamSettingsBean
import com.v2ray.ang.dto.V2rayConfig.OutboundBean.StreamSettingsBean.SockoptBean
import com.v2ray.ang.util.JsonUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RestKeepAliveTest {

    private fun outbound(protocol: String, address: String? = null, stream: StreamSettingsBean? = StreamSettingsBean()) =
        OutboundBean(
            protocol = protocol,
            settings = address?.let { OutboundBean.OutSettingsBean(address = it) },
            streamSettings = stream,
        )

    private fun rested(vararg outbounds: OutboundBean) = V2rayConfig(
        log = V2rayConfig.LogBean(),
        inbounds = arrayListOf(),
        outbounds = arrayListOf(*outbounds),
        routing = V2rayConfig.RoutingBean(domainStrategy = "AsIs", rules = arrayListOf()),
    ).apply { restKeepAlive() }.outbounds

    @Test
    fun serverConnections_giveASignOfLifeOnce_beforeTheyEnd() {
        val sockopt = rested(outbound("vless", "1.2.3.4")).single().streamSettings?.sockopt
        assertEquals(150, sockopt?.tcpKeepAliveIdle)
        assertEquals(150, sockopt?.tcpKeepAliveInterval)
    }

    @Test
    fun whatIsSetAlready_stays() {
        val own = StreamSettingsBean(sockopt = SockoptBean(tcpKeepAliveIdle = 30, domainStrategy = "UseIP"))
        val sockopt = rested(outbound("vless", "1.2.3.4", own)).single().streamSettings?.sockopt
        assertEquals(30, sockopt?.tcpKeepAliveIdle)
        assertNull(sockopt?.tcpKeepAliveInterval)
        assertEquals("UseIP", sockopt?.domainStrategy)
    }

    @Test
    fun otherSocketOptions_areKept() {
        val own = StreamSettingsBean(sockopt = SockoptBean(domainStrategy = "UseIP", mark = 7))
        val sockopt = rested(outbound("trojan", "example.org", own)).single().streamSettings?.sockopt
        assertEquals("UseIP", sockopt?.domainStrategy)
        assertEquals(7, sockopt?.mark)
        assertEquals(150, sockopt?.tcpKeepAliveIdle)
    }

    @Test
    fun directBlockedAndSshInThePhone_areLeftAlone() {
        val done = rested(
            outbound("freedom"), outbound("blackhole", stream = null),
            outbound("socks", AppConfig.LOOPBACK), outbound("vless", "1.2.3.4", stream = null),
        )
        assertTrue(done.all { it.streamSettings?.sockopt == null })
    }

    @Test
    fun theCoreGetsTheNamesItKnows() {
        val json = JsonUtil.toJson(rested(outbound("vless", "1.2.3.4")).single())
        assertTrue(json.contains("\"tcpKeepAliveIdle\":150"))
        assertTrue(json.contains("\"tcpKeepAliveInterval\":150"))
        assertFalse(json.contains("KEEPALIVE_S"))
    }
}
