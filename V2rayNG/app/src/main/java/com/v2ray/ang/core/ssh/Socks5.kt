package com.v2ray.ang.core.ssh

import java.net.Inet6Address
import java.net.InetAddress

/** SOCKS5 pieces (RFC 1928, RFC 1929) for the tunnel's loopback server that Xray connects to. */
object Socks5 {
    const val VERSION = 5
    const val METHOD_USER_PASS = 2
    const val METHOD_NONE_ACCEPTABLE = 0xFF
    const val CMD_CONNECT = 1
    const val CMD_UDP_ASSOCIATE = 3
    const val ATYP_IPV4 = 1
    const val ATYP_DOMAIN = 3
    const val ATYP_IPV6 = 4

    const val REPLY_OK = 0
    const val REPLY_FAILURE = 1
    const val REPLY_HOST_UNREACHABLE = 4
    const val REPLY_REFUSED = 5
    const val REPLY_COMMAND_NOT_SUPPORTED = 7

    /** Destination of a request or datagram: either [address] or [domain] is set. */
    class Target(val address: InetAddress?, val domain: String?, val port: Int) {
        val host: String get() = domain ?: address!!.hostAddress!!
        override fun toString(): String = SshPayload.hostPort(host, port)
    }

    /** A parsed UDP datagram from the client: [data] starts at [dataOffset] of the original buffer. */
    class UdpRequest(val target: Target, val dataOffset: Int)

    /** Reply to a request; the bound address is 0.0.0.0:0 unless given. */
    fun reply(code: Int, bound: InetAddress? = null, boundPort: Int = 0): ByteArray {
        val addr = bound ?: InetAddress.getByAddress(ByteArray(4))
        val ip = addr.address
        val out = ByteArray(4 + ip.size + 2)
        out[0] = VERSION.toByte()
        out[1] = code.toByte()
        out[2] = 0
        out[3] = (if (addr is Inet6Address) ATYP_IPV6 else ATYP_IPV4).toByte()
        System.arraycopy(ip, 0, out, 4, ip.size)
        out[4 + ip.size] = (boundPort ushr 8 and 0xFF).toByte()
        out[5 + ip.size] = (boundPort and 0xFF).toByte()
        return out
    }

    /**
     * Parses a SOCKS5 UDP datagram (RSV RSV FRAG ATYP DST.ADDR DST.PORT DATA).
     * Fragmented datagrams (FRAG != 0) and malformed ones return null.
     */
    fun parseUdp(buf: ByteArray, length: Int): UdpRequest? {
        if (length < 4 || buf[2].toInt() != 0) return null
        val (target, end) = parseAddress(buf, 3, length) ?: return null
        return UdpRequest(target, end)
    }

    /** Parses ATYP, address and port starting at [offset]; returns the target and the offset after it. */
    fun parseAddress(buf: ByteArray, offset: Int, length: Int): Pair<Target, Int>? {
        if (offset >= length) return null
        var p = offset + 1
        val target: Target
        when (buf[offset].toInt()) {
            ATYP_IPV4 -> {
                if (p + 4 + 2 > length) return null
                val addr = InetAddress.getByAddress(buf.copyOfRange(p, p + 4))
                p += 4
                target = Target(addr, null, port(buf, p))
            }
            ATYP_IPV6 -> {
                if (p + 16 + 2 > length) return null
                val addr = InetAddress.getByAddress(buf.copyOfRange(p, p + 16))
                p += 16
                target = Target(addr, null, port(buf, p))
            }
            ATYP_DOMAIN -> {
                if (p >= length) return null
                val len = buf[p].toInt() and 0xFF
                p += 1
                if (len == 0 || p + len + 2 > length) return null
                val domain = String(buf, p, len, Charsets.ISO_8859_1)
                p += len
                target = Target(null, domain, port(buf, p))
            }
            else -> return null
        }
        return target to (p + 2)
    }

    /** SOCKS5 UDP header for a reply from [from]:[port], followed by [data]. */
    fun udpPacket(from: InetAddress, port: Int, data: ByteArray): ByteArray {
        val ip = from.address
        val out = ByteArray(4 + ip.size + 2 + data.size)
        out[3] = (if (from is Inet6Address) ATYP_IPV6 else ATYP_IPV4).toByte()
        System.arraycopy(ip, 0, out, 4, ip.size)
        out[4 + ip.size] = (port ushr 8 and 0xFF).toByte()
        out[5 + ip.size] = (port and 0xFF).toByte()
        System.arraycopy(data, 0, out, 6 + ip.size, data.size)
        return out
    }

    private fun port(buf: ByteArray, p: Int): Int = ((buf[p].toInt() and 0xFF) shl 8) or (buf[p + 1].toInt() and 0xFF)
}
