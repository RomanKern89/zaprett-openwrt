package io.github.romankern89.zaprett

import io.github.romankern89.zaprett.check.AutoPick
import io.github.romankern89.zaprett.check.ProbeResult
import io.github.romankern89.zaprett.check.ServiceResult
import io.github.romankern89.zaprett.check.TargetResult
import io.github.romankern89.zaprett.data.BundleRepository
import io.github.romankern89.zaprett.data.DomainList
import io.github.romankern89.zaprett.engine.ListMode
import io.github.romankern89.zaprett.engine.Socks5Udp
import io.github.romankern89.zaprett.engine.Strategies
import io.github.romankern89.zaprett.engine.Strategy
import io.github.romankern89.zaprett.engine.TpwsConfig
import io.github.romankern89.zaprett.update.UpdateChecker
import io.github.romankern89.zaprett.update.Version
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress

class Socks5UdpTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun `ipv4 request is parsed and header kept`() {
        val pkt = bytes(0, 0, 0, 1, 8, 8, 8, 8, 0, 53, 0xAA, 0xBB)
        val p = assertNotNullV(Socks5Udp.parse(pkt, pkt.size))
        assertEquals(InetAddress.getByName("8.8.8.8"), p.target.address)
        assertEquals(53, p.target.port)
        assertEquals(10, p.payloadOffset)
        assertArrayEquals(pkt.copyOfRange(0, 10), p.header)
    }

    @Test
    fun `domain request is parsed without resolving`() {
        val host = "example.com".toByteArray()
        val pkt = bytes(0, 0, 0, 3, host.size) + host + bytes(1, 0xBB, 0x42)
        val p = assertNotNullV(Socks5Udp.parse(pkt, pkt.size))
        assertEquals("example.com", p.target.host)
        assertNull(p.target.address)
        assertEquals(443, p.target.port)
        assertEquals(pkt.size - 1, p.payloadOffset)
    }

    @Test
    fun `ipv6 request is parsed`() {
        val addr = InetAddress.getByName("2001:4860:4860::8888").address
        val pkt = bytes(0, 0, 0, 4) + addr + bytes(0, 53, 1)
        val p = assertNotNullV(Socks5Udp.parse(pkt, pkt.size))
        assertEquals(InetAddress.getByAddress(addr), p.target.address)
        assertEquals(22, p.payloadOffset)
    }

    @Test
    fun `malformed packets are rejected`() {
        assertNull(Socks5Udp.parse(bytes(0, 0, 0), 3))                          // too short
        assertNull(Socks5Udp.parse(bytes(0, 0, 1, 1, 1, 1, 1, 1, 0, 53), 10))   // fragment
        assertNull(Socks5Udp.parse(bytes(1, 0, 0, 1, 1, 1, 1, 1, 0, 53), 10))   // RSV != 0
        assertNull(Socks5Udp.parse(bytes(0, 0, 0, 9, 1, 1, 1, 1, 0, 53), 10))   // unknown ATYP
        assertNull(Socks5Udp.parse(bytes(0, 0, 0, 1, 1, 1, 1, 1, 0, 0), 10))    // port 0
        assertNull(Socks5Udp.parse(bytes(0, 0, 0, 1, 1, 1, 1), 7))              // truncated address
        val bad = "ex ample".toByteArray()
        assertNull(Socks5Udp.parse(bytes(0, 0, 0, 3, bad.size) + bad + bytes(0, 53), 4 + 1 + bad.size + 2))
    }

    @Test
    fun `reply header round-trips through the parser`() {
        val h = Socks5Udp.header(InetAddress.getByName("1.2.3.4"), 5353)
        val p = assertNotNullV(Socks5Udp.parse(h, h.size))
        assertEquals(5353, p.target.port)
        assertEquals(InetAddress.getByName("1.2.3.4"), p.target.address)
    }
}

class TpwsConfigTest {
    private val st = Strategies.byId(Strategies.DEFAULT_ID)

    @Test
    fun `services mode lists hostlists, excludes and the udp relay`() {
        val a = TpwsConfig(1080, 5000, st, ListMode.SERVICES, listOf("/a.txt", "/b.txt"), listOf("/ex.txt")).toArgs()
        assertTrue("--socks" in a)
        assertTrue("--bind-addr=127.0.0.1" in a)
        assertTrue("--port=1080" in a)
        assertTrue("--socks-udp-relay=5000" in a)
        assertTrue("--hostlist=/a.txt" in a && "--hostlist=/b.txt" in a)
        assertTrue("--hostlist-exclude=/ex.txt" in a)
        assertTrue(a.none { it.startsWith("--hostlist-domains") })
        assertEquals(st.args, a.takeLast(st.args.size))
    }

    @Test
    fun `nothing selected means the guard domain, never every site`() {
        val a = TpwsConfig(1080, null, st, ListMode.SERVICES, emptyList(), emptyList()).toArgs()
        assertTrue("--hostlist-domains=${TpwsConfig.GUARD_DOMAIN}" in a)
        assertTrue(a.none { it.startsWith("--hostlist=") })
        assertTrue(a.none { it.startsWith("--socks-udp-relay") })
    }

    @Test
    fun `all mode has no host list but keeps exclusions`() {
        val a = TpwsConfig(1080, null, st, ListMode.ALL, listOf("/a.txt"), listOf("/ex.txt")).toArgs()
        assertTrue(a.none { it.startsWith("--hostlist=") || it.startsWith("--hostlist-domains") })
        assertTrue("--hostlist-exclude=/ex.txt" in a)
    }

    @Test
    fun `every built-in strategy has a unique id, names in three languages and options`() {
        assertEquals(Strategies.all.size, Strategies.all.map { it.id }.toSet().size)
        for (s in Strategies.all) {
            assertTrue(s.id, s.args.isNotEmpty() && s.args.all { it.startsWith("--") })
            for (l in listOf("ru", "en", "zh")) assertTrue("${s.id}/$l", s.name(l).isNotBlank())
        }
        assertEquals(Strategies.DEFAULT_ID, Strategies.byId("no-such-id").id)
    }
}

class AutoPickTest {
    private fun st(id: String) = Strategy(id, listOf("--x"), mapOf("en" to id), mapOf("en" to id))
    private fun res(ok: Int, total: Int, ms: Long) = ProbeResult(
        listOf(ServiceResult("s", List(total) { TargetResult("u$it", it < ok, ms, 0, null) })),
    )
    private fun sc(id: String, ok: Int, total: Int, ms: Long) = AutoPick.Scored(st(id), res(ok, total, ms))

    @Test
    fun `most opened wins over faster`() {
        val r = listOf(sc("a", 3, 5, 100), sc("b", 5, 5, 900))
        assertEquals("b", AutoPick.best(r, res(1, 5, 50))?.strategy?.id)
    }

    @Test
    fun `clearly faster wins among equal`() {
        val r = listOf(sc("a", 5, 5, 1500), sc("b", 5, 5, 300))
        assertEquals("b", AutoPick.best(r, null)?.strategy?.id)
    }

    @Test
    fun `tie keeps the current strategy`() {
        val r = listOf(sc("a", 5, 5, 300), sc("b", 5, 5, 340), sc("c", 5, 5, 320))
        assertEquals("b", AutoPick.best(r, null, currentId = "b")?.strategy?.id)
    }

    @Test
    fun `tie without the current one picks the earliest in the list`() {
        val r = listOf(sc("general", 5, 5, 340), sc("special", 5, 5, 300))
        assertEquals("general", AutoPick.best(r, null, currentId = "other")?.strategy?.id)
    }

    @Test
    fun `nothing is chosen when strategies open less than the bare network`() {
        assertNull(AutoPick.best(listOf(sc("a", 2, 5, 100)), res(4, 5, 100)))
        assertNull(AutoPick.best(listOf(sc("a", 0, 5, 100)), null))
        assertNull(AutoPick.best(emptyList(), null))
    }

    @Test
    fun `no blocking only when every target opens without the bypass`() {
        assertTrue(AutoPick.noBlocking(res(5, 5, 100)))
        assertFalse(AutoPick.noBlocking(res(4, 5, 100)))
        assertFalse(AutoPick.noBlocking(res(0, 0, 0)))
        assertFalse(AutoPick.noBlocking(null))
    }
}

class VersionTest {
    @Test
    fun `parse and order`() {
        val v = { s: String -> requireNotNull(Version.parse(s)) { s } }
        assertTrue(v("0.1.0") < v("0.1.1"))
        assertTrue(v("0.1.9") < v("0.2.0"))
        assertTrue(v("0.10.0") > v("0.9.9"))
        assertTrue(v("1.0.0-rc1") < v("1.0.0"))
        assertTrue(v("1.0.0-rc1") < v("1.0.0-rc2"))
        assertEquals(v("v1.2.3"), v("1.2.3"))
        assertEquals("1.2.3-beta", v("1.2.3-beta").toString())
    }

    @Test
    fun `garbage and foreign tags are rejected`() {
        for (s in listOf("", "1.2", "1.2.3.4", "a.b.c", "1.2.3-", "1.2.3-bad suffix")) assertNull(s, Version.parse(s))
        assertEquals(Version(0, 2, 0, null), Version.fromTag("android-v0.2.0"))
        assertNull(Version.fromTag("win-v0.1.4"))
        assertNull(Version.fromTag("v1.1.0-r1"))
    }
}

class UpdateManifestTest {
    private val sha = "a".repeat(64)

    @Test
    fun `valid manifest`() {
        val u = assertNotNullV(UpdateChecker.parseManifest(
            """{"version":"0.2.0","apk_url":"https://github.com/x/y/releases/download/android-v0.2.0/z.apk","sha256":"${sha.uppercase()}","size":123,"notes":"n"}""",
            "pages",
        ))
        assertEquals(Version(0, 2, 0, null), u.version)
        assertEquals(sha, u.sha256)
        assertEquals(123L, u.size)
        assertEquals("pages", u.source)
    }

    @Test
    fun `manifest without https, hash or with a bad version is refused`() {
        assertNull(UpdateChecker.parseManifest("""{"version":"0.2.0","apk_url":"http://x/z.apk","sha256":"$sha"}""", "p"))
        assertNull(UpdateChecker.parseManifest("""{"version":"0.2.0","apk_url":"https://x/z.apk"}""", "p"))
        assertNull(UpdateChecker.parseManifest("""{"version":"0.2.0","apk_url":"https://x/z.apk","sha256":"xyz"}""", "p"))
        assertNull(UpdateChecker.parseManifest("""{"version":"two","apk_url":"https://x/z.apk","sha256":"$sha"}""", "p"))
    }

    @Test
    fun `sha256sums file`() {
        val m = UpdateChecker.parseSums("${sha}  zaprett-0.2.0.apk\n${"B".repeat(64)} *other.bin\njunk line\n")
        assertEquals(mapOf("zaprett-0.2.0.apk" to sha, "other.bin" to "b".repeat(64)), m)
    }

    @Test
    fun `sha256 of a file`() {
        val f = File.createTempFile("zaprett", ".bin")
        try {
            f.writeText("abc")
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", UpdateChecker.sha256(f))
        } finally {
            f.delete()
        }
    }
}

class DomainListTest {
    @Test
    fun `user input is normalised`() {
        val got = DomainList.parse(
            """
            https://Example.COM/path?x=1
            *.youtube.com
            .discord.gg
            rutracker.org:443   # comment
            # whole line comment
            bad domain.com
            localhost
            -bad.com
            example.com
            """.trimIndent(),
        )
        assertEquals(listOf("example.com", "youtube.com", "discord.gg", "rutracker.org"), got)
    }
}

class BundleTest {
    /** The real presets.json shipped in the APK (copied from the router package by prepareBundle). */
    private fun presets(): String {
        val candidates = listOf(
            "../packages/zaprett/files/usr/share/zaprett/presets.json",
            "../../packages/zaprett/files/usr/share/zaprett/presets.json",
        )
        return candidates.map(::File).first { it.isFile }.readText()
    }

    @Test
    fun `shipped presets parse with names, lists and test targets`() {
        val services = BundleRepository.parseServices(presets())
        assertTrue(services.size >= 5)
        assertEquals(services.size, services.map { it.id }.toSet().size)
        for (s in services) {
            assertTrue(s.id, s.name("ru").isNotBlank())
            assertTrue(s.id, s.name("en").isNotBlank())
            assertTrue(s.id, s.targets.all { it.url.startsWith("https://") || it.url.startsWith("http://") })
        }
        assertTrue(services.any { it.id == "youtube" && it.lists.isNotEmpty() && it.targets.isNotEmpty() })
    }
}

private fun <T> assertNotNullV(v: T?): T {
    assertNotNull(v)
    return requireNotNull(v)
}
