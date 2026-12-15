package io.github.romankern89.zaprett.telegram

import io.github.romankern89.zaprett.engine.UdpRelay
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Carries Telegram connections over WebSocket.
 *
 * Providers slow Telegram down by the addresses of its data centers, so splitting packets (what tpws does for
 * sites) does not help: the app connects by address and sends no site name. Telegram itself accepts the same
 * traffic at its web entrances (kws1..5.web.telegram.org, used by web.telegram.org). The patched tpws hands
 * connections to Telegram addresses over to this bridge, and the bridge passes them on through those entrances.
 * Photos and videos also come from DC 203, which has no web entrance: see [TelegramNet.CDN_IP].
 * No third-party servers; messages stay encrypted between the Telegram app and Telegram.
 */
class TelegramBridge(
    resolve: (String) -> String?,
    private val log: (String) -> Unit,
    worker: String? = null,
    private val connectorFor: (ExecutorService, () -> Int?) -> WsConnector = { pool, port -> WsConnector(pool, resolve, port, worker) },
) : Closeable {
    private val server = ServerSocket(0, 128, UdpRelay.LOOPBACK_V4)
    private val threads = AtomicInteger()
    private val pool: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "zaprett-tg-${threads.incrementAndGet()}").apply { isDaemon = true }
    }
    private val open = Collections.newSetFromMap(ConcurrentHashMap<Closeable, Boolean>())
    private val reported = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /** SOCKS port of the engine; set after tpws has started. */
    @Volatile var enginePort: Int? = null

    @Volatile private var running = true
    val port: Int = server.localPort
    val bridged = AtomicLong()
    val direct = AtomicLong()
    private val connector = connectorFor(pool) { enginePort }

    fun start(): TelegramBridge {
        Thread({
            while (running) {
                val s = try {
                    server.accept()
                } catch (e: IOException) {
                    if (running) log("telegram: accept failed: ${e.message}")
                    break
                }
                // close() may have stopped the pool between accept and here.
                runCatching { pool.execute { serve(s) } }.onFailure { runCatching { s.close() } }
            }
        }, "zaprett-tg-accept").apply { isDaemon = true }.start()
        return this
    }

    private fun serve(client: Socket) {
        open += client
        try {
            client.tcpNoDelay = true
            client.soTimeout = HEADER_TIMEOUT_MS
            val input = DataInputStream(client.getInputStream())
            val target = readTarget(input) ?: return
            // The client speaks first; a connection that stays silent is an app's spare one and is simply closed.
            val first = ByteArray(ObfuscatedHeader.SIZE)
            var n = 0
            try {
                while (n < first.size) {
                    val r = input.read(first, n, first.size - n)
                    if (r < 0) break
                    n += r
                    if (n >= 4 && ObfuscatedHeader.looksForeign(first)) break
                }
            } catch (_: SocketTimeoutException) {
                // keep what has arrived
            }
            if (n == 0) return
            client.soTimeout = 0
            val header = if (n == first.size) ObfuscatedHeader.parse(first) else null
            val dc = TelegramNet.dcFor(target.address) ?: header?.namedDc
            if (header == null || dc == null) {
                if (header != null) once("telegram: unknown data center address ${target.address.hostAddress}, connecting directly")
                relayDirect(client, target, first, n)
                return
            }
            val opened = try {
                connector.connect(dc)
            } catch (e: IOException) {
                if (dc.id == TelegramNet.CDN_ID) {
                    // Its own address is among the routes already, so there is nothing left to try.
                    log("telegram: ${e.message}; photos and videos from it will not load")
                    return
                }
                log("telegram: ${e.message}; connecting directly")
                relayDirect(client, target, first, n)
                return
            }
            once("telegram: $dc via ${opened.route}")
            relay(client, opened, header, dc)
        } catch (_: IOException) {
            // one side went away
        } catch (e: Exception) {
            // Turning the bypass off interrupts connections being opened; an exception that leaves the thread
            // would make Android close the whole app.
            if (running) log("telegram: $e")
        } finally {
            runCatching { client.close() }
            open -= client
        }
    }

    private fun relay(client: Socket, opened: WsConnector.Opened, header: ObfuscatedHeader, dc: TelegramDc) {
        val ws = opened.link
        open += ws
        bridged.incrementAndGet()
        var received = 0L
        // Since when the client has been waiting for an answer; 0 when it is not waiting.
        val waitingSince = AtomicLong()
        val clientLeft = AtomicBoolean()
        try {
            ws.send(ObfuscatedHeader.withDc(header.bytes, dc))
            pool.execute {
                try {
                    val splitter = PacketSplitter(header.framing)
                    val buf = ByteArray(BUFFER)
                    val plain = ByteArray(BUFFER + 16)
                    val input = client.getInputStream()
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        waitingSince.compareAndSet(0, System.currentTimeMillis())
                        header.upload.update(buf, 0, n, plain, 0)
                        splitter.feed(buf, plain, n) { packet, length -> ws.send(packet, length) }
                    }
                } catch (_: Exception) {
                    // reported by the reading side
                } finally {
                    clientLeft.set(true)
                    ws.close()
                }
            }
            val out = client.getOutputStream()
            ws.receive { data, n ->
                if (received == 0L) connector.reportAlive(dc, opened.route)
                received += n
                waitingSince.set(0)
                out.write(data, 0, n)
            }
        } finally {
            ws.close()
            open -= ws
            val waited = waitingSince.get().let { if (it == 0L) 0 else System.currentTimeMillis() - it }
            if (running && isDead(received, waited, clientLeft.get())) connector.reportDead(dc, opened.route)
        }
    }

    /**
     * Throttling lets a connection open and even start, and then nothing arrives. A client that leaves quickly
     * without data (a cancelled download) says nothing about the route.
     */
    private fun isDead(received: Long, waitedMs: Long, clientLeft: Boolean): Boolean =
        if (received == 0L) !clientLeft || waitedMs > SILENT_MS else waitedMs > STALLED_MS

    /** Not MTProto, or no entrance answers: behave as if there were no bridge. */
    private fun relayDirect(client: Socket, target: InetSocketAddress, first: ByteArray, n: Int) {
        direct.incrementAndGet()
        Socket().use { remote ->
            open += remote
            try {
                remote.tcpNoDelay = true
                remote.keepAlive = true
                remote.connect(target, CONNECT_TIMEOUT_MS)
                remote.getOutputStream().write(first, 0, n)
                pool.execute {
                    runCatching { client.getInputStream().copyTo(remote.getOutputStream(), BUFFER) }
                    runCatching { remote.close() }
                }
                remote.getInputStream().copyTo(client.getOutputStream(), BUFFER)
            } finally {
                open -= remote
            }
        }
    }

    private fun once(message: String) {
        if (reported.size < 64 && reported.add(message)) log(message)
    }

    override fun close() {
        running = false
        runCatching { server.close() }
        open.toList().forEach { runCatching { it.close() } }
        pool.shutdownNow()
    }

    companion object {
        private const val HEADER_TIMEOUT_MS = 30_000
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val BUFFER = 64 * 1024
        private const val SILENT_MS = 4_000L
        private const val STALLED_MS = 10_000L
        private val MAGIC = "ZTG1".toByteArray(Charsets.US_ASCII)

        /** Reads the 23-byte header of the patched tpws: magic, family (4 or 6), port, address. */
        fun readTarget(input: DataInputStream): InetSocketAddress? {
            val h = ByteArray(23)
            input.readFully(h)
            if (!h.copyOf(4).contentEquals(MAGIC)) return null
            val port = ByteBuffer.wrap(h, 5, 2).short.toInt() and 0xffff
            val address = when (h[4].toInt()) {
                4 -> InetAddress.getByAddress(h.copyOfRange(7, 11))
                6 -> InetAddress.getByAddress(h.copyOfRange(7, 23))
                else -> return null
            }
            return if (port == 0 || address.isLoopbackAddress || address.isSiteLocalAddress) null else InetSocketAddress(address, port)
        }
    }
}
