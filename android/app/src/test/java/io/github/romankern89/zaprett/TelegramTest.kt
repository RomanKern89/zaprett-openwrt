package io.github.romankern89.zaprett

import io.github.romankern89.zaprett.engine.DnsMessage
import io.github.romankern89.zaprett.engine.ListMode
import io.github.romankern89.zaprett.engine.SecureDns
import io.github.romankern89.zaprett.engine.Strategies
import io.github.romankern89.zaprett.engine.TpwsConfig
import io.github.romankern89.zaprett.telegram.Framing
import io.github.romankern89.zaprett.telegram.ObfuscatedHeader
import io.github.romankern89.zaprett.telegram.PacketSplitter
import io.github.romankern89.zaprett.telegram.TcpLink
import io.github.romankern89.zaprett.telegram.TelegramBridge
import io.github.romankern89.zaprett.telegram.TelegramDc
import io.github.romankern89.zaprett.telegram.TelegramLink
import io.github.romankern89.zaprett.telegram.TelegramNet
import io.github.romankern89.zaprett.telegram.TelegramProbe
import io.github.romankern89.zaprett.telegram.WsConnection
import io.github.romankern89.zaprett.telegram.WsConnector
import io.github.romankern89.zaprett.telegram.WsRoute
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

class MtTransportTest {
    @Test
    fun `header is recognised and names its data center`() {
        for (f in Framing.entries) for (dc in listOf(TelegramDc(2), TelegramDc(4, true), TelegramDc(203))) {
            val h = checkNotNull(ObfuscatedHeader.parse(ObfuscatedHeader.create(f, dc).header))
            assertEquals(f, h.framing)
            assertEquals(dc, h.namedDc)
        }
    }

    @Test
    fun `random bytes and TLS are not a header`() {
        assertNull(ObfuscatedHeader.parse(ByteArray(64) { it.toByte() }))
        assertNull(ObfuscatedHeader.parse(ByteArray(63)))
        assertTrue(ObfuscatedHeader.looksForeign(byteArrayOf(0x16, 3, 1, 2)))
        assertTrue(ObfuscatedHeader.looksForeign("GET / HTTP".toByteArray()))
        assertFalse(ObfuscatedHeader.looksForeign(byteArrayOf(1, 2, 3, 4)))
    }

    @Test
    fun `data center is replaced without touching the keys`() {
        val s = ObfuscatedHeader.create(Framing.ABRIDGED, TelegramDc(1))
        val patched = ObfuscatedHeader.withDc(s.header, TelegramDc(4, true))
        val h = checkNotNull(ObfuscatedHeader.parse(patched))
        assertEquals(TelegramDc(4, true), h.namedDc)
        assertArrayEquals(s.header.copyOf(60), patched.copyOf(60))
        // What the client encrypts with its original keys is still readable after the patch.
        val text = "hello".toByteArray()
        assertArrayEquals(text, h.upload.update(s.encrypt.update(text)))
    }

    private fun packet(f: Framing, size: Int): ByteArray {
        val body = Random.nextBytes(size)
        val head = when {
            f != Framing.ABRIDGED -> byteArrayOf(size.toByte(), (size shr 8).toByte(), (size shr 16).toByte(), 0)
            size / 4 < 0x7f -> byteArrayOf((size / 4).toByte())
            else -> byteArrayOf(0x7f, (size / 4).toByte(), (size / 4 shr 8).toByte(), (size / 4 shr 16).toByte())
        }
        return head + body
    }

    @Test
    fun `stream is cut into whole packets whatever the chunk sizes are`() {
        for (f in Framing.entries) repeat(40) { round ->
            val packets = listOf(4, 40, 500, 508, 512, 60_000, 600_000, 8).map { packet(f, it) }
            val plain = packets.reduce { a, b -> a + b }
            val enc = ByteArray(plain.size) { (plain[it].toInt() xor 0x5a).toByte() }
            val got = mutableListOf<ByteArray>()
            val sp = PacketSplitter(f)
            val rnd = Random(round)
            var i = 0
            while (i < enc.size) {
                val n = minOf(if (round % 2 == 0) rnd.nextInt(1, 9) * (if (i > 2000) 4001 else 1) else rnd.nextInt(1, 65537), enc.size - i)
                sp.feed(enc.copyOfRange(i, i + n), plain.copyOfRange(i, i + n), n) { b, len -> got += b.copyOf(len) }
                i += n
            }
            assertEquals("$f round $round", packets.map { it.size }, got.map { it.size })
            assertArrayEquals(enc, got.reduce { a, b -> a + b })
        }
    }

    @Test
    fun `quick ack flag is not part of the length`() {
        val p = byteArrayOf(0x82.toByte()) + ByteArray(8)
        val got = mutableListOf<Int>()
        PacketSplitter(Framing.ABRIDGED).feed(p + p, p + p, 18) { _, n -> got += n }
        assertEquals(listOf(9, 9), got)
    }

    @Test
    fun `nonsense length passes the bytes through without loss`() {
        val p = byteArrayOf(0, 1, 2, 3, 4, 5)
        val out = ByteArrayOutputStream()
        PacketSplitter(Framing.ABRIDGED).apply { feed(p, p, 6) { b, n -> out.write(b, 0, n) } }.feed(p, p, 6) { b, n -> out.write(b, 0, n) }
        assertArrayEquals(p + p, out.toByteArray())
    }
}

class TelegramNetTest {
    private fun dc(ip: String) = TelegramNet.dcFor(InetAddress.getByName(ip))

    @Test
    fun `addresses map to data centers`() {
        assertEquals(TelegramDc(2), dc("149.154.167.51"))
        assertEquals(TelegramDc(4, true), dc("149.154.165.120"))
        // A guess is never "media": the media entrance refuses ordinary connections.
        assertEquals(TelegramDc(4), dc("149.154.166.77"))
        assertEquals(TelegramDc(1), dc("149.154.175.59"))
        assertEquals(TelegramDc(1), dc("149.154.175.61"))
        assertEquals(TelegramDc(3), dc("149.154.175.110"))
        assertEquals(TelegramDc(203), dc("91.105.192.100"))
        assertEquals(TelegramDc(203), dc("2a0a:f280:203:a:5000::100"))
        assertEquals(TelegramDc(5), dc("2001:b28:f23f:f005::a"))
        assertEquals(TelegramDc(2), dc("2001:67c:4e8:f002::a"))
        assertEquals(TelegramDc(2, true), dc("2001:67c:4e8:f002::b"))
        assertNull(dc("149.154.167.40")) // test server
        assertNull(dc("8.8.8.8"))
    }

    @Test
    fun `random header numbers are not data centers`() {
        assertEquals(TelegramDc(3, true), TelegramNet.dcFromHeader(-3))
        listOf(0, 6, -6, 204, 12345, -32768).forEach { assertNull(TelegramNet.dcFromHeader(it)) }
    }

    @Test
    fun `bridge header of tpws is parsed and local targets are refused`() {
        fun head(vararg ip: Int) = "ZTG1".toByteArray() + byteArrayOf(4, 1, 0xBB.toByte()) + ByteArray(16) { (ip.getOrNull(it) ?: 0).toByte() }
        fun read(b: ByteArray) = TelegramBridge.readTarget(DataInputStream(b.inputStream()))
        assertEquals(443, read(head(149, 154, 167, 51))?.port)
        assertEquals("149.154.167.51", read(head(149, 154, 167, 51))?.address?.hostAddress)
        assertNull(read(head(127, 0, 0, 1)))
        assertNull(read(head(192, 168, 1, 1)))
        assertNull(read("XXXX".toByteArray() + head(149, 154, 167, 51).drop(4)))
    }

    @Test
    fun `tpws gets the bridge, the resolver and the entrance domain`() {
        val a = TpwsConfig(1080, null, Strategies.byId(Strategies.DEFAULT_ID), ListMode.SERVICES, emptyList(), emptyList(), telegramPort = 7001, dnsPort = 7002).toArgs()
        assertTrue("--socks-tg-bridge=7001" in a && "--socks-dns=7002" in a)
        // Never an empty host list: for tpws that would mean every site.
        assertEquals(listOf("--hostlist-domains=web.telegram.org"), a.filter { it.startsWith("--hostlist") })
        val w = TpwsConfig(1080, null, Strategies.byId(Strategies.DEFAULT_ID), ListMode.SERVICES, emptyList(), emptyList(), telegramPort = 7001, telegramWorker = "t.me.workers.dev").toArgs()
        assertTrue("--hostlist-domains=web.telegram.org,t.me.workers.dev" in w)
    }
}

class WsConnectorTest {
    private val pool = Executors.newCachedThreadPool()

    @Test
    fun `failed routes are followed by the next ones and the error is reported`() {
        val tried = CopyOnWriteArrayList<String>()
        val c = WsConnector(pool, { "1.2.3.4" }, { 9 }, open = { r, _, _ -> tried += r.toString(); throw IOException("no") }, staggerMs = 50)
        assertThrows(IOException::class.java) { c.connect(TelegramDc(2)) }
        assertEquals(
            listOf("149.154.167.220", "149.154.167.99", "dns", "engine").map { "kws2.web.telegram.org ($it)" },
            tried.toList(),
        )
    }

    @Test
    fun `dead route goes last, good route goes first`() {
        val c = WsConnector(pool, { null }, { null }, open = { _, _, _ -> throw IOException() })
        val dc = TelegramDc(2)
        val first = c.routes(dc).first()
        c.reportDead(dc, first)
        assertEquals(first, c.routes(dc).last())
        c.reportAlive(dc, first)
        assertEquals(first, c.routes(dc).first())
    }
}

/** Where connections to the CDN (DC 203) go: photos and videos do not load when another data center answers. */
class CdnRoutesTest {
    private val cdn = TelegramDc(TelegramNet.CDN_ID)
    private val pool = Executors.newCachedThreadPool()

    private fun routes(worker: String?, port: Int?) = WsConnector(pool, { null }, { port }, worker).routes(cdn).map { it.toString() }

    @Test
    fun `the cdn never goes to the entrance of another data center`() {
        assertEquals(listOf("91.105.192.100:80", "91.105.192.100:443", "2a0a:f280:203:a:5000::100:443"), routes(null, 9))
        assertThrows(IllegalArgumentException::class.java) { TelegramNet.hosts(cdn) }
    }

    @Test
    fun `own worker goes first for the cdn and last for the others`() {
        assertEquals(listOf("own Cloudflare Worker (engine)", "own Cloudflare Worker (dns)"), routes("w.workers.dev", 9).take(2))
        val c = WsConnector(pool, { null }, { null }, "w.workers.dev")
        assertEquals("91.105.192.100", c.routes(cdn).first().target)
        assertEquals(WsRoute.Kind.WORKER, c.routes(TelegramDc(4, true)).last().kind)
        assertEquals("149.154.167.91", c.routes(TelegramDc(4, true)).last().target)
    }

    @Test
    fun `a route that failed does not delay the next connection`() {
        val tried = CopyOnWriteArrayList<WsRoute.Kind>()
        val link = object : TelegramLink {
            override fun send(data: ByteArray, length: Int) = Unit
            override fun receive(sink: (ByteArray, Int) -> Unit) = Unit
            override fun setReadTimeout(ms: Int) = Unit
            override fun close() = Unit
        }
        val c = WsConnector(pool, { null }, { null }, open = { r, _, _ -> tried += r.kind; if (r.kind == WsRoute.Kind.WS) throw IOException("closed") else link })
        assertEquals(WsRoute.Kind.TCP, c.connect(cdn).route.kind)
        assertEquals(WsRoute.Kind.TCP, c.connect(cdn).route.kind)
        assertEquals(listOf(WsRoute.Kind.WS, WsRoute.Kind.TCP, WsRoute.Kind.TCP), tried.toList())
    }
}

class ResPqTest {
    private val nonce = ByteArray(16) { 1 }
    private val main = 0xd09d1d85de64fd85uL.toLong()
    private val foreign = 0x273560a46bae2a70L

    private fun resPq(vararg keys: Long, n: ByteArray = nonce): ByteArray {
        val size = 20 + 4 + 16 + 16 + 12 + 8 + 8 * keys.size
        val b = ByteBuffer.allocate(1 + size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put((size / 4).toByte()).putLong(0).putLong(1).putInt(size - 20).putInt(0x05162463).put(n).put(ByteArray(16))
        b.put(8).put(ByteArray(11)).putInt(0x1cb5c415).putInt(keys.size)
        keys.forEach { b.putLong(it) }
        return b.array()
    }

    private fun check(cdn: Boolean) = TelegramProbe.AnswerCheck(nonce, cdn)

    @Test
    fun `the keys tell the cdn from an ordinary data center`() {
        assertTrue(check(false).add(resPq(5, main)))
        assertTrue(check(true).add(resPq(foreign)))
        // This is what 0.2.0 got: DC 2 answering instead of DC 203.
        assertThrows(IOException::class.java) { check(true).add(resPq(5, main)) }
        assertThrows(IOException::class.java) { check(false).add(resPq(foreign)) }
    }

    @Test
    fun `answer in parts is waited for, a foreign one is refused`() {
        val a = resPq(foreign)
        val c = check(true)
        a.dropLast(1).forEach { assertFalse(c.add(byteArrayOf(it))) }
        assertTrue(c.add(byteArrayOf(a.last())))
        assertThrows(IOException::class.java) { check(true).add(resPq(foreign, n = ByteArray(16))) }
        assertThrows(IOException::class.java) { check(true).add(byteArrayOf(1, 0x6c, 0xfe.toByte(), -1, -1)) } // -404
        assertThrows(IOException::class.java) { check(true).add(byteArrayOf(15) + a.copyOfRange(1, 61)) } // cut short
    }
}

class TelegramBridgeTest {
    /** A server that takes the data and answers with [reply], then stays silent or closes. */
    private class FakeLink(private val reply: Int, private val closes: Boolean) : TelegramLink {
        private val closed = java.util.concurrent.CountDownLatch(1)
        override fun send(data: ByteArray, length: Int) = Unit
        override fun receive(sink: (ByteArray, Int) -> Unit) {
            if (reply > 0) sink(ByteArray(reply), reply)
            if (!closes) closed.await()
        }
        override fun setReadTimeout(ms: Int) = Unit
        override fun close() = closed.countDown()
    }

    /** Runs one client connection to the CDN over [link] and tells whether the route was marked as bad. */
    private fun marksBad(link: FakeLink, clientStaysMs: Long): Boolean {
        val refs = CopyOnWriteArrayList<WsConnector>()
        val used = CopyOnWriteArrayList<WsRoute>()
        TelegramBridge({ null }, {}, null, { pool, port ->
            WsConnector(pool, { null }, port, open = { r, _, _ -> used += r; link }).also { refs += it }
        }).start().use { bridge ->
            Socket("127.0.0.1", bridge.port).use { s ->
                val session = ObfuscatedHeader.create(Framing.ABRIDGED, TelegramDc(2))
                s.getOutputStream().write("ZTG1".toByteArray() + byteArrayOf(4, 1, 0xBB.toByte(), 91, 105, 192.toByte(), 100) + ByteArray(12) + session.header)
                s.getOutputStream().write(session.encrypt.update(ByteArray(41) { if (it == 0) 10 else 7 }))
                Thread.sleep(clientStaysMs)
            }
            Thread.sleep(500)
            return refs.single().routes(TelegramDc(TelegramNet.CDN_ID)).first() != used.single()
        }
    }

    @Test
    fun `a silent route is given up, a cancelled download is not held against it`() {
        assertTrue("closed without an answer", marksBad(FakeLink(0, closes = true), 300))
        assertTrue("silent", marksBad(FakeLink(0, closes = false), 4_500))
        assertFalse("client left at once", marksBad(FakeLink(0, closes = false), 300))
        assertFalse("answered", marksBad(FakeLink(100, closes = false), 300))
    }

    @Test
    fun `turning off while a connection is being opened leaves no uncaught exception`() {
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            val opening = java.util.concurrent.CountDownLatch(1)
            val bridge = TelegramBridge({ null }, {}, null, { pool, port ->
                WsConnector(pool, { null }, port, open = { _, _, _ -> opening.countDown(); Thread.sleep(60_000); throw IOException() })
            }).start()
            val target = "ZTG1".toByteArray() + byteArrayOf(4, 1, 0xBB.toByte(), 149.toByte(), 154.toByte(), 167.toByte(), 51) + ByteArray(12)
            Socket("127.0.0.1", bridge.port).use { s ->
                s.getOutputStream().write(target + ObfuscatedHeader.create(Framing.ABRIDGED, TelegramDc(2)).header)
                assertTrue(opening.await(5, java.util.concurrent.TimeUnit.SECONDS))
                bridge.close()
                Thread.sleep(500)
            }
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
        assertEquals(emptyList<Throwable>(), uncaught.toList())
    }
}

class SecureDnsTest {
    private fun reply(query: ByteArray, rcode: Int, vararg records: ByteArray): ByteArray {
        val h = query.copyOf()
        h[2] = 0x81.toByte()
        h[3] = rcode.toByte()
        h[7] = records.size.toByte()
        return records.fold(h) { a, r -> a + r }
    }

    private fun a(vararg ip: Int) = byteArrayOf(0xc0.toByte(), 12, 0, 1, 0, 1, 0, 0, 1, 0, 0, 4) + ByteArray(4) { ip[it].toByte() }
    private val cname = byteArrayOf(0xc0.toByte(), 12, 0, 5, 0, 1, 0, 0, 1, 0, 0, 2, 0xc0.toByte(), 12)
    private val phone: InetAddress = InetAddress.getByName("10.0.0.1")

    @Test
    fun `address is found after a cname and cached`() {
        val calls = AtomicInteger()
        SecureDns(true, ask = { _, q -> calls.incrementAndGet(); reply(q, 0, cname, a(1, 2, 3, 4)) }, system = { phone }).use {
            assertEquals("1.2.3.4", it.resolve("Example.com.").hostAddress)
            assertEquals("1.2.3.4", it.resolve("example.com").hostAddress)
        }
        assertEquals(1, calls.get())
    }

    @Test
    fun `second server answers when the first fails`() {
        SecureDns(true, ask = { s, q -> if (s == "a") throw IOException("blocked") else reply(q, 0, a(5, 6, 7, 8)) }, system = { phone }, servers = listOf("a", "b")).use {
            assertEquals("5.6.7.8", it.resolve("example.com").hostAddress)
        }
    }

    @Test
    fun `phone dns is used when nobody answers, the name is unknown or secure dns is off`() {
        val calls = AtomicInteger()
        SecureDns(true, ask = { _, _ -> calls.incrementAndGet(); throw IOException("blocked") }, system = { phone }, servers = listOf("a")).use {
            assertEquals(phone, it.resolve("example.com"))
            assertEquals(phone, it.resolve("example.org"))
        }
        assertEquals("a dead server must not slow down every name", 1, calls.get())
        SecureDns(true, ask = { _, q -> reply(q, 3) }, system = { phone }).use { assertEquals(phone, it.resolve("wiki.company.com")) }
        SecureDns(false, ask = { _, _ -> error("must not be asked") }, system = { phone }).use { assertEquals(phone, it.resolve("example.com")) }
    }

    @Test
    fun `an address that does not work is replaced`() {
        fun dns(alive: Set<String>, calls: AtomicInteger = AtomicInteger()) = SecureDns(
            true,
            ask = { s, q -> calls.incrementAndGet(); reply(q, 0, if (s == "a") a(1, 1, 1, 1) else a(2, 2, 2, 2)) },
            system = { phone },
            servers = listOf("a", "b"),
            works = { _, ip, _ -> ip.hostAddress.orEmpty() in alive },
        )
        dns(setOf("1.1.1.1", "2.2.2.2")).use { assertEquals("1.1.1.1", it.resolve("example.com", 443).hostAddress) }
        dns(setOf("2.2.2.2")).use { assertEquals("2.2.2.2", it.resolve("example.com", 443).hostAddress) }
        // Without TLS there is no certificate to prove an address, so the phone's DNS is asked last.
        dns(setOf("2.2.2.2", "10.0.0.1")).use { assertEquals("2.2.2.2", it.resolve("example.com", 80).hostAddress) }
        dns(setOf("10.0.0.1")).use { assertEquals("10.0.0.1", it.resolve("example.com", 443).hostAddress) }
        // Nothing answers: the first address is still given, the engine reports the failure itself.
        dns(emptySet()).use { assertEquals("1.1.1.1", it.resolve("example.com", 443).hostAddress) }
        dns(emptySet()).use { assertEquals("1.1.1.1", it.resolve("example.com").hostAddress) }
    }

    @Test
    fun `simultaneous requests for a name share one lookup`() {
        val calls = AtomicInteger()
        SecureDns(true, ask = { _, q -> calls.incrementAndGet(); Thread.sleep(200); reply(q, 0, a(1, 1, 1, 1)) }, system = { phone }, works = { _, _, _ -> true }).use { d ->
            val t = (1..8).map { Thread { assertEquals("1.1.1.1", d.resolve("example.com", 443).hostAddress) }.apply { start() } }
            t.forEach { it.join() }
        }
        assertEquals(1, calls.get())
    }

    @Test
    fun `local names never leave the phone`() {
        listOf("printer", "nas.local", "router.lan", "192.168.1.1", "a b.com", "").forEach { assertFalse(it, SecureDns.isPublicName(it)) }
        listOf("youtube.com", "xn--p1ai.example.net", "_dns.example.com").forEach { assertTrue(it, SecureDns.isPublicName(it)) }
    }

    @Test
    fun `tpws protocol answers with an address or a dash`() {
        SecureDns(true, ask = { _, q -> reply(q, 0, a(9, 8, 7, 6)) }, system = { throw IOException() }, works = { _, _, _ -> true }).serve().use { d ->
            fun ask(n: String) = Socket("127.0.0.1", d.port).use { s ->
                s.getOutputStream().write("$n\n".toByteArray())
                s.getInputStream().bufferedReader().readText()
            }
            assertEquals("9.8.7.6\n", ask("example.com 443"))
            assertEquals("9.8.7.6\n", ask("example.org"))
            assertEquals("-\n", ask("nas.local"))
        }
    }

    @Test
    fun `broken messages are errors, not crashes`() {
        val q = DnsMessage.query("example.com", DnsMessage.A)
        assertThrows(IOException::class.java) { DnsMessage.parse(ByteArray(3), DnsMessage.A) }
        assertThrows(IOException::class.java) { DnsMessage.parse(reply(q, 2), DnsMessage.A) }
        assertThrows(IOException::class.java) { DnsMessage.parse(reply(q, 0, a(1, 2, 3, 4)).let { it.copyOf(it.size - 2) }, DnsMessage.A) }
    }
}

/** Talks to the real Telegram and DoH servers; runs only with ZAPRETT_LIVE=1. */
class LiveTest {
    @Test
    fun `an address with a wrong certificate never wins`() {
        assumeTrue(System.getenv("ZAPRETT_LIVE") == "1")
        // Both DoH answers point to another site's working server, as a replaced answer would; the phone's DNS is right.
        val other = InetAddress.getAllByName("www.google.com").first { it.address.size == 4 }
        val stub = { _: String, q: ByteArray ->
            q.copyOf().also { it[2] = 0x81.toByte(); it[7] = 1 } + byteArrayOf(0xc0.toByte(), 12, 0, 1, 0, 1, 0, 0, 1, 0, 0, 4) + other.address
        }
        val real = InetAddress.getByName("github.com")
        SecureDns(true, ask = stub, system = { real }).use { assertEquals(real, it.resolve("github.com", 443)) }
        SecureDns(true, ask = stub, system = { real }).use { assertEquals(other, it.resolve("www.google.com", 443)) }
    }

    @Test
    fun `every data center answers through its entrance`() {
        assumeTrue(System.getenv("ZAPRETT_LIVE") == "1")
        val r = runBlocking { TelegramProbe.run(true, { InetAddress.getByName(it).hostAddress }, null) }
        r.targets.forEach { println("$it") }
        assertEquals(8, r.ok)
    }

    @Test
    fun `every direct route to the cdn answers with the keys of the cdn`() {
        assumeTrue(System.getenv("ZAPRETT_LIVE") == "1")
        val cdn = TelegramDc(TelegramNet.CDN_ID)
        WsRoute(TelegramNet.CDN_IP, TelegramNet.CDN_IP, kind = WsRoute.Kind.WS).let { r -> WsConnection.connect(r, 8000).use { TelegramProbe.ask(it, cdn, 8000) } }
        TcpLink.connect(TelegramNet.CDN_IP, 8000).use { TelegramProbe.ask(it, cdn, 8000) }
        // The route of 0.2.0: connects, answers, and it is the wrong server.
        val old = WsRoute("kws2.web.telegram.org", "149.154.167.220")
        val e = assertThrows(IOException::class.java) { WsConnection.connect(old, 8000).use { TelegramProbe.ask(it, cdn, 8000) } }
        assertEquals("another server answered", e.message)
    }

    /** Keeps a bridge open for an outside client: ZAPRETT_BRIDGE=<seconds>. */
    @Test
    fun `bridge for an outside client`() {
        val seconds = System.getenv("ZAPRETT_BRIDGE")?.toLongOrNull()
        assumeTrue(seconds != null)
        TelegramBridge({ InetAddress.getByName(it).hostAddress }, { println(it) }, System.getenv("ZAPRETT_WORKER")).start().use {
            java.io.File(checkNotNull(System.getenv("ZAPRETT_BRIDGE_FILE"))).writeText(it.port.toString())
            Thread.sleep((seconds ?: 0) * 1000)
        }
    }

    @Test
    fun `secure dns servers answer one by one`() {
        assumeTrue(System.getenv("ZAPRETT_LIVE") == "1")
        val ok = SecureDns.SERVERS.count { s ->
            SecureDns(true, log = { println("$s: $it") }, system = { throw IOException("system dns") }, servers = listOf(s)).use { d ->
                runCatching { d.resolve("www.youtube.com") }.onSuccess { println("$s $it") }.isSuccess
            }
        }
        assertTrue("$ok servers of ${SecureDns.SERVERS.size}", ok >= 3)
    }
}
