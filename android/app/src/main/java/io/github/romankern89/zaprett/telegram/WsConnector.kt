package io.github.romankern89.zaprett.telegram

import java.io.IOException
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Opens a WebSocket to a data center over the first route that works. Routes are tried one after another with
 * a short delay (the next one starts early when the previous is slow), and the winner is remembered.
 */
class WsConnector(
    private val pool: ExecutorService,
    private val resolve: (String) -> String?,
    /** SOCKS port of the running engine, or null when there is none. */
    private val enginePort: () -> Int?,
    private val open: (WsRoute, Int, (Socket) -> Unit) -> WsConnection = { r, t, s ->
        // DNS is asked inside the attempt, so a slow resolver does not hold back the known addresses.
        val ready = if (r.ip == null && r.socksPort == null) r.copy(ip = resolve(r.host)) else r
        WsConnection.connect(ready, t, s)
    },
    private val staggerMs: Long = 1500,
    private val attemptTimeoutMs: Int = 8000,
) {
    class Opened(val ws: WsConnection, val route: WsRoute)

    private val lastGood = ConcurrentHashMap<TelegramDc, WsRoute>()
    private val badUntil = ConcurrentHashMap<WsRoute, Long>()

    /** The known addresses first, then what DNS says, then through the engine with the strategy applied. */
    fun routes(dc: TelegramDc): List<WsRoute> {
        val hosts = TelegramNet.hosts(dc)
        val known = TelegramNet.entranceIps(dc)
        val all = LinkedHashSet<WsRoute>()
        lastGood[dc]?.let { if (it.socksPort == null || it.socksPort == enginePort()) all += it }
        known.forEach { ip -> all += WsRoute(hosts.first(), ip) }
        all += WsRoute(hosts.last(), null)
        enginePort()?.let { port -> all += WsRoute(hosts.last(), null, port) }
        if (hosts.size > 1) all += WsRoute(hosts.last(), known.first())
        val now = System.currentTimeMillis()
        // Routes that recently connected but carried no data go last instead of disappearing.
        return all.sortedBy { if ((badUntil[it] ?: 0) > now) 1 else 0 }
    }

    /** The route connected, but Telegram never answered through it. */
    fun reportDead(dc: TelegramDc, route: WsRoute) {
        badUntil[route] = System.currentTimeMillis() + BAD_ROUTE_MS
        lastGood.remove(dc, route)
    }

    fun reportAlive(dc: TelegramDc, route: WsRoute) {
        badUntil.remove(route)
        lastGood[dc] = route
    }

    fun connect(dc: TelegramDc): Opened {
        val queue = ArrayDeque(routes(dc))
        val results = LinkedBlockingQueue<Pair<WsRoute, Result<WsConnection>>>()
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
                startNext()
            }
        } finally {
            synchronized(lock) { done = true }
            results.forEach { it.second.getOrNull()?.close() }
            sockets.values.forEach { runCatching { it.close() } }
        }
        throw IOException("no WebSocket route to $dc: ${error?.message ?: "timed out"}", error)
    }

    private companion object {
        const val BAD_ROUTE_MS = 5 * 60_000L
    }
}
