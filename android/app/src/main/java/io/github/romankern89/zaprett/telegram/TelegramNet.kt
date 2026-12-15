package io.github.romankern89.zaprett.telegram

import java.net.InetAddress

/** A Telegram data center as the apps address it; [media] means the separate servers for photos and videos. */
data class TelegramDc(val id: Int, val media: Boolean = false) {
    /** The signed index that goes into the transport header: negative for media servers. */
    val signedId: Int get() = if (media) -id else id

    override fun toString() = "DC$id" + if (media) " media" else ""
}

/**
 * Which data center stands behind an address, and where its WebSocket entrance is.
 *
 * Telegram for Android writes no data center number into a direct connection, so the number comes from the
 * destination address. The address table follows the open projects Flowseal/tg-ws-proxy and
 * valnesfjord/tg-ws-proxy-rs (both MIT) and the addresses built into the official apps.
 */
object TelegramNet {
    private val exact: Map<String, TelegramDc> = buildMap {
        fun add(id: Int, media: Boolean, vararg ips: String) = ips.forEach { put(it, TelegramDc(id, media)) }
        add(1, false, "149.154.175.50", "149.154.175.51", "149.154.175.53", "149.154.175.54", "149.154.175.59")
        add(1, true, "149.154.175.52")
        add(2, false, "149.154.167.41", "149.154.167.50", "149.154.167.51", "149.154.167.220", "95.161.76.100")
        add(2, true, "149.154.167.151", "149.154.167.222", "149.154.167.223", "149.154.162.123")
        add(3, false, "149.154.175.100", "149.154.175.101")
        add(3, true, "149.154.175.102")
        add(4, false, "149.154.167.91", "149.154.167.92")
        add(4, true, "149.154.164.250", "149.154.166.120", "149.154.166.121", "149.154.167.118", "149.154.165.111", "149.154.165.120", "149.154.165.136")
        add(5, false, "91.108.56.100", "91.108.56.101", "91.108.56.116", "91.108.56.126", "91.108.56.130", "91.108.56.179", "149.154.171.5")
        add(5, true, "91.108.56.102", "91.108.56.128", "91.108.56.147", "91.108.56.151")
        add(CDN_ID, false, CDN_IP)
    }

    /**
     * Networks that belong to one data center only: covers new addresses that are not in [exact] yet. They are
     * never marked as media: the main entrance takes both kinds of connections, the media one refuses the others
     * (transport error -444).
     */
    private val networks: List<Pair<String, TelegramDc>> = listOf(
        "149.154.164." to TelegramDc(4),
        "149.154.165." to TelegramDc(4),
        "149.154.166." to TelegramDc(4),
        "149.154.162." to TelegramDc(2),
        "149.154.171." to TelegramDc(5),
        "91.108.56." to TelegramDc(5),
    )

    /** IPv6: the fourth group of the address names the data center. */
    private val networks6: List<Pair<ByteArray, TelegramDc>> = listOf(
        prefix6(0x2001, 0x0b28, 0xf23d, 0xf001) to TelegramDc(1),
        prefix6(0x2001, 0x067c, 0x04e8, 0xf002) to TelegramDc(2),
        prefix6(0x2001, 0x0b28, 0xf23d, 0xf003) to TelegramDc(3),
        prefix6(0x2001, 0x067c, 0x04e8, 0xf004) to TelegramDc(4),
        prefix6(0x2001, 0x0b28, 0xf23f, 0xf005) to TelegramDc(5),
        prefix6(0x2a0a, 0xf280, 0x0203) to TelegramDc(CDN_ID),
    )

    private fun prefix6(vararg groups: Int) = ByteArray(groups.size * 2) { i ->
        (if (i % 2 == 0) groups[i / 2] shr 8 else groups[i / 2]).toByte()
    }

    /** Test servers: they have no WebSocket entrance with the usual name and go directly. */
    private val testServers = setOf("149.154.175.10", "149.154.175.40", "149.154.167.40", "149.154.175.117")

    fun dcFor(address: InetAddress): TelegramDc? {
        val raw = address.address
        if (raw.size == 16) {
            val dc = networks6.firstOrNull { (p, _) -> p.indices.all { raw[it] == p[it] } }?.second ?: return null
            // ...::a is the main server of DC 2 and DC 4, ...::b the one for photos and videos.
            return if ((dc.id == 2 || dc.id == 4) && raw[15] == 0x0b.toByte()) dc.copy(media = true) else dc
        }
        val ip = address.hostAddress ?: return null
        if (ip in testServers) return null
        return exact[ip] ?: networks.firstOrNull { ip.startsWith(it.first) }?.second ?: sharedNetwork(ip)
    }

    /** DC 1 and DC 3 share a network: DC 1 uses .50-.59, DC 3 starts at .100. */
    private fun sharedNetwork(ip: String): TelegramDc? {
        val last = ip.removePrefix("149.154.175.").toIntOrNull() ?: return null
        return TelegramDc(if (last < 80) 1 else 3)
    }

    /** Is the number from a transport header a real data center? (Android fills that field with random bytes.) */
    fun dcFromHeader(signed: Int): TelegramDc? {
        val id = if (signed < 0) -signed else signed
        return if (id in 1..5 || id == CDN_ID) TelegramDc(id, signed < 0) else null
    }

    /**
     * Server names of the WebSocket entrance, best first. The server behind the name is what counts, the number
     * in the transport header is ignored. The CDN has no name of its own: see [CDN_IP].
     */
    fun hosts(dc: TelegramDc): List<String> {
        require(dc.id in 1..5) { "$dc has no web entrance" }
        val main = "kws${dc.id}.web.telegram.org"
        return if (dc.media) listOf("kws${dc.id}-1.web.telegram.org", main) else listOf(main)
    }

    /** Known addresses of the entrances: they work even when the provider's DNS hides web.telegram.org. */
    fun entranceIps(dc: TelegramDc): List<String> = when (dc.id) {
        1, 3 -> listOf("149.154.174.100")
        5 -> listOf("149.154.170.100")
        else -> listOf("149.154.167.220", "149.154.167.99")
    }

    /**
     * DC 203, the CDN that hands out photos and videos. It has its own keys, so no other data center can stand in
     * for it: the app would never get past the key exchange. Besides MTProto on port 443 it takes unencrypted
     * WebSocket on port 80 (what is inside is encrypted by MTProto anyway).
     */
    const val CDN_ID = 203
    const val CDN_IP = "91.105.192.100"
    const val CDN_IP6 = "2a0a:f280:203:a:5000::100"

    /** Main address of each data center, for the direct check and for the user's own Cloudflare Worker. */
    val mainIps: Map<Int, String> = mapOf(
        1 to "149.154.175.50",
        2 to "149.154.167.51",
        3 to "149.154.175.100",
        4 to "149.154.167.91",
        5 to "91.108.56.130",
        CDN_ID to CDN_IP,
    )
}
