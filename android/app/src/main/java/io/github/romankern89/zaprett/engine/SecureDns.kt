package io.github.romankern89.zaprett.engine

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** DNS messages for DNS over HTTPS (RFC 8484): only what is needed to ask for A and AAAA records. */
object DnsMessage {
    const val A = 1
    const val AAAA = 28
    private const val CNAME_LIMIT = 64

    class Answer(val addresses: List<InetAddress>, val ttl: Long, val nameExists: Boolean)

    fun query(name: String, type: Int): ByteArray {
        val out = ByteArrayOutputStream()
        // id 0 (recommended for HTTP caching), recursion desired, one question
        out.write(byteArrayOf(0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        name.trimEnd('.').split('.').forEach { label ->
            val b = label.toByteArray(Charsets.US_ASCII)
            require(b.size in 1..63) { "bad host name" }
            out.write(b.size)
            out.write(b)
        }
        out.write(byteArrayOf(0, (type shr 8).toByte(), type.toByte(), 0, 1))
        return out.toByteArray()
    }

    /** Throws [IOException] when the message is malformed or reports a server failure. */
    fun parse(m: ByteArray, type: Int): Answer {
        try {
            fun u8(i: Int) = m[i].toInt() and 0xff
            fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
            fun skipName(start: Int): Int {
                var i = start
                repeat(CNAME_LIMIT * 4) {
                    val n = u8(i)
                    if (n == 0) return i + 1
                    if (n and 0xc0 == 0xc0) return i + 2
                    i += n + 1
                }
                throw IOException("bad DNS name")
            }
            val rcode = u8(3) and 0x0f
            if (u8(2) and 0x80 == 0 || (rcode != 0 && rcode != 3)) throw IOException("DNS error $rcode")
            var pos = 12
            repeat(u16(4)) { pos = skipName(pos) + 4 }
            val found = mutableListOf<InetAddress>()
            var ttl = Long.MAX_VALUE
            repeat(u16(6)) {
                pos = skipName(pos)
                val t = u16(pos)
                val recordTtl = (u16(pos + 4).toLong() shl 16) or u16(pos + 6).toLong()
                val len = u16(pos + 8)
                pos += 10
                if (t == type && len == (if (type == A) 4 else 16)) {
                    found += InetAddress.getByAddress(m.copyOfRange(pos, pos + len))
                    ttl = minOf(ttl, recordTtl)
                }
                pos += len
            }
            return Answer(found, if (found.isEmpty()) 60 else ttl, rcode == 0)
        } catch (e: IndexOutOfBoundsException) {
            throw IOException("truncated DNS message", e)
        }
    }
}

/**
 * Resolves site names over HTTPS, so the provider cannot replace or hide the addresses of blocked sites.
 * When no DoH server answers, or the name is unknown to them (home and work networks), the phone's own DNS is
 * asked.
 *
 * The engine connects to one address only, and the address from a DoH server is not always the one that works
 * here: providers filter some addresses of a site and not others, and a home router may send only the addresses
 * it has resolved itself around the block. So the candidates are tried through the engine, with the strategy
 * applied, and the first one that completes a TLS handshake for the site is used.
 *
 * tpws asks through the small text protocol of [serve]; the UDP relay and the Telegram bridge call [resolve].
 */
class SecureDns(
    private val enabled: Boolean,
    private val log: (String) -> Unit = {},
    private val ask: (String, ByteArray) -> ByteArray = ::post,
    private val system: (String) -> InetAddress = { InetAddress.getByName(it) },
    private val servers: List<String> = SERVERS,
    private val works: ((String, InetAddress, Int) -> Boolean)? = null,
    private val now: () -> Long = System::currentTimeMillis,
) : Closeable {
    private class Entry(val address: InetAddress, val until: Long)

    private val pool: ExecutorService = Executors.newCachedThreadPool { r -> Thread(r, "zaprett-dns").apply { isDaemon = true } }
    private val cache = ConcurrentHashMap<String, Entry>()
    private val inFlight = ConcurrentHashMap<String, CompletableFuture<InetAddress>>()
    private val listener = ServerSocket(0, 128, UdpRelay.LOOPBACK_V4)

    @Volatile private var preferred = 0
    @Volatile private var downUntil = 0L
    @Volatile private var enginePort: Int? = null
    @Volatile private var running = true
    val port: Int = listener.localPort

    fun serve(): SecureDns {
        Thread({
            while (running) {
                val s = runCatching { listener.accept() }.getOrNull() ?: break
                // close() may have stopped the pool between accept and here.
                runCatching { pool.execute { runCatching { s.use { answer(it) } } } }.onFailure { runCatching { s.close() } }
            }
        }, "zaprett-dns-accept").apply { isDaemon = true }.start()
        return this
    }

    /** "<name> <port>\n" -> "<address>\n" or "-\n". */
    private fun answer(s: Socket) {
        s.soTimeout = 5000
        val name = StringBuilder()
        val input = s.getInputStream()
        while (true) {
            val c = input.read()
            if (c < 0) return
            if (c == '\n'.code) break
            name.append(c.toChar())
            if (name.length > 255) return
        }
        val (host, port) = name.split(' ').let { it[0] to it.getOrNull(1)?.toIntOrNull()?.takeIf { p -> p in 1..65535 } }
        val address = runCatching { resolve(host, port) }.getOrNull()
        s.getOutputStream().write(((address?.hostAddress?.substringBefore('%') ?: "-") + "\n").toByteArray())
    }

    /**
     * Throws [UnknownHostException] when the name does not exist anywhere. With [port] the address is also
     * checked to work there.
     */
    fun resolve(name: String, port: Int? = null): InetAddress {
        val host = name.trim().trimEnd('.').lowercase()
        if (!enabled || !isPublicName(host)) return system(host)
        val key = if (port == null) host else "$host $port"
        cache[key]?.let { if (it.until > now()) return it.address }
        // Browsers open several connections to a site at once: one lookup serves them all.
        val mine = CompletableFuture<InetAddress>()
        inFlight.putIfAbsent(key, mine)?.let { other ->
            return try {
                other.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
        try {
            return find(host, port, key).also { mine.complete(it) }
        } catch (e: Exception) {
            mine.completeExceptionally(e)
            throw e
        } finally {
            inFlight.remove(key, mine)
        }
    }

    private fun find(host: String, port: Int?, key: String): InetAddress {
        if (now() >= downUntil) {
            val r = runCatching { lookup(host) }
            r.getOrNull()?.takeIf { it.addresses.isNotEmpty() }?.let { a ->
                val good = if (port == null) a.addresses.first() else working(host, port, a.addresses)
                return if (good != null) remember(key, good, maxOf(a.ttl, 300)) else remember(key, a.addresses.first(), 120)
            }
            if (r.isFailure) {
                downUntil = now() + DOWN_MS
                log("secure DNS does not answer, using the phone's DNS for a minute: ${r.exceptionOrNull()?.message}")
            }
        }
        return system(host).also { remember(key, it, 60) }
    }

    /**
     * The first address that works: from [first], from the phone's DNS, from the other DNS provider. A new
     * candidate joins when the previous one fails or is slow. An address replaced by the provider cannot win on
     * port 443: it has no valid certificate for [host].
     */
    private fun working(host: String, port: Int, first: List<InetAddress>): InetAddress? {
        val type = if (first.first().address.size == 4) DnsMessage.A else DnsMessage.AAAA
        val phone = { listOf(system(host)) }
        val other = { DnsMessage.parse(ask(servers[(preferred + 1) % servers.size], DnsMessage.query(host, type)), type).addresses }
        val sources = listOf({ first }) + if (port == TLS_PORT) listOf(phone, other) else listOf(other, phone)
        val tried = ConcurrentHashMap.newKeySet<InetAddress>()
        val results = LinkedBlockingQueue<Pair<InetAddress?, Boolean>>()
        val deadline = now() + CHECK_TOTAL_MS
        var started = 0
        var finished = 0
        while (finished < sources.size) {
            if (started < sources.size) {
                val source = sources[started++]
                pool.execute {
                    val a = runCatching { source().firstOrNull { tried.add(it) } }.getOrNull()
                    results.add(a to (a != null && runCatching { (works ?: ::worksThroughEngine)(host, a, port) }.getOrDefault(false)))
                }
            }
            val left = deadline - now()
            if (left <= 0) return null
            val (a, ok) = results.poll(if (started < sources.size) minOf(CHECK_STAGGER_MS, left) else left, TimeUnit.MILLISECONDS) ?: continue
            finished++
            if (ok) return a
        }
        return null
    }

    private fun worksThroughEngine(host: String, a: InetAddress, port: Int): Boolean {
        val engine = enginePort
        val tcp = if (engine == null) Socket() else Socket(Proxy(Proxy.Type.SOCKS, InetSocketAddress(UdpRelay.LOOPBACK_V4, engine)))
        return tcp.use {
            it.soTimeout = CHECK_TIMEOUT_MS
            it.connect(InetSocketAddress(a, port), CHECK_TIMEOUT_MS)
            if (port == TLS_PORT) {
                val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(it, host, port, true) as SSLSocket
                tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                tls.startHandshake()
            }
            true
        }
    }

    /** Addresses are checked through the engine on [port], so with its strategy applied. */
    fun useEngine(port: Int) {
        enginePort = port
        cache.clear()
    }

    private fun remember(host: String, a: InetAddress, ttl: Long): InetAddress {
        if (cache.size > 4000) cache.clear()
        cache[host] = Entry(a, now() + ttl.coerceIn(30, 3600) * 1000)
        return a
    }

    private fun lookup(host: String): DnsMessage.Answer {
        val v4 = race(host, DnsMessage.A)
        if (v4.addresses.isNotEmpty() || !v4.nameExists) return v4
        return race(host, DnsMessage.AAAA)
    }

    /** Asks the last good server; the others join when it is slow or fails. */
    private fun race(host: String, type: Int): DnsMessage.Answer {
        val query = DnsMessage.query(host, type)
        val results = LinkedBlockingQueue<Pair<Int, Result<DnsMessage.Answer>>>()
        val order = servers.indices.map { (preferred + it) % servers.size }
        val deadline = now() + TOTAL_MS
        var started = 0
        var finished = 0
        var error: Throwable? = null
        while (finished < order.size) {
            if (started < order.size) {
                val i = order[started++]
                pool.execute { results.add(i to runCatching { DnsMessage.parse(ask(servers[i], query), type) }) }
            }
            val left = deadline - now()
            if (left <= 0) break
            val (i, r) = results.poll(if (started < order.size) minOf(HEDGE_MS, left) else left, TimeUnit.MILLISECONDS) ?: continue
            finished++
            r.onSuccess {
                preferred = i
                return it
            }
            error = r.exceptionOrNull()
        }
        throw IOException(error?.message ?: "timed out", error)
    }

    override fun close() {
        running = false
        runCatching { listener.close() }
        pool.shutdownNow()
    }

    companion object {
        /**
         * Addresses, not names: nothing has to be resolved first, and the certificates cover the addresses.
         * The two providers alternate, so the next server in the list is always the other provider.
         */
        val SERVERS = listOf("https://8.8.8.8/dns-query", "https://1.1.1.1/dns-query", "https://8.8.4.4/dns-query", "https://1.0.0.1/dns-query")
        private const val HEDGE_MS = 700L
        private const val TOTAL_MS = 4000L
        private const val DOWN_MS = 60_000L
        private val local = listOf(".local", ".lan", ".home", ".internal", ".localdomain", ".home.arpa", ".corp", ".intranet")
        private val labels = Regex("^[a-z0-9_]([a-z0-9_-]{0,62})?(\\.[a-z0-9_]([a-z0-9_-]{0,62})?)+$")

        private const val TLS_PORT = 443
        private const val CHECK_TIMEOUT_MS = 2500
        private const val CHECK_STAGGER_MS = 400L
        private const val CHECK_TOTAL_MS = 3000L

        /** Only ordinary internet names leave the phone; addresses and names of local networks do not. */
        fun isPublicName(host: String): Boolean =
            host.length <= 253 && labels.matches(host) && local.none { host.endsWith(it) } && !host.substringAfterLast('.').all { it.isDigit() }

        private fun post(server: String, query: ByteArray): ByteArray {
            val c = URL(server).openConnection() as HttpURLConnection
            c.connectTimeout = 3000
            c.readTimeout = 3000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/dns-message")
            c.setRequestProperty("Accept", "application/dns-message")
            c.setFixedLengthStreamingMode(query.size)
            c.outputStream.use { it.write(query) }
            if (c.responseCode != 200) {
                c.errorStream?.close()
                throw IOException("HTTP ${c.responseCode} from $server")
            }
            // Reading to the end and closing the stream lets the connection be reused for the next name.
            return c.inputStream.use { it.readBytes() }
        }
    }
}
