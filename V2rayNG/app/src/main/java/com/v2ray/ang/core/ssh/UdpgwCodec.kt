package com.v2ray.ang.core.ssh

import java.net.Inet6Address
import java.net.InetAddress

/**
 * badvpn-udpgw wire format, as spoken by tun2socks to `badvpn-udpgw` on the SSH server.
 *
 * Each packet on the TCP stream is a 2-byte little-endian length, then the body:
 * flags (1 byte), connection id (2 bytes, little-endian), address (IPv4: 4 bytes, or IPv6 when
 * [FLAG_IPV6]: 16 bytes; network order), port (2 bytes, network order), then the UDP payload.
 * A keep-alive is a body of flags = [FLAG_KEEPALIVE] and connection id 0 only.
 */
object UdpgwCodec {
    const val FLAG_KEEPALIVE = 1
    const val FLAG_REBIND = 2
    const val FLAG_DNS = 4
    const val FLAG_IPV6 = 8

    /** Largest body the 2-byte length allows. */
    const val MAX_BODY = 0xFFFF

    class Packet(val flags: Int, val conId: Int, val address: InetAddress?, val port: Int, val data: ByteArray)

    /** Length-prefixed packet carrying [data] to [address]:[port] on connection [conId]. */
    fun encode(conId: Int, address: InetAddress, port: Int, data: ByteArray): ByteArray {
        val ip = address.address
        val ipv6 = address is Inet6Address
        val bodyLen = 3 + ip.size + 2 + data.size
        require(bodyLen <= MAX_BODY) { "UDP packet too large for udpgw: ${data.size} bytes" }
        val out = ByteArray(2 + bodyLen)
        out[0] = (bodyLen and 0xFF).toByte()
        out[1] = (bodyLen ushr 8 and 0xFF).toByte()
        out[2] = (if (ipv6) FLAG_IPV6 else 0).toByte()
        out[3] = (conId and 0xFF).toByte()
        out[4] = (conId ushr 8 and 0xFF).toByte()
        System.arraycopy(ip, 0, out, 5, ip.size)
        var o = 5 + ip.size
        out[o++] = (port ushr 8 and 0xFF).toByte()
        out[o++] = (port and 0xFF).toByte()
        System.arraycopy(data, 0, out, o, data.size)
        return out
    }

    /** Length-prefixed keep-alive packet. */
    fun keepAlive(): ByteArray = byteArrayOf(3, 0, FLAG_KEEPALIVE.toByte(), 0, 0)

    /** Reads the little-endian length prefix. */
    fun bodyLength(prefix: ByteArray): Int = (prefix[0].toInt() and 0xFF) or ((prefix[1].toInt() and 0xFF) shl 8)

    /** Parses a body (without the length prefix); null when it is malformed. */
    fun decode(body: ByteArray): Packet? {
        if (body.size < 3) return null
        val flags = body[0].toInt() and 0xFF
        val conId = (body[1].toInt() and 0xFF) or ((body[2].toInt() and 0xFF) shl 8)
        if (flags and FLAG_KEEPALIVE != 0) return Packet(flags, conId, null, 0, ByteArray(0))
        val ipLen = if (flags and FLAG_IPV6 != 0) 16 else 4
        if (body.size < 3 + ipLen + 2) return null
        val address = InetAddress.getByAddress(body.copyOfRange(3, 3 + ipLen))
        val p = 3 + ipLen
        val port = ((body[p].toInt() and 0xFF) shl 8) or (body[p + 1].toInt() and 0xFF)
        return Packet(flags, conId, address, port, body.copyOfRange(p + 2, body.size))
    }
}
