package app.pocketcalc.crypto

import java.nio.ByteBuffer

/**
 * Pads every payload to a multiple of 256 bytes before Signal encryption, so ciphertext length
 * reveals only a coarse size bucket ("short message" vs "photo manifest"), not the exact length.
 *
 * Layout: version (1) | payload length (4, big-endian) | payload | zero padding.
 */
object EnvelopePadding {
    private const val VERSION: Byte = 1
    private const val HEADER = 5
    private const val BUCKET = 256

    fun encode(payload: ByteArray): ByteArray {
        val framed = ByteArray(bucket(payload.size))
        ByteBuffer.wrap(framed).put(VERSION).putInt(payload.size).put(payload)
        return framed
    }

    fun decode(framed: ByteArray): ByteArray {
        require(framed.size >= HEADER && framed[0] == VERSION) { "unsupported padding version" }
        val length = ByteBuffer.wrap(framed, 1, 4).int
        require(length >= 0 && length <= framed.size - HEADER && bucket(length) == framed.size) { "invalid padding length" }
        for (i in HEADER + length until framed.size) require(framed[i] == 0.toByte()) { "non-zero padding" }
        return framed.copyOfRange(HEADER, HEADER + length)
    }

    private fun bucket(length: Int): Int = ((length + HEADER + BUCKET - 1) / BUCKET) * BUCKET
}
