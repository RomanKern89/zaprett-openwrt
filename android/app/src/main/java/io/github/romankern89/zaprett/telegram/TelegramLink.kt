package io.github.romankern89.zaprett.telegram

import java.io.Closeable
import java.net.InetSocketAddress
import java.net.Socket

/** An open connection to a Telegram server that carries the obfuscated MTProto stream. */
interface TelegramLink : Closeable {
    /** Sends one packet (or the transport header) as a whole. */
    fun send(data: ByteArray, length: Int = data.size)

    /** Reads until the server closes the connection, handing the bytes to [sink] as they arrive. */
    fun receive(sink: (ByteArray, Int) -> Unit)

    fun setReadTimeout(ms: Int)
}

/** The stream as it is, without WebSocket. */
class TcpLink private constructor(private val socket: Socket) : TelegramLink {
    private val output = socket.getOutputStream()

    @Synchronized
    override fun send(data: ByteArray, length: Int) = output.write(data, 0, length)

    override fun receive(sink: (ByteArray, Int) -> Unit) {
        val input = socket.getInputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) return
            sink(buf, n)
        }
    }

    override fun setReadTimeout(ms: Int) {
        socket.soTimeout = ms
    }

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        fun connect(ip: String, timeoutMs: Int, onSocket: (Socket) -> Unit = {}): TcpLink {
            val s = Socket()
            onSocket(s)
            try {
                s.tcpNoDelay = true
                s.keepAlive = true
                s.connect(InetSocketAddress(ip, 443), timeoutMs)
                return TcpLink(s)
            } catch (e: Exception) {
                runCatching { s.close() }
                throw e
            }
        }
    }
}
