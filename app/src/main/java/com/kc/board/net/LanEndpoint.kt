package com.kc.board.net

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

private val localInterfacePrefixes = listOf("wlan", "wifi", "ap", "softap", "swlan", "eth", "bridge", "br", "en", "rndis", "usb", "p2p")
internal fun isLanInterfaceName(name: String): Boolean = localInterfacePrefixes.any { name.startsWith(it, ignoreCase = true) }

/** A single, explicit numeric destination. Parsing a room invitation never performs a DNS lookup. */
class LanEndpoint private constructor(val host: String, val port: Int) {
    val address: String get() = if (':' in host) "[$host]:$port" else "$host:$port"
    /** An IPv6 zone identifies an interface on this device and must be chosen anew by an invitee. */
    fun forSharing(): LanEndpoint = if ('%' in host) LanEndpoint(host.substringBefore('%'), port) else this

    override fun equals(other: Any?): Boolean = other is LanEndpoint && host == other.host && port == other.port
    override fun hashCode(): Int = 31 * host.hashCode() + port

    companion object {
        fun parse(value: String): LanEndpoint? {
            val raw = value.trim()
            if (raw.length !in 3..100) return null
            val split = if (raw.startsWith('[')) {
                val end = raw.indexOf("]:")
                if (end < 2) return null
                raw.substring(1, end) to raw.substring(end + 2)
            } else {
                if (raw.count { it == ':' } != 1) return null
                raw.substringBefore(':') to raw.substringAfter(':')
            }
            if (!split.second.matches(Regex("[1-9][0-9]{0,4}"))) return null
            return from(split.first, split.second.toInt())
        }

        fun from(host: String, port: Int): LanEndpoint? {
            if (host.length !in 2..82 || port !in 1..65535) return null
            val numeric = host.substringBefore('%')
            val scope = host.substringAfter('%', "")
            if ('%' in host && (':' !in numeric || !scope.matches(Regex("[a-zA-Z0-9_.-]{1,32}")))) return null
            val address = if (':' in numeric) {
                if (!numeric.matches(Regex("[a-fA-F0-9:.]{2,45}"))) return null
                runCatching { InetAddress.getByName(numeric) }.getOrNull() as? Inet6Address ?: return null
            } else {
                val parts = numeric.split('.')
                if (parts.size != 4 || parts.any { !it.matches(Regex("0|[1-9][0-9]{0,2}")) || it.toInt() > 255 }) return null
                InetAddress.getByAddress(ByteArray(4) { parts[it].toInt().toByte() })
            }
            if (address.isAnyLocalAddress || address.isMulticastAddress || address is Inet4Address && (address.address[0].toInt() and 255) >= 240) return null
            if (scope.isNotEmpty() && !address.isLinkLocalAddress) return null
            return LanEndpoint(numeric.lowercase() + if (scope.isEmpty()) "" else "%$scope", port)
        }
    }
}
