package com.v2ray.ang.core.ssh

/**
 * HTTP Injector style payload: placeholders expanded, then cut into the pieces sent one by one.
 *
 * Placeholders (case-insensitive): [crlf] [lf] [cr] [lfcr], [host] [port], [host_port] and [ssh]
 * (= host:port), [protocol] (HTTP/1.1), [method] (CONNECT), [raw] and [netData]
 * (= CONNECT host:port HTTP/1.1), [ua] and [user_agent].
 * Split markers: [split] and [instant_split] send the next piece as its own write; [delay_split]
 * and [split_delay] also wait [DELAY_SPLIT_MS] first. Unknown [words] are sent as written.
 */
object SshPayload {
    const val DEFAULT_PROXY_PAYLOAD = "CONNECT [host_port] [protocol][crlf][crlf]"
    const val DELAY_SPLIT_MS = 1000L
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    /** One piece to write; wait [delayBeforeMs] before writing it. */
    class Fragment(val bytes: ByteArray, val delayBeforeMs: Long) {
        val text: String get() = String(bytes, Charsets.ISO_8859_1)
    }

    private val splitRegex = Regex("""\[(split|instant_split|delay_split|split_delay)]""", RegexOption.IGNORE_CASE)
    private val placeholderRegex = Regex("""\[([A-Za-z_]+)]""")

    /** host:port, with brackets for an IPv6 literal. */
    fun hostPort(host: String, port: Int): String =
        if (host.contains(':') && !host.startsWith("[")) "[$host]:$port" else "$host:$port"

    fun expand(payload: String, host: String, port: Int): List<Fragment> {
        if (payload.isEmpty()) return emptyList()
        val fragments = ArrayList<Fragment>()
        var start = 0
        var pendingDelay = 0L
        for (match in splitRegex.findAll(payload)) {
            addFragment(fragments, payload.substring(start, match.range.first), pendingDelay, host, port)
            val marker = match.groupValues[1].lowercase()
            pendingDelay = if (marker == "delay_split" || marker == "split_delay") DELAY_SPLIT_MS else 0L
            start = match.range.last + 1
        }
        addFragment(fragments, payload.substring(start), pendingDelay, host, port)
        return fragments
    }

    private fun addFragment(out: MutableList<Fragment>, piece: String, delay: Long, host: String, port: Int) {
        val text = replacePlaceholders(piece, host, port)
        if (text.isEmpty()) return
        // A delay belongs to the piece after the marker, even when an empty piece is skipped.
        out.add(Fragment(text.toByteArray(Charsets.ISO_8859_1), delay))
    }

    fun replacePlaceholders(text: String, host: String, port: Int): String {
        val hp = hostPort(host, port)
        return placeholderRegex.replace(text) { m ->
            when (m.groupValues[1].lowercase()) {
                "crlf" -> "\r\n"
                "lf" -> "\n"
                "cr" -> "\r"
                "lfcr" -> "\n\r"
                "host" -> host
                "port" -> port.toString()
                "host_port", "ssh" -> hp
                "protocol" -> "HTTP/1.1"
                "method" -> "CONNECT"
                "raw", "netdata" -> "CONNECT $hp HTTP/1.1"
                "ua", "user_agent" -> USER_AGENT
                else -> m.value
            }
        }
    }
}
