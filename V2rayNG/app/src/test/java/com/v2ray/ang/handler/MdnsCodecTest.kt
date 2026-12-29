package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.Random

class MdnsCodecTest {

    private val name = "tim3ray.local"
    private val ip = byteArrayOf(192.toByte(), 168.toByte(), 43, 1)

    private fun encoded(n: String): ByteArray = ByteArrayOutputStream().apply {
        n.split('.').forEach { write(it.length); write(it.toByteArray()) }
        write(0)
    }.toByteArray()

    private fun query(n: String, type: Int = 1, cls: Int = 1, id: Int = 0x1234, flags: Int = 0): ByteArray =
        byteArrayOf((id shr 8).toByte(), id.toByte(), (flags shr 8).toByte(), flags.toByte(), 0, 1, 0, 0, 0, 0, 0, 0) +
            encoded(n) + byteArrayOf((type shr 8).toByte(), type.toByte(), (cls shr 8).toByte(), cls.toByte())

    private fun parse(b: ByteArray) = MdnsCodec.parseQuery(b, b.size, name)

    @Test
    fun asksForOurName_anyCase() {
        assertEquals(MdnsCodec.Query(0x1234, 1, false), parse(query("tim3ray.local")))
        assertNotNull(parse(query("TIM3Ray.Local")))
        assertNotNull(parse(query(name, type = 28)))
        assertNotNull(parse(query(name, type = 255)))
        assertEquals(true, parse(query(name, cls = 0x8001))?.unicastWanted)
    }

    @Test
    fun otherQuestions_areIgnored() {
        assertNull(parse(query("other.local")))
        assertNull(parse(query("x.tim3ray.local")))
        assertNull(parse(query(name, type = 12)))
        assertNull(parse(query(name, cls = 3)))
        assertNull(parse(query(name, flags = 0x8400)))
        assertNull(parse(query(name, flags = 0x0800)))
    }

    @Test
    fun secondQuestion_withCompressedName_isFound() {
        val first = encoded("printer.local")
        val head = byteArrayOf(0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0)
        // "tim3ray" + pointer to "local" inside the first name (12 + 1 + 7)
        val second = byteArrayOf(7) + "tim3ray".toByteArray() + byteArrayOf(0xc0.toByte(), 20)
        val packet = head + first + byteArrayOf(0, 1, 0, 1) + second + byteArrayOf(0, 1, 0, 1)
        assertEquals(1, parse(packet)?.type)
    }

    @Test
    fun malformedPackets_neverThrowOrLoop() {
        assertNull(MdnsCodec.parseQuery(ByteArray(0), 0, name))
        assertNull(MdnsCodec.parseQuery(ByteArray(4), 12, name))
        val good = query(name)
        for (n in 0 until good.size) assertNull(MdnsCodec.parseQuery(good, n, name), "cut at $n")
        // a name that points at itself
        val loop = byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0xc0.toByte(), 12, 0, 1, 0, 1)
        assertNull(parse(loop))
        val random = Random(7)
        repeat(20_000) {
            val b = ByteArray(random.nextInt(80)).also(random::nextBytes)
            if (b.size > 5) { b[2] = 0; b[3] = 0; b[4] = 0; b[5] = 1 }
            MdnsCodec.parseQuery(b, b.size, name)
        }
    }

    @Test
    fun multicastAnswer_bytes() {
        val r = MdnsCodec.response(name, ip, MdnsCodec.Query(0x1234, 1, false), legacy = false)
        val n = encoded(name)
        assertArrayEquals(byteArrayOf(0, 0, 0x84.toByte(), 0, 0, 0, 0, 1, 0, 0, 0, 1), r.copyOf(12))
        val record = n + byteArrayOf(0, 1, 0x80.toByte(), 1, 0, 0, 0, 120, 0, 4) + ip
        assertArrayEquals(record, r.copyOfRange(12, 12 + record.size))
        val nsec = n + byteArrayOf(0, 47, 0x80.toByte(), 1, 0, 0, 0, 120, 0, (n.size + 3).toByte()) + n + byteArrayOf(0, 1, 0x40)
        assertArrayEquals(nsec, r.copyOfRange(12 + record.size, r.size))
    }

    @Test
    fun plainResolver_getsItsIdAndQuestionBack() {
        val r = MdnsCodec.response(name, ip, MdnsCodec.Query(0x1234, 1, false), legacy = true)
        assertArrayEquals(byteArrayOf(0x12, 0x34, 0x84.toByte(), 0, 0, 1, 0, 1), r.copyOf(8))
        val q = encoded(name) + byteArrayOf(0, 1, 0, 1)
        assertArrayEquals(q, r.copyOfRange(12, 12 + q.size))
        // class without the cache-flush bit, short lifetime
        val rec = 12 + q.size + encoded(name).size
        assertArrayEquals(byteArrayOf(0, 1, 0, 1, 0, 0, 0, 10), r.copyOfRange(rec, rec + 8))
    }

    @Test
    fun ipv6Question_isAnsweredWithIpv4Only() {
        val r = MdnsCodec.response(name, ip, MdnsCodec.Query(0, 28, false), legacy = false)
        val n = encoded(name)
        assertArrayEquals(byteArrayOf(0, 47), r.copyOfRange(12 + n.size, 14 + n.size))
    }
}
