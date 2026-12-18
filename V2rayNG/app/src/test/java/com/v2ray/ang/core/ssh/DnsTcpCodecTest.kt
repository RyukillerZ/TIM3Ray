package com.v2ray.ang.core.ssh

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class DnsTcpCodecTest {

    /** A real query for example.org A, id 0xbeef. */
    private val query = byteArrayOf(
        0xbe.toByte(), 0xef.toByte(), 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x07, 'e'.code.toByte(), 'x'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte(), 'p'.code.toByte(),
        'l'.code.toByte(), 'e'.code.toByte(), 0x03, 'o'.code.toByte(), 'r'.code.toByte(), 'g'.code.toByte(), 0x00,
        0x00, 0x01, 0x00, 0x01,
    )

    @Test
    fun id_readAndRewrite_leavesTheRestAlone() {
        assertEquals(0xbeef, DnsTcpCodec.id(query))
        val moved = DnsTcpCodec.withId(query, 0x0102)
        assertEquals(0x0102, DnsTcpCodec.id(moved))
        assertArrayEquals(query.copyOfRange(2, query.size), moved.copyOfRange(2, moved.size))
        assertEquals(0xbeef, DnsTcpCodec.id(query)) // the original is untouched
        assertEquals(0xbeef, DnsTcpCodec.id(DnsTcpCodec.withId(moved, 0xbeef)))
        assertEquals(-1, DnsTcpCodec.id(ByteArray(11)))
    }

    @Test
    fun frame_prefixesTheBigEndianLength() {
        val framed = DnsTcpCodec.frame(query)
        assertEquals(query.size + 2, framed.size)
        assertEquals(query.size, DnsTcpCodec.length(framed.copyOfRange(0, 2)))
        assertArrayEquals(query, framed.copyOfRange(2, framed.size))
        val big = ByteArray(300).also { it[0] = 1 }
        assertEquals(300, DnsTcpCodec.length(DnsTcpCodec.frame(big)))
        assertEquals(0x0100 + 0x2c, DnsTcpCodec.length(byteArrayOf(0x01, 0x2c)))
        assertThrows(IllegalArgumentException::class.java) { DnsTcpCodec.frame(ByteArray(5)) }
    }
}
