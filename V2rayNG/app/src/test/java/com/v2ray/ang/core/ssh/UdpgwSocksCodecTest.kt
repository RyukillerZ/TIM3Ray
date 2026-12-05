package com.v2ray.ang.core.ssh

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.net.InetAddress

class UdpgwSocksCodecTest {

    @Test
    fun udpgw_ipv4_wireLayout_andRoundTrip() {
        val data = byteArrayOf(9, 8, 7)
        val pkt = UdpgwCodec.encode(0x0102, InetAddress.getByName("1.2.3.4"), 53, data)
        // len=12 LE, flags 0, conid 0x0102 LE, 1.2.3.4, port 53 BE, data
        assertArrayEquals(byteArrayOf(12, 0, 0, 2, 1, 1, 2, 3, 4, 0, 53, 9, 8, 7), pkt)
        assertEquals(12, UdpgwCodec.bodyLength(pkt.copyOfRange(0, 2)))
        val back = UdpgwCodec.decode(pkt.copyOfRange(2, pkt.size))!!
        assertEquals(0x0102, back.conId)
        assertEquals("1.2.3.4", back.address!!.hostAddress)
        assertEquals(53, back.port)
        assertArrayEquals(data, back.data)
    }

    @Test
    fun udpgw_ipv6_keepAlive_andMalformed() {
        val pkt = UdpgwCodec.encode(65535, InetAddress.getByName("2001:db8::7"), 443, byteArrayOf(1))
        assertEquals(UdpgwCodec.FLAG_IPV6, pkt[2].toInt())
        val back = UdpgwCodec.decode(pkt.copyOfRange(2, pkt.size))!!
        assertEquals(65535, back.conId)
        assertEquals(InetAddress.getByName("2001:db8::7"), back.address)
        assertEquals(443, back.port)

        assertArrayEquals(byteArrayOf(3, 0, 1, 0, 0), UdpgwCodec.keepAlive())
        assertEquals(UdpgwCodec.FLAG_KEEPALIVE, UdpgwCodec.decode(byteArrayOf(1, 0, 0))!!.flags)
        assertNull(UdpgwCodec.decode(byteArrayOf(0, 1)))
        assertNull(UdpgwCodec.decode(byteArrayOf(0, 1, 0, 1, 2, 3)))
    }

    @Test
    fun socks_reply_andUdpRoundTrip() {
        assertArrayEquals(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0x1F, 0x90.toByte()),
            Socks5.reply(Socks5.REPLY_OK, InetAddress.getByName("127.0.0.1"), 8080))
        assertArrayEquals(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0), Socks5.reply(Socks5.REPLY_COMMAND_NOT_SUPPORTED))

        val packet = Socks5.udpPacket(InetAddress.getByName("8.8.4.4"), 123, byteArrayOf(42, 43))
        val req = Socks5.parseUdp(packet, packet.size)!!
        assertEquals("8.8.4.4", req.target.host)
        assertEquals(123, req.target.port)
        assertArrayEquals(byteArrayOf(42, 43), packet.copyOfRange(req.dataOffset, packet.size))
    }

    @Test
    fun socks_udpDomain_fragmentAndTruncatedRejected() {
        val domain = "time.example"
        val buf = byteArrayOf(0, 0, 0, 3, domain.length.toByte()) + domain.toByteArray() + byteArrayOf(0, 123, 77)
        val req = Socks5.parseUdp(buf, buf.size)!!
        assertEquals(domain, req.target.domain)
        assertEquals(123, req.target.port)
        assertEquals(buf.size - 1, req.dataOffset)

        val fragmented = buf.copyOf().also { it[2] = 1 }
        assertNull(Socks5.parseUdp(fragmented, fragmented.size))
        assertNull(Socks5.parseUdp(buf, 7))
        assertNull(Socks5.parseUdp(byteArrayOf(0, 0, 0, 9, 1, 2, 3, 4, 0, 1), 10))
    }
}
