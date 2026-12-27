package me.leaver.rexpocket.core

/**
 * A host as typed on the phone. The scheme, the port and whether the address lives on the tailnet
 * all follow from the address itself, so adding a host is one field and no switches.
 */
data class HostAddress(
    val host: String,
    val port: Int,
    val plaintext: Boolean,
    val viaTailscale: Boolean,
    /** True for `ssh://` addresses, where the account is asked for beside the address. */
    val viaSsh: Boolean = false,
    /** The account when the address itself names one, as in `ssh://user@host`. */
    val sshUser: String? = null,
)

object HostAddressParser {
    /** Rex's own port for a plaintext connection. */
    const val PLAIN_PORT = 7297

    /** TLS below this port is what a tailnet host exposed over HTTPS answers on. */
    const val TLS_PORT = 443

    /** SSH's own port. */
    const val SSH_PORT = 22

    private val SCHEME_PREFIXES = arrayOf("https://", "http://", "wss://", "ws://", "ssh://")

    /**
     * Reads `host`, `host:port` or a whole URL. `ssh://user@host[:port]` reaches Rex through that
     * machine's SSH daemon instead of a Rex port, and then the address names no Rex port at all.
     * A name under `.ts.net`, a `100.64/10` address or a Tailscale IPv6 address is reached through
     * the built-in node, and then TLS on 443 is assumed unless the address names another port.
     */
    fun parse(raw: String): HostAddress? {
        var text = raw.trim()
        if (text.isEmpty()) return null

        var scheme: String? = null
        for (prefix in SCHEME_PREFIXES) {
            if (text.startsWith(prefix, ignoreCase = true)) {
                scheme = prefix.substring(0, prefix.length - 3)
                text = text.substring(prefix.length)
                break
            }
        }
        text = text.substringBefore('/').substringBefore('?').substringBefore('#').trim()
        if (text.isEmpty()) return null

        if (scheme == "ssh") return parseSsh(text)
        if ('@' in text) return null

        val (rawHost, portText) = splitHostPort(text) ?: return null
        val host = normalizeHost(rawHost) ?: return null
        val explicitPort = portText?.let { it.toIntOrNull()?.takeIf { port -> port in 1..65535 } }
        if (portText != null && explicitPort == null) return null

        val tailnet = isTailnet(host)
        val plaintext = when {
            scheme != null -> scheme == "http" || scheme == "ws"
            explicitPort != null -> explicitPort != TLS_PORT
            else -> !tailnet
        }
        val port = explicitPort ?: if (plaintext) PLAIN_PORT else TLS_PORT
        return HostAddress(host, port, plaintext, tailnet)
    }

    /**
     * `ssh://host[:port]` or `ssh://user@host[:port]`. The account may be named here or typed in its
     * own field; a phone has no useful default one, so one of the two is required.
     */
    private fun parseSsh(text: String): HostAddress? {
        val at = text.lastIndexOf('@')
        if (at == 0 || at == text.lastIndex) return null
        val user = if (at > 0) text.substring(0, at).trim() else null
        if (user != null && (user.isEmpty() || user.any { it.isWhitespace() || it == '@' })) return null
        val rest = if (at > 0) text.substring(at + 1) else text
        val (rawHost, portText) = splitHostPort(rest) ?: return null
        val host = normalizeHost(rawHost) ?: return null
        val port = if (portText == null) {
            SSH_PORT
        } else {
            portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        }
        return HostAddress(
            host,
            port,
            plaintext = true,
            viaTailscale = isTailnet(host),
            viaSsh = true,
            sshUser = user,
        )
    }

    /** A MagicDNS name, a `100.64/10` address or one of the Tailscale IPv6 addresses. */
    fun isTailnet(host: String): Boolean {
        val name = host.trim().trim('[', ']').trimEnd('.').lowercase()
        if (name.length > ".ts.net".length && name.endsWith(".ts.net")) return true
        if (name.startsWith("fd7a:115c:a1e0:")) return true
        val packed = parseIpv4Packed(name)
        if (packed < 0L) return false
        return ((packed ushr 24) and 0xFFL) == 100L && ((packed ushr 16) and 0xFFL) in 64L..127L
    }

    /** Strips trailing DNS root dots so TLS SNI (RFC 6066) stays valid; validates IPv6 literals. */
    private fun normalizeHost(host: String): String? {
        if (host.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f }) return null
        if (host.startsWith('[') || host.count { it == ':' } > 1) {
            return host.takeIf { isIpv6Literal(it.trim('[', ']')) }
        }
        val clean = host.trimEnd('.')
        return clean.takeIf { it.isNotEmpty() && !it.startsWith('.') }
    }

    /** Splits `host:port`, keeping an IPv6 literal in brackets or bare multi-colon form as the host. */
    private fun splitHostPort(text: String): Pair<String, String?>? {
        if (text.startsWith('[')) {
            val close = text.indexOf(']')
            if (close <= 1) return null
            val host = text.substring(0, close + 1)
            val rest = text.substring(close + 1)
            return when {
                rest.isEmpty() -> host to null
                rest.startsWith(':') -> host to rest.substring(1)
                else -> null
            }
        }
        val colons = text.count { it == ':' }
        if (colons > 1) return text to null
        if (colons == 1) {
            val colon = text.indexOf(':')
            if (colon == 0) return null
            val tail = text.substring(colon + 1)
            if (tail.isNotEmpty() && tail.all { it.isDigit() }) return text.substring(0, colon) to tail
            return null
        }
        return text to null
    }
}

/** Parses an IPv4 dotted-quad slice into a packed unsigned 32-bit [Long], or `-1L` if invalid. */
internal fun parseIpv4Packed(name: String, start: Int = 0, end: Int = name.length): Long {
    if (start >= end) return -1L
    var packed = 0L
    var octets = 0
    var i = start
    while (i < end) {
        if (octets == 4) return -1L
        var value = 0
        var digits = 0
        while (i < end) {
            val c = name[i]
            if (c == '.') break
            if (c !in '0'..'9') return -1L
            value = value * 10 + (c - '0')
            if (value > 255) return -1L
            digits++
            i++
        }
        if (digits == 0) return -1L
        packed = (packed shl 8) or value.toLong()
        octets++
        if (i < end) {
            i++
            if (i == end) return -1L
        }
    }
    return if (octets == 4) packed else -1L
}
