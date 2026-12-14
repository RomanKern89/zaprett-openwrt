package io.github.romankern89.zaprett.engine

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/** Destination of a SOCKS5 UDP datagram: either a literal address or a host name to resolve. */
data class UdpTarget(val host: String, val address: InetAddress?, val port: Int)

/** A parsed SOCKS5 UDP request (RFC 1928 §7): header bytes are kept to build the reply exactly. */
class Socks5UdpPacket(val target: UdpTarget, val header: ByteArray, val payloadOffset: Int)

/** Encoding and decoding of the SOCKS5 UDP request header. Pure functions, covered by unit tests. */
object Socks5Udp {
    private const val ATYP_IPV4 = 1
    private const val ATYP_DOMAIN = 3
    private const val ATYP_IPV6 = 4

    /**
     * Parses `RSV(2) FRAG(1) ATYP(1) DST.ADDR DST.PORT(2) DATA` from [buf] (length [len]).
     * Returns null for malformed packets and for fragments (FRAG != 0), which are dropped as the RFC allows.
     */
    fun parse(buf: ByteArray, len: Int): Socks5UdpPacket? {
        if (len < 4) return null
        if (buf[0].toInt() != 0 || buf[1].toInt() != 0) return null
        if (buf[2].toInt() != 0) return null
        val atyp = buf[3].toInt() and 0xFF
        var off = 4
        val target: UdpTarget
        when (atyp) {
            ATYP_IPV4 -> {
                if (len < off + 4 + 2) return null
                val addr = InetAddress.getByAddress(buf.copyOfRange(off, off + 4))
                off += 4
                val port = u16(buf, off)
                off += 2
                target = UdpTarget(addr.hostAddress ?: "", addr, port)
            }
            ATYP_IPV6 -> {
                if (len < off + 16 + 2) return null
                val addr = InetAddress.getByAddress(buf.copyOfRange(off, off + 16))
                off += 16
                val port = u16(buf, off)
                off += 2
                target = UdpTarget(addr.hostAddress ?: "", addr, port)
            }
            ATYP_DOMAIN -> {
                if (len < off + 1) return null
                val n = buf[off].toInt() and 0xFF
                off += 1
                if (n == 0 || len < off + n + 2) return null
                val host = String(buf, off, n, Charsets.US_ASCII)
                if (!host.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }) return null
                off += n
                val port = u16(buf, off)
                off += 2
                target = UdpTarget(host, null, port)
            }
            else -> return null
        }
        if (target.port == 0) return null
        return Socks5UdpPacket(target, buf.copyOfRange(0, off), off)
    }

    /** Builds a reply header for a datagram that came from [address]:[port]. */
    fun header(address: InetAddress, port: Int): ByteArray {
        val raw = address.address
        val out = ByteArray(4 + raw.size + 2)
        out[3] = (if (address is Inet6Address) ATYP_IPV6 else ATYP_IPV4).toByte()
        System.arraycopy(raw, 0, out, 4, raw.size)
        out[4 + raw.size] = (port ushr 8).toByte()
        out[5 + raw.size] = port.toByte()
        return out
    }

    fun isIpv4(a: InetAddress): Boolean = a is Inet4Address

    private fun u16(b: ByteArray, off: Int): Int = ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
}
