package io.github.romankern89.zaprett.telegram

import io.github.romankern89.zaprett.check.ServiceResult
import io.github.romankern89.zaprett.check.TargetResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * Checks Telegram the way the app uses it: asks every data center for the first step of the MTProto handshake
 * (req_pq_multi) and waits for its answer (resPQ). Needs no account. An open port proves nothing here: a
 * throttled data center accepts connections and then does not answer.
 */
object TelegramProbe {
    const val ID = "telegram-app"
    private const val TIMEOUT_MS = 8000
    private const val REQ_PQ_MULTI = 0xbe7e8ef1.toInt()
    private const val RES_PQ = 0x05162463

    /** [viaBridge]: through the WebSocket entrances; otherwise straight to the data centers, as without zaprett. */
    suspend fun run(viaBridge: Boolean, resolve: (String) -> String?, enginePort: Int?): ServiceResult = coroutineScope {
        val pool = Executors.newCachedThreadPool()
        try {
            val connector = WsConnector(pool, resolve, { enginePort })
            val results = TelegramNet.mainIps.map { (id, ip) ->
                async(Dispatchers.IO) {
                    val dc = TelegramDc(id)
                    val start = System.currentTimeMillis()
                    val error = runCatching { if (viaBridge) askWs(connector, dc) else askDirect(ip, dc) }.exceptionOrNull()
                    TargetResult(dc.toString(), error == null, System.currentTimeMillis() - start, 0, error?.let { it.message ?: it.toString() })
                }
            }.awaitAll()
            ServiceResult(ID, results)
        } finally {
            pool.shutdownNow()
        }
    }

    private fun askWs(connector: WsConnector, dc: TelegramDc) {
        val session = ObfuscatedHeader.create(Framing.ABRIDGED, dc)
        val nonce = nonce()
        connector.connect(dc).ws.use { ws ->
            ws.setReadTimeout(TIMEOUT_MS)
            ws.send(session.header)
            ws.send(session.encrypt.update(request(nonce)))
            val answer = AnswerCheck(nonce)
            try {
                ws.receive { data, n ->
                    if (answer.add(session.decrypt.update(data, 0, n))) throw Answered()
                }
            } catch (_: Answered) {
                return
            }
            throw IOException("closed without an answer")
        }
    }

    private fun askDirect(ip: String, dc: TelegramDc) {
        val session = ObfuscatedHeader.create(Framing.ABRIDGED, dc)
        val nonce = nonce()
        Socket().use { s ->
            s.soTimeout = TIMEOUT_MS
            s.connect(InetSocketAddress(ip, 443), TIMEOUT_MS)
            s.getOutputStream().write(session.header + session.encrypt.update(request(nonce)))
            val answer = AnswerCheck(nonce)
            val input: InputStream = s.getInputStream()
            val buf = ByteArray(1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) throw EOFException("closed without an answer")
                if (answer.add(session.decrypt.update(buf, 0, n))) return
            }
        }
    }

    private class Answered : RuntimeException()

    private fun nonce() = ByteArray(16).also { SecureRandom().nextBytes(it) }

    /** Abridged packet with an unencrypted req_pq_multi: auth_key_id 0, message id, length 20, constructor, nonce. */
    fun request(nonce: ByteArray, nowMs: Long = System.currentTimeMillis()): ByteArray {
        val body = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
        val messageId = ((nowMs / 1000) shl 32) or ((nowMs % 1000) shl 22)
        body.putLong(0).putLong(messageId).putInt(20).putInt(REQ_PQ_MULTI).put(nonce)
        return byteArrayOf((body.capacity() / 4).toByte()) + body.array()
    }

    /** Collects the answer; it is accepted only when it is a resPQ that repeats our nonce. */
    class AnswerCheck(private val nonce: ByteArray) {
        private var data = ByteArray(0)

        fun add(part: ByteArray): Boolean {
            data += part
            if (data.size < 1 + 20 + 4 + 16) {
                // Four bytes instead of a packet is a transport error code such as -404 or -429.
                if (data.size == 5 && data[0].toInt() == 1) throw IOException("Telegram error " + intAt(1))
                return false
            }
            if (intAt(21) != RES_PQ || !data.copyOfRange(25, 41).contentEquals(nonce)) throw IOException("unexpected answer")
            return true
        }

        private fun intAt(i: Int) = ByteBuffer.wrap(data, i, 4).order(ByteOrder.LITTLE_ENDIAN).int
    }
}
