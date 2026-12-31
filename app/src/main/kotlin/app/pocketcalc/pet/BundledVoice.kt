package app.pocketcalc.pet

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest

/** Optional setup APK voice. Keep both the original download and any partially downloaded update intact. */
internal object BundledVoice {
    const val NAME = "mochi-v23.gguf"
    private const val BUFFER_BYTES = 1024 * 1024
    private val pin = Regex("[0-9a-f]{64}")

    @Synchronized
    fun prepare(dir: File, sha: String, open: () -> InputStream?): File? {
        if (!pin.matches(sha)) return null
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val file = File(dir, NAME)
        val stamp = File(dir, "$NAME.ok")
        val part = File(dir, "$NAME.part")
        fun mark() = "$sha:${file.length()}:${file.lastModified()}"
        return try {
            if (file.isFile && stamp.isFile && stamp.length() < 128 && stamp.readText() == mark()) return file
            if (!file.isFile || file.inputStream().use { digest(it) } != sha) {
                // Reclaim space from an interrupted setup before checking available storage.
                if (part.exists() && !part.delete()) return null
                val sum = (open() ?: return null).use { input ->
                    part.outputStream().use { output -> digest(input, output) }
                }
                if (sum != sha) return null
                stamp.delete()
                Files.move(part.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            }
            stamp.writeText(mark())
            file
        } catch (_: java.io.IOException) {
            null
        } finally {
            part.delete()
        }
    }

    private fun digest(input: InputStream, copy: OutputStream? = null): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            hash.update(buffer, 0, count)
            copy?.write(buffer, 0, count)
        }
        return hash.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
