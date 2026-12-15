package io.github.romankern89.zaprett.telegram

import io.github.romankern89.zaprett.check.ServiceResult
import io.github.romankern89.zaprett.check.TargetResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * Checks Telegram the way the app uses it: asks every data center for the first step of the MTProto handshake
 * (req_pq_multi) and waits for its answer (resPQ). Needs no account. An open port proves nothing here: a
 * throttled data center accepts connections and then does not answer. The keys named in the answer show who it
 * came from: any data center answers this question, but only the CDN can hand out the CDN's files.
 */
object TelegramProbe {
    const val ID = "telegram-app"
    private const val TIMEOUT_MS = 8000
    private const val REQ_PQ_MULTI = 0xbe7e8ef1.toInt()
    private const val RES_PQ = 0x05162463
    private val MAIN_KEYS = listOf(0xd09d1d85de64fd85uL, 0x0bc35f3509f7b7a5uL, 0xc3b42b026ce86b21uL).map { it.toLong() }

    /** What the Telegram app talks to: messages (DC 1-5) and the servers that only give out photos and videos. */
    private val targets: List<Pair<TelegramDc, String>> =
        (1..5).map { TelegramDc(it) to TelegramNet.mainIps.getValue(it) } +
            listOf(TelegramDc(2, true) to "149.154.167.151", TelegramDc(4, true) to "149.154.165.120", TelegramDc(TelegramNet.CDN_ID) to TelegramNet.CDN_IP)

    /** The CDN did not answer although messages go through: photos and videos will not load. */
    fun onlyMediaBlocked(r: ServiceResult): Boolean =
        r.serviceId == ID && r.targets.any { !it.ok && it.url == CDN_NAME } && r.targets.any { it.ok }

    private val CDN_NAME = TelegramDc(TelegramNet.CDN_ID).toString()

    /** [viaBridge]: through the WebSocket entrances; otherwise straight to the data centers, as without zaprett. */
    suspend fun run(viaBridge: Boolean, resolve: (String) -> String?, enginePort: Int?, worker: String? = null): ServiceResult = coroutineScope {
        val pool = Executors.newCachedThreadPool()
        try {
            val connector = WsConnector(pool, resolve, { enginePort }, worker)
            val results = targets.map { (dc, ip) ->
                async(Dispatchers.IO) {
                    val start = System.currentTimeMillis()
                    val error = runCatching { (if (viaBridge) connector.connect(dc).link else TcpLink.connect(ip, TIMEOUT_MS)).use { ask(it, dc, TIMEOUT_MS) } }.exceptionOrNull()
                    TargetResult(dc.toString(), error == null, System.currentTimeMillis() - start, 0, error?.let { it.message ?: it.toString() })
                }
            }.awaitAll()
            ServiceResult(ID, results)
        } finally {
            pool.shutdownNow()
        }
    }

    /** Asks over an open connection; throws when there is no answer or it came from another server. */
    fun ask(link: TelegramLink, dc: TelegramDc, timeoutMs: Int) {
        val session = ObfuscatedHeader.create(Framing.ABRIDGED, dc)
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
        link.setReadTimeout(timeoutMs)
        link.send(session.header)
        link.send(session.encrypt.update(request(nonce)))
        val answer = AnswerCheck(nonce, dc.id == TelegramNet.CDN_ID)
        try {
            link.receive { data, n ->
                if (answer.add(session.decrypt.update(data, 0, n))) throw Answered()
            }
        } catch (_: Answered) {
            return
        }
        throw IOException("closed without an answer")
    }

    private class Answered : RuntimeException()

    /** Abridged packet with an unencrypted req_pq_multi: auth_key_id 0, message id, length 20, constructor, nonce. */
    fun request(nonce: ByteArray, nowMs: Long = System.currentTimeMillis()): ByteArray {
        val body = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
        val messageId = ((nowMs / 1000) shl 32) or ((nowMs % 1000) shl 22)
        body.putLong(0).putLong(messageId).putInt(20).putInt(REQ_PQ_MULTI).put(nonce)
        return byteArrayOf((body.capacity() / 4).toByte()) + body.array()
    }

    /** Collects the answer; it is accepted only when it is a resPQ that repeats our nonce and names the right keys. */
    class AnswerCheck(private val nonce: ByteArray, private val cdn: Boolean) {
        private var data = ByteArray(0)

        fun add(part: ByteArray): Boolean {
            data += part
            if (data.isEmpty() || data.size < 1 + 4 * data[0]) return false
            // Four bytes instead of a packet is a transport error code such as -404 or -429.
            if (data[0].toInt() == 1) throw IOException("Telegram error " + buffer(1).int)
            if (data.size < PQ_AT + 4 || buffer(21).int != RES_PQ || !data.copyOfRange(25, 41).contentEquals(nonce)) throw IOException("unexpected answer")
            if (keys().any { it in MAIN_KEYS } == cdn) throw IOException("another server answered")
            return true
        }

        /** After the server's nonce: pq as a string padded to 4 bytes, then a vector of key fingerprints. */
        private fun keys(): List<Long> = try {
            val b = buffer(PQ_AT + (data[PQ_AT].toInt() and 0xff) / 4 * 4 + 4 + 4)
            List(b.int.coerceIn(0, 16)) { b.long }
        } catch (_: RuntimeException) {
            throw IOException("unexpected answer")
        }

        private fun buffer(at: Int) = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).apply { position(at) }

        private companion object {
            const val PQ_AT = 57
        }
    }
}
