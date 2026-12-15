package io.github.romankern89.zaprett.check

import android.content.Context
import io.github.romankern89.zaprett.data.Service
import io.github.romankern89.zaprett.data.TestTarget
import io.github.romankern89.zaprett.engine.EngineLog
import io.github.romankern89.zaprett.engine.ListMode
import io.github.romankern89.zaprett.engine.SecureDns
import io.github.romankern89.zaprett.engine.Strategy
import io.github.romankern89.zaprett.engine.TpwsConfig
import io.github.romankern89.zaprett.engine.TpwsProcess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

data class TargetResult(val url: String, val ok: Boolean, val ms: Long, val bytes: Long, val error: String?)

data class ServiceResult(val serviceId: String, val targets: List<TargetResult>) {
    val ok: Int get() = targets.count { it.ok }
    val total: Int get() = targets.size
}

data class ProbeResult(val services: List<ServiceResult>) {
    val ok: Int get() = services.sumOf { it.ok }
    val total: Int get() = services.sumOf { it.total }
    val avgMs: Long get() = services.flatMap { it.targets }.filter { it.ok }.map { it.ms }.average().let { if (it.isNaN()) Long.MAX_VALUE else it.toLong() }
}

/**
 * Checks whether sites open: downloads each test target (the same targets as the router and Windows
 * versions use) directly or through a tpws SOCKS port. The app is excluded from its own VPN, so a
 * "direct" probe always shows the provider's network as it is.
 */
object Prober {
    private const val TIMEOUT_MS = 7000

    suspend fun probe(services: List<Service>, socksPort: Int?): ProbeResult = coroutineScope {
        val results = services.map { s ->
            async(Dispatchers.IO) { ServiceResult(s.id, s.targets.map { fetch(it, socksPort) }) }
        }.awaitAll()
        ProbeResult(results)
    }

    private fun fetch(t: TestTarget, socksPort: Int?): TargetResult {
        val start = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(t.url)
            conn = if (socksPort != null) {
                url.openConnection(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))) as HttpURLConnection
            } else {
                url.openConnection() as HttpURLConnection
            }
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            var total = 0L
            val buf = ByteArray(16384)
            val need = maxOf(t.minBytes, 1)
            stream?.use { s ->
                while (total < need) {
                    if (System.currentTimeMillis() - start > TIMEOUT_MS * 2) break
                    val n = s.read(buf)
                    if (n < 0) break
                    total += n
                }
            }
            val ms = System.currentTimeMillis() - start
            // A TLS handshake that completed and a server answer are what the DPI blocks; any HTTP
            // status proves the connection passed. min_bytes catches throttling that cuts the stream.
            val ok = code > 0 && total >= t.minBytes
            TargetResult(t.url, ok, ms, total, if (ok) null else "http $code, $total bytes")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TargetResult(t.url, false, System.currentTimeMillis() - start, 0, e.javaClass.simpleName + ": " + (e.message ?: ""))
        } finally {
            conn?.disconnect()
        }
    }

    /** Runs the probe through a temporary tpws with [strategy] (its own port; the running bypass is not touched). */
    suspend fun probeStrategy(
        context: Context,
        strategy: Strategy,
        services: List<Service>,
        hostlists: List<String>,
        excludes: List<String>,
        mode: ListMode,
        log: EngineLog,
        dns: SecureDns? = null,
    ): ProbeResult = withContext(Dispatchers.IO) {
        val cfg = TpwsConfig(TpwsProcess.freePort(), null, strategy, mode, hostlists, excludes, dnsPort = dns?.port)
        val p = TpwsProcess.start(context, cfg, log)
        try {
            ensureActive()
            dns?.useEngine(cfg.socksPort)
            probe(services, cfg.socksPort)
        } finally {
            p.close()
        }
    }
}
