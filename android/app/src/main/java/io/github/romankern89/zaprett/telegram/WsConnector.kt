package io.github.romankern89.zaprett.telegram

import java.io.IOException
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Opens a connection to a data center over the first route that works. Routes are tried one after another with
 * a short delay (the next one starts early when the previous is slow), and the winner is remembered.
 */
class WsConnector(
    private val pool: ExecutorService,
    private val resolve: (String) -> String?,
    /** SOCKS port of the running engine, or null when there is none. */
    private val enginePort: () -> Int?,
    /** Host name of the user's own Cloudflare Worker (android/worker), or null. */
    private val worker: String? = null,
    open: ((WsRoute, Int, (Socket) -> Unit) -> TelegramLink)? = null,
    private val staggerMs: Long = 1500,
    private val attemptTimeoutMs: Int = 8000,
) {
    class Opened(val link: TelegramLink, val route: WsRoute)

    private val open = open ?: ::openRoute
    private val answeredUntil = ConcurrentHashMap<WsRoute, Long>()

    private val lastGood = ConcurrentHashMap<TelegramDc, WsRoute>()
    private val badUntil = ConcurrentHashMap<WsRoute, Long>()

    private fun openRoute(route: WsRoute, timeoutMs: Int, onSocket: (Socket) -> Unit): TelegramLink {
        if (route.kind == WsRoute.Kind.TCP) {
            // A throttled server accepts the connection and stays silent, so it has to answer a question first.
            if ((answeredUntil[route] ?: 0) < System.currentTimeMillis()) {
                TcpLink.connect(route.host, timeoutMs, onSocket).use { TelegramProbe.ask(it, TelegramDc(TelegramNet.CDN_ID), timeoutMs) }
                answeredUntil[route] = System.currentTimeMillis() + ANSWER_VALID_MS
            }
            return TcpLink.connect(route.host, timeoutMs, onSocket)
        }
        // DNS is asked inside the attempt, so a slow resolver does not hold back the known addresses.
        val ready = if (route.ip == null && route.socksPort == null) route.copy(ip = resolve(route.host)) else route
        return WsConnection.connect(ready, timeoutMs, onSocket)
    }

    private fun workerRoutes(dc: TelegramDc): List<WsRoute> {
        if (worker == null) return emptyList()
        val direct = WsRoute(worker, null, kind = WsRoute.Kind.WORKER, target = TelegramNet.mainIps.getValue(dc.id))
        // Cloudflare is throttled by site name in places, so the strategy goes first.
        return listOfNotNull(enginePort()?.let { direct.copy(socksPort = it) }, direct)
    }

    private fun cdnRoutes(dc: TelegramDc): List<WsRoute> = workerRoutes(dc) + listOf(
        WsRoute(TelegramNet.CDN_IP, TelegramNet.CDN_IP, kind = WsRoute.Kind.WS),
        WsRoute(TelegramNet.CDN_IP, TelegramNet.CDN_IP, kind = WsRoute.Kind.TCP),
        WsRoute(TelegramNet.CDN_IP6, TelegramNet.CDN_IP6, kind = WsRoute.Kind.TCP),
    )

    private fun entranceRoutes(dc: TelegramDc): List<WsRoute> {
        val hosts = TelegramNet.hosts(dc)
        val known = TelegramNet.entranceIps(dc)
        val all = mutableListOf<WsRoute>()
        known.forEach { ip -> all += WsRoute(hosts.first(), ip) }
        all += WsRoute(hosts.last(), null)
        enginePort()?.let { port -> all += WsRoute(hosts.last(), null, port) }
        if (hosts.size > 1) all += WsRoute(hosts.last(), known.first())
        return all + workerRoutes(dc)
    }

    /**
     * The known addresses first, then what DNS says, then through the engine with the strategy applied, then the
     * user's Worker. For the CDN the Worker goes first: it is set up when the provider blocks the CDN's address.
     */
    fun routes(dc: TelegramDc): List<WsRoute> {
        val all = LinkedHashSet<WsRoute>()
        lastGood[dc]?.let { if (it.socksPort == null || it.socksPort == enginePort()) all += it }
        all += if (dc.id == TelegramNet.CDN_ID) cdnRoutes(dc) else entranceRoutes(dc)
        val now = System.currentTimeMillis()
        // Routes that recently connected but carried no data go last instead of disappearing.
        return all.sortedBy { if ((badUntil[it] ?: 0) > now) 1 else 0 }
    }

    /** The route connected, but Telegram never answered through it. */
    fun reportDead(dc: TelegramDc, route: WsRoute) {
        badUntil[route] = System.currentTimeMillis() + BAD_ROUTE_MS
        answeredUntil.remove(route)
        lastGood.remove(dc, route)
    }

    fun reportAlive(dc: TelegramDc, route: WsRoute) {
        badUntil.remove(route)
        lastGood[dc] = route
    }

    fun connect(dc: TelegramDc): Opened {
        val queue = ArrayDeque(routes(dc))
        val results = LinkedBlockingQueue<Pair<WsRoute, Result<TelegramLink>>>()
        val sockets = ConcurrentHashMap<WsRoute, Socket>()
        var running = 0
        var done = false
        val lock = Any()
        var error: Throwable? = null

        fun startNext(): Boolean {
            val route = queue.removeFirstOrNull() ?: return false
            running++
            pool.execute {
                val r = runCatching { open(route, attemptTimeoutMs) { sockets[route] = it } }
                val late = synchronized(lock) {
                    if (!done) results.add(route to r)
                    done
                }
                if (late) r.getOrNull()?.close()
            }
            return true
        }

        startNext()
        try {
            while (running > 0) {
                val wait = if (queue.isEmpty()) attemptTimeoutMs * 3L else staggerMs
                val next = results.poll(wait, TimeUnit.MILLISECONDS)
                if (next == null) {
                    if (!startNext()) break
                    continue
                }
                running--
                val (route, result) = next
                result.onSuccess {
                    sockets.remove(route)
                    return Opened(it, route)
                }
                error = result.exceptionOrNull()
                // The next connection should not wait for this route again.
                badUntil[route] = System.currentTimeMillis() + FAILED_ROUTE_MS
                lastGood.remove(dc, route)
                startNext()
            }
        } finally {
            synchronized(lock) { done = true }
            results.forEach { it.second.getOrNull()?.close() }
            sockets.values.forEach { runCatching { it.close() } }
        }
        throw IOException("no route to $dc: ${error?.message ?: "timed out"}", error)
    }

    private companion object {
        const val BAD_ROUTE_MS = 5 * 60_000L
        const val FAILED_ROUTE_MS = 60_000L
        const val ANSWER_VALID_MS = 10 * 60_000L
    }
}
