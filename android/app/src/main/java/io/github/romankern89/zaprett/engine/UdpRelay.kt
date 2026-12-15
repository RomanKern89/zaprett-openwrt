package io.github.romankern89.zaprett.engine

import android.util.Log
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * SOCKS5 UDP relay for the tunnel. tpws relays TCP only; the patched tpws answers UDP ASSOCIATE with
 * the address of this relay, so the tunnel sends UDP here and we forward it directly to the network.
 * The app is excluded from its own VPN, so these sockets do not loop back into the tunnel.
 *
 * QUIC (UDP 443) is dropped when [blockQuic] is set: browsers and apps then fall back to TCP, where
 * tpws applies the strategy. Everything else (voice calls, games, DNS of apps that bypass the system
 * resolver) works as without the VPN.
 */
class UdpRelay(
    private val blockQuic: Boolean,
    private val resolve: (String) -> InetAddress = { InetAddress.getByName(it) },
) : Closeable {
    private val selector = Selector.open()
    private val relay: DatagramChannel = DatagramChannel.open().apply {
        configureBlocking(false)
        // tpws tells the tunnel to send UDP to 127.0.0.1 (IPv4); getLoopbackAddress() is ::1 on Android.
        bind(InetSocketAddress(LOOPBACK_V4, 0))
    }
    val port: Int = (relay.localAddress as InetSocketAddress).port

    private class Flow(val client: SocketAddress, val header: ByteArray, val channel: DatagramChannel) {
        @Volatile var lastActive = System.currentTimeMillis()
    }

    private val flows = HashMap<String, Flow>()
    private val resolver = Executors.newFixedThreadPool(4) { r -> Thread(r, "zaprett-udp-dns").apply { isDaemon = true } }
    private val resolved = ConcurrentLinkedQueue<Triple<SocketAddress, Socks5UdpPacket, ByteArray>>()
    private val dnsCache = HashMap<String, Pair<InetAddress, Long>>()
    private val thread = Thread(::loop, "zaprett-udp-relay")
    @Volatile private var running = true

    val droppedQuic = AtomicLong()
    val forwarded = AtomicLong()

    fun start(): UdpRelay {
        relay.register(selector, SelectionKey.OP_READ)
        thread.isDaemon = true
        thread.start()
        return this
    }

    private fun loop() {
        val buf = ByteBuffer.allocateDirect(65536)
        val arr = ByteArray(65536)
        var lastSweep = System.currentTimeMillis()
        while (running) {
            try {
                selector.select(1000)
                if (!running) break
                val it = selector.selectedKeys().iterator()
                while (it.hasNext()) {
                    val key = it.next()
                    it.remove()
                    if (!key.isValid || !key.isReadable) continue
                    val ch = key.channel() as DatagramChannel
                    buf.clear()
                    val from = runCatching { ch.receive(buf) }.getOrNull() ?: continue
                    buf.flip()
                    val n = buf.remaining()
                    buf.get(arr, 0, n)
                    if (ch === relay) onClientPacket(from, arr, n) else onUpstreamPacket(key.attachment() as Flow, arr, n)
                }
                while (true) {
                    val (client, pkt, data) = resolved.poll() ?: break
                    pkt.target.address?.let { send(client, pkt, data, it) }
                }
                val now = System.currentTimeMillis()
                if (now - lastSweep > 5000) {
                    sweep(now)
                    lastSweep = now
                }
            } catch (e: Exception) {
                if (running) Log.w(TAG, "relay loop: ${e.message}")
            }
        }
    }

    private fun onClientPacket(client: SocketAddress, arr: ByteArray, n: Int) {
        val pkt = Socks5Udp.parse(arr, n) ?: return
        if (blockQuic && pkt.target.port == 443) {
            droppedQuic.incrementAndGet()
            return
        }
        val data = arr.copyOfRange(pkt.payloadOffset, n)
        val addr = pkt.target.address
        if (addr != null) {
            send(client, pkt, data, addr)
            return
        }
        val cached = synchronized(dnsCache) { dnsCache[pkt.target.host] }
        if (cached != null && cached.second > System.currentTimeMillis()) {
            send(client, pkt, data, cached.first)
            return
        }
        resolver.execute {
            val a = runCatching { resolve(pkt.target.host) }.getOrNull() ?: return@execute
            synchronized(dnsCache) { dnsCache[pkt.target.host] = a to (System.currentTimeMillis() + 60_000) }
            resolved.add(Triple(client, Socks5UdpPacket(UdpTarget(pkt.target.host, a, pkt.target.port), pkt.header, pkt.payloadOffset), data))
            selector.wakeup()
        }
    }

    private fun send(client: SocketAddress, pkt: Socks5UdpPacket, data: ByteArray, addr: InetAddress) {
        val key = client.toString() + "|" + pkt.header.joinToString(",")
        var flow = flows[key]
        if (flow == null) {
            if (flows.size >= MAX_FLOWS) evictOldest()
            val ch = DatagramChannel.open()
            ch.configureBlocking(false)
            runCatching { ch.connect(InetSocketAddress(addr, pkt.target.port)) }.onFailure {
                ch.close()
                return
            }
            flow = Flow(client, pkt.header, ch)
            ch.register(selector, SelectionKey.OP_READ, flow)
            flows[key] = flow
        }
        flow.lastActive = System.currentTimeMillis()
        runCatching { flow.channel.write(ByteBuffer.wrap(data)) }
        forwarded.incrementAndGet()
    }

    private fun onUpstreamPacket(flow: Flow, arr: ByteArray, n: Int) {
        flow.lastActive = System.currentTimeMillis()
        val out = ByteBuffer.allocate(flow.header.size + n)
        out.put(flow.header)
        out.put(arr, 0, n)
        out.flip()
        runCatching { relay.send(out, flow.client) }
    }

    private fun sweep(now: Long) {
        val idle = flows.entries.filter { now - it.value.lastActive > FLOW_IDLE_MS }
        idle.forEach {
            runCatching { it.value.channel.close() }
            flows.remove(it.key)
        }
    }

    private fun evictOldest() {
        val oldest = flows.entries.minByOrNull { it.value.lastActive } ?: return
        runCatching { oldest.value.channel.close() }
        flows.remove(oldest.key)
    }

    val flowCount: Int get() = flows.size

    override fun close() {
        running = false
        selector.wakeup()
        runCatching { thread.join(2000) }
        resolver.shutdownNow()
        flows.values.forEach { runCatching { it.channel.close() } }
        flows.clear()
        runCatching { relay.close() }
        runCatching { selector.close() }
    }

    companion object {
        private const val TAG = "zaprett.udp"
        val LOOPBACK_V4: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        private const val MAX_FLOWS = 1024
        private const val FLOW_IDLE_MS = 120_000L
    }
}
