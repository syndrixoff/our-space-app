package app.pocketcalc.activation

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The code this download carries. The website puts it into the APK Signing Block (the part of the file between the
 * zip's entries and its directory) as one more entry; the signature doesn't cover unknown entries, so the APK stays
 * exactly as valid as it was. See src/lib/apps/stamp.ts in the website.
 */
object ApkCode {
    private const val ENTRY = 0x53594e31
    private const val END_RECORD = 0x06054b50
    private const val END_SIZE = 22
    private const val MAX_BLOCK = 1 shl 20
    private val MAGIC = "APK Sig Block 42".encodeToByteArray()
    private val CODE = Regex("[0-9a-f]{32}")

    /** The code in [apk], or null if it carries none (built from source, or changed on the way). */
    fun read(apk: File): String? = runCatching {
        RandomAccessFile(apk, "r").use { file ->
            fun bytes(at: Long, size: Int): ByteBuffer {
                val out = ByteArray(size)
                file.seek(at)
                file.readFully(out)
                return ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
            }
            val end = bytes(file.length() - END_SIZE, END_SIZE)
            if (end.getInt(0) != END_RECORD) return null
            val directory = end.getInt(16).toLong() and 0xFFFFFFFFL
            val footer = bytes(directory - 24, 24)
            val size = footer.getLong(0)
            if (!footer.array().copyOfRange(8, 24).contentEquals(MAGIC) || size !in 24L..MAX_BLOCK) return null
            val block = bytes(directory - size, (size - 24).toInt())
            while (block.remaining() >= 12) {
                val length = block.getLong()
                if (length < 4 || length > block.remaining()) return null
                val id = block.getInt()
                val value = ByteArray((length - 4).toInt()).also { block.get(it) }
                if (id == ENTRY) return value.decodeToString().takeIf(CODE::matches)
            }
            null
        }
    }.getOrNull()
}
