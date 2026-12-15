package io.github.romankern89.zaprett.telegram

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * One way to reach a Telegram server: a known address, an address from DNS ([ip] is null), or through the engine
 * (then the strategy applies).
 */
data class WsRoute(val host: String, val ip: String?, val socksPort: Int? = null, val kind: Kind = Kind.WSS, val target: String? = null) {
    enum class Kind {
        /** A web entrance of Telegram: WebSocket inside TLS. */
        WSS,

        /** WebSocket without TLS on port 80 of the data center itself. */
        WS,

        /** The data center itself, without WebSocket. */
        TCP,

        /** The user's own Cloudflare Worker, which connects to [target]. */
        WORKER,
    }

    override fun toString() = when (kind) {
        Kind.WSS -> host
        Kind.WS -> "$host:80"
        Kind.TCP -> "$host:443"
        Kind.WORKER -> "own Cloudflare Worker"
    } + when {
        socksPort != null -> " (engine)"
        kind == Kind.WS || kind == Kind.TCP -> ""
        else -> " (${ip ?: "dns"})"
    }
}

/**
 * Minimal WebSocket client for the binary relay: no extensions, client frames masked as RFC 6455 requires.
 * The certificate is always checked against [WsRoute.host] with the system's trusted roots.
 */
class WsConnection private constructor(private val socket: Socket) : TelegramLink {
    private val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))
    private val output: OutputStream = socket.getOutputStream()
    private val random = SecureRandom()
    private var frame = ByteArray(16 * 1024)

    @Volatile private var closed = false

    /** Sends one binary message. */
    override fun send(data: ByteArray, length: Int) = sendFrame(OP_BINARY, data, length)

    @Synchronized
    private fun sendFrame(opcode: Int, data: ByteArray, length: Int) {
        val head = if (length < 126) 2 else if (length < 65536) 4 else 10
        val total = head + 4 + length
        if (frame.size < total) frame = ByteArray(total + total / 4)
        val f = frame
        f[0] = (0x80 or opcode).toByte()
        when (head) {
            2 -> f[1] = (0x80 or length).toByte()
            4 -> {
                f[1] = (0x80 or 126).toByte()
                f[2] = (length shr 8).toByte()
                f[3] = length.toByte()
            }
            else -> {
                f[1] = (0x80 or 127).toByte()
                for (i in 0 until 8) f[2 + i] = (length.toLong() shr (56 - 8 * i)).toByte()
            }
        }
        val mask = ByteArray(4).also { random.nextBytes(it) }
        System.arraycopy(mask, 0, f, head, 4)
        val start = head + 4
        for (i in 0 until length) f[start + i] = (data[i].toInt() xor mask[i and 3].toInt()).toByte()
        output.write(f, 0, total)
        output.flush()
    }

    override fun receive(sink: (ByteArray, Int) -> Unit) {
        val buf = ByteArray(64 * 1024)
        while (!closed) {
            val b0 = try {
                input.readUnsignedByte()
            } catch (_: EOFException) {
                return
            }
            val b1 = input.readUnsignedByte()
            val opcode = b0 and 0x0f
            var left: Long = (b1 and 0x7f).toLong()
            if (left == 126L) left = input.readUnsignedShort().toLong() else if (left == 127L) left = input.readLong()
            if (b1 and 0x80 != 0 || left < 0) throw IOException("bad WebSocket frame")
            if (opcode >= 0x8) {
                if (left > 125) throw IOException("bad WebSocket control frame")
                val payload = ByteArray(left.toInt()).also { input.readFully(it) }
                when (opcode) {
                    OP_CLOSE -> return
                    OP_PING -> sendFrame(OP_PONG, payload, payload.size)
                }
                continue
            }
            // Data frames are parts of one byte stream: pass them on without assembling the message.
            while (left > 0) {
                val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                if (n < 0) throw EOFException("connection lost inside a WebSocket frame")
                sink(buf, n)
                left -= n
            }
        }
    }

    override fun setReadTimeout(ms: Int) {
        socket.soTimeout = ms
    }

    override fun close() {
        closed = true
        runCatching { socket.close() }
    }

    companion object {
        private const val OP_BINARY = 0x2
        private const val OP_CLOSE = 0x8
        private const val OP_PING = 0x9
        private const val OP_PONG = 0xA
        private const val MAX_RESPONSE_HEAD = 16 * 1024

        /** Connects, checks the certificate and upgrades to WebSocket. [onSocket] lets the caller abort the attempt. */
        fun connect(route: WsRoute, timeoutMs: Int, onSocket: (Socket) -> Unit = {}): WsConnection {
            val port = if (route.kind == WsRoute.Kind.WS) 80 else 443
            val path = "/apiws" + if (route.kind == WsRoute.Kind.WORKER) "?dst=${route.target}" else ""
            val tcp = if (route.socksPort != null) {
                Socket(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", route.socksPort)))
            } else {
                Socket()
            }
            onSocket(tcp)
            try {
                tcp.tcpNoDelay = true
                tcp.keepAlive = true
                tcp.soTimeout = timeoutMs
                val target = when {
                    route.socksPort != null -> InetSocketAddress.createUnresolved(route.host, port)
                    else -> InetSocketAddress(requireNotNull(route.ip) { "route without an address" }, port)
                }
                tcp.connect(target, timeoutMs)
                if (route.kind == WsRoute.Kind.WS) return upgrade(tcp, route.host, path).also { tcp.soTimeout = 0 }
                val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(tcp, route.host, 443, true) as SSLSocket
                tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                tls.startHandshake()
                val ws = upgrade(tls, route.host, path)
                tls.soTimeout = 0
                return ws
            } catch (e: Exception) {
                runCatching { tcp.close() }
                throw e
            }
        }

        private fun upgrade(socket: Socket, host: String, path: String): WsConnection {
            val key = Base64.getEncoder().encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })
            val crlf = "\r\n"
            val request = listOf(
                "GET $path HTTP/1.1",
                "Host: $host",
                "Upgrade: websocket",
                "Connection: Upgrade",
                "Sec-WebSocket-Key: $key",
                "Sec-WebSocket-Version: 13",
                "Sec-WebSocket-Protocol: binary",
            ).joinToString(crlf, postfix = crlf + crlf)
            socket.getOutputStream().apply {
                write(request.toByteArray(Charsets.US_ASCII))
                flush()
            }
            val ws = WsConnection(socket)
            val status = ws.readResponseHead()
            if (status != 101) throw IOException("WebSocket refused: HTTP $status")
            return ws
        }
    }

    private fun readResponseHead(): Int {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            if (head.length > MAX_RESPONSE_HEAD) throw IOException("WebSocket answer is too long")
            head.append(input.readUnsignedByte().toChar())
        }
        return head.substring(0, head.indexOf("\r\n")).split(' ').getOrNull(1)?.toIntOrNull() ?: 0
    }
}
