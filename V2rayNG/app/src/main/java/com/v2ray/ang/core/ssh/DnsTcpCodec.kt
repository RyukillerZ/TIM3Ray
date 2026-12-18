package com.v2ray.ang.core.ssh

/**
 * DNS over TCP framing (RFC 1035 4.2.2: a two-byte big-endian length before each message) and
 * the transaction-id rewrite that lets one TCP connection carry queries from many apps.
 * Pure JVM so it is unit-tested directly.
 */
object DnsTcpCodec {
    /** A DNS message is at least its 12-byte header. */
    const val HEADER_SIZE = 12

    /** The transaction id of a DNS message, or -1 when it is too short to be one. */
    fun id(message: ByteArray): Int =
        if (message.size < HEADER_SIZE) -1 else ((message[0].toInt() and 0xFF) shl 8) or (message[1].toInt() and 0xFF)

    /** A copy of [message] with its transaction id set to [id]. */
    fun withId(message: ByteArray, id: Int): ByteArray = message.copyOf().also {
        it[0] = (id ushr 8).toByte()
        it[1] = id.toByte()
    }

    /** [message] with its two-byte length prefix, ready to write to the TCP stream. */
    fun frame(message: ByteArray): ByteArray {
        require(message.size in HEADER_SIZE..0xFFFF) { "DNS message size ${message.size}" }
        return byteArrayOf((message.size ushr 8).toByte(), message.size.toByte()) + message
    }

    /** The message length announced by a two-byte prefix. */
    fun length(prefix: ByteArray): Int = ((prefix[0].toInt() and 0xFF) shl 8) or (prefix[1].toInt() and 0xFF)
}
