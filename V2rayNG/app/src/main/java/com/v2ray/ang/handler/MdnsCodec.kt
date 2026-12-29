package com.v2ray.ang.handler

import java.io.ByteArrayOutputStream

/**
 * TIM3Ray: the little of multicast DNS (RFC 6762) needed to answer "who is tim3ray.local?" on the
 * phone's own hotspot. Pure JVM; [HotspotNameResponder] owns the socket.
 */
object MdnsCodec {
    const val PORT = 5353
    const val GROUP = "224.0.0.251"

    private const val TYPE_A = 1
    private const val TYPE_AAAA = 28
    private const val TYPE_NSEC = 47
    private const val TYPE_ANY = 255
    private const val CLASS_IN = 1
    private const val CLASS_ANY = 255
    private const val TOP_BIT = 0x8000
    private const val TTL_S = 120

    /** One-shot resolvers must not cache long (RFC 6762 section 6.7). */
    private const val LEGACY_TTL_S = 10
    private const val MAX_QUESTIONS = 32

    data class Query(
        val id: Int,
        val type: Int,
        /** The asker wants the answer sent to it alone. */
        val unicastWanted: Boolean,
    )

    /** The first question about [name] this responder can answer in [data], or null. */
    fun parseQuery(data: ByteArray, length: Int, name: String): Query? {
        if (length < 12 || length > data.size) return null
        fun u8(i: Int) = data[i].toInt() and 0xff
        fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
        // Only standard queries: response bit clear, opcode 0.
        if (u16(2) and 0xf800 != 0) return null
        val questions = u16(4)
        if (questions == 0 || questions > MAX_QUESTIONS) return null
        var at = 12
        repeat(questions) {
            val (found, next) = readName(data, length, at) ?: return null
            if (next + 4 > length) return null
            val type = u16(next)
            val cls = u16(next + 2)
            at = next + 4
            val inClass = (cls and TOP_BIT.inv() and 0xffff).let { it == CLASS_IN || it == CLASS_ANY }
            if (inClass && found.equals(name, ignoreCase = true) && (type == TYPE_A || type == TYPE_AAAA || type == TYPE_ANY)) {
                return Query(u16(0), type, cls and TOP_BIT != 0)
            }
        }
        return null
    }

    /** Reads a name with compression pointers; returns it and the position after it, or null when malformed. */
    private fun readName(data: ByteArray, length: Int, start: Int): Pair<String, Int>? {
        val out = StringBuilder()
        var at = start
        var after = -1
        var jumps = 0
        while (true) {
            if (at >= length) return null
            val len = data[at].toInt() and 0xff
            when {
                len == 0 -> return out.toString() to (if (after >= 0) after else at + 1)
                len and 0xc0 == 0xc0 -> {
                    if (at + 1 >= length || ++jumps > 10) return null
                    if (after < 0) after = at + 2
                    at = ((len and 0x3f) shl 8) or (data[at + 1].toInt() and 0xff)
                }
                len and 0xc0 != 0 -> return null
                else -> {
                    if (at + 1 + len > length || out.length + len > 255) return null
                    if (out.isNotEmpty()) out.append('.')
                    out.append(String(data, at + 1, len, Charsets.UTF_8))
                    at += 1 + len
                }
            }
        }
    }

    /**
     * The answer: [name] is [ipv4] (4 bytes) and has no IPv6 address, said outright so the other
     * device does not wait for one. [legacy] is set for a plain resolver (source port not 5353),
     * which needs its ID and question repeated.
     */
    fun response(name: String, ipv4: ByteArray, query: Query?, legacy: Boolean): ByteArray {
        require(ipv4.size == 4) { "IPv4 address expected" }
        val out = ByteArrayOutputStream(128)
        fun u16(v: Int) { out.write(v shr 8 and 0xff); out.write(v and 0xff) }
        fun u32(v: Int) { u16(v ushr 16); u16(v and 0xffff) }
        val nameBytes = encodeName(name)
        val cls = if (legacy) CLASS_IN else CLASS_IN or TOP_BIT
        val ttl = if (legacy) LEGACY_TTL_S else TTL_S
        val wantsOnlyAaaa = query?.type == TYPE_AAAA

        fun addressRecord() {
            out.write(nameBytes); u16(TYPE_A); u16(cls); u32(ttl); u16(4); out.write(ipv4)
        }
        fun onlyIpv4Record() {
            // NSEC: the only record type of this name is A (bitmap window 0, one byte, bit 1).
            out.write(nameBytes); u16(TYPE_NSEC); u16(cls); u32(ttl)
            u16(nameBytes.size + 3); out.write(nameBytes); out.write(0); out.write(1); out.write(0x40)
        }

        u16(if (legacy) query?.id ?: 0 else 0)
        u16(0x8400) // response, authoritative
        u16(if (legacy && query != null) 1 else 0)
        u16(1)
        u16(0)
        u16(1)
        if (legacy && query != null) {
            out.write(nameBytes); u16(query.type); u16(CLASS_IN)
        }
        if (wantsOnlyAaaa) { onlyIpv4Record(); addressRecord() } else { addressRecord(); onlyIpv4Record() }
        return out.toByteArray()
    }

    private fun encodeName(name: String): ByteArray {
        val out = ByteArrayOutputStream(name.length + 2)
        name.split('.').forEach { label ->
            val bytes = label.toByteArray(Charsets.UTF_8)
            require(bytes.size in 1..63) { "bad name" }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        return out.toByteArray()
    }
}
