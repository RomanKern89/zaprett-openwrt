package io.github.romankern89.zaprett.telegram

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** MTProto transport framing inside the obfuscated stream. */
enum class Framing(val tag: Int) {
    ABRIDGED(0xef),
    INTERMEDIATE(0xee),
    PADDED(0xdd),
    ;

    companion object {
        fun of(b: Byte): Framing? = entries.firstOrNull { it.tag == (b.toInt() and 0xff) }
    }
}

/**
 * The 64-byte header that starts an obfuscated MTProto connection
 * (https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation).
 *
 * This is transport obfuscation, not message encryption: its key is in the header itself. Messages stay
 * encrypted between the Telegram app and Telegram; the bridge only reads packet lengths, because every
 * WebSocket message has to carry exactly one packet.
 */
class ObfuscatedHeader private constructor(
    val bytes: ByteArray,
    val framing: Framing,
    val namedDc: TelegramDc?,
    /** Decrypts what the client sends after the header. */
    val upload: Cipher,
) {
    companion object {
        const val SIZE = 64

        /** Returns null when the bytes are not an obfuscated MTProto header. */
        fun parse(header: ByteArray): ObfuscatedHeader? {
            if (header.size != SIZE) return null
            val c = ctr(header.copyOfRange(8, 40), header.copyOfRange(40, 56))
            val plain = c.update(header)
            val framing = Framing.of(plain[56]) ?: return null
            if (plain[57] != plain[56] || plain[58] != plain[56] || plain[59] != plain[56]) return null
            return ObfuscatedHeader(header, framing, TelegramNet.dcFromHeader(signedAt(plain)), c)
        }

        private fun signedAt(plain: ByteArray) = ((plain[60].toInt() and 0xff) or (plain[61].toInt() shl 8)).toShort().toInt()

        /**
         * The same header with the data center number written in. The stream cipher is XOR, so only two bytes
         * change and the keys stay the same: the rest of the stream needs no re-encryption.
         */
        fun withDc(header: ByteArray, dc: TelegramDc): ByteArray {
            val plain = ctr(header.copyOfRange(8, 40), header.copyOfRange(40, 56)).update(header)
            val out = header.copyOf()
            val v = dc.signedId
            out[60] = (header[60].toInt() xor plain[60].toInt() xor v).toByte()
            out[61] = (header[61].toInt() xor plain[61].toInt() xor (v shr 8)).toByte()
            return out
        }

        /** A new header of our own (for the connection check), with the ciphers for both directions. */
        fun create(framing: Framing, dc: TelegramDc, random: SecureRandom = SecureRandom()): Session {
            val h = ByteArray(SIZE)
            do {
                random.nextBytes(h)
            } while (isReserved(h))
            for (i in 56..59) h[i] = framing.tag.toByte()
            h[60] = dc.signedId.toByte()
            h[61] = (dc.signedId shr 8).toByte()
            val enc = ctr(h.copyOfRange(8, 40), h.copyOfRange(40, 56))
            val reversed = h.copyOfRange(8, 56).reversedArray()
            val dec = ctr(reversed.copyOfRange(0, 32), reversed.copyOfRange(32, 48))
            val encrypted = enc.update(h)
            System.arraycopy(encrypted, 56, h, 56, 8)
            return Session(h, enc, dec)
        }

        /** First bytes that servers take for another protocol (HTTP, TLS, unobfuscated transports). */
        private fun isReserved(h: ByteArray): Boolean {
            if (h[0] == 0xef.toByte()) return true
            if ((4..7).all { h[it] == 0.toByte() }) return true
            return looksForeign(h) || (0..3).all { h[it] == 0xee.toByte() } || (0..3).all { h[it] == 0xdd.toByte() }
        }

        /** Does the connection start like TLS or HTTP instead of MTProto? */
        fun looksForeign(first: ByteArray): Boolean {
            if (first.size < 4) return false
            if (first[0] == 0x16.toByte() && first[1] == 0x03.toByte()) return true
            return String(first, 0, 4, Charsets.ISO_8859_1) in setOf("GET ", "POST", "HEAD", "OPTI", "PUT ", "CONN")
        }

        private fun ctr(key: ByteArray, iv: ByteArray): Cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
            // CTR uses the same operation for both directions.
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        }
    }

    class Session(val header: ByteArray, val encrypt: Cipher, val decrypt: Cipher)
}

/**
 * Cuts the client's stream into MTProto packets. [feed] takes the encrypted bytes together with their
 * decrypted copy, finds the packet borders in the copy and hands out the untouched encrypted packets.
 */
class PacketSplitter(private val framing: Framing, private val maxPacket: Int = 4 * 1024 * 1024) {
    private var cipher = ByteArray(16 * 1024)
    private var plainHead = ByteArray(4)
    private var size = 0
    private var need = -1 // full length of the current packet, or -1 while its header is incomplete
    private var passThrough = false

    fun feed(encrypted: ByteArray, plain: ByteArray, length: Int, emit: (ByteArray, Int) -> Unit) {
        var pos = 0
        while (pos < length) {
            if (passThrough) {
                emit(encrypted.copyOfRange(pos, length), length - pos)
                return
            }
            val want = if (need > 0) need - size else headerSize(plain[pos]) - size
            val n = minOf(want, length - pos)
            if (size < 4) {
                for (i in 0 until minOf(n, 4 - size)) plainHead[size + i] = plain[pos + i]
            }
            append(encrypted, pos, n)
            pos += n
            if (need <= 0 && size == headerSize(plainHead[0])) {
                need = packetLength()
                if (need <= size || need > maxPacket) {
                    // Not a length we understand: stop cutting, pass the bytes on as they come.
                    passThrough = true
                    emit(cipher, size)
                    size = 0
                    continue
                }
            }
            if (need > 0 && size == need) {
                emit(cipher, size)
                size = 0
                need = -1
            }
        }
    }

    private fun headerSize(first: Byte): Int {
        if (framing != Framing.ABRIDGED) return 4
        val b = (if (size > 0) plainHead[0] else first).toInt() and 0x7f
        return if (b == 0x7f) 4 else 1
    }

    private fun packetLength(): Int {
        fun u(i: Int) = plainHead[i].toInt() and 0xff
        if (framing == Framing.ABRIDGED) {
            val b = u(0) and 0x7f // the top bit asks for a quick acknowledgement
            return if (b == 0x7f) 4 + 4 * (u(1) or (u(2) shl 8) or (u(3) shl 16)) else 1 + 4 * b
        }
        val len = u(0) or (u(1) shl 8) or (u(2) shl 16) or ((u(3) and 0x7f) shl 24)
        return if (len > maxPacket) -1 else 4 + len
    }

    private fun append(src: ByteArray, from: Int, n: Int) {
        if (size + n > cipher.size) cipher = cipher.copyOf(maxOf(cipher.size * 2, size + n))
        System.arraycopy(src, from, cipher, size, n)
        size += n
    }
}
