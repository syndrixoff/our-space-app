package app.pocketcalc.data

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Replaces [file] with [bytes] in one step: written beside it, then moved over it atomically,
 * so a crash or full disk never leaves a half-written vault or clip behind.
 */
fun writeAtomically(file: File, bytes: ByteArray) {
    val staging = File(file.parentFile, "${file.name}.tmp")
    try {
        staging.writeBytes(bytes)
        Files.move(staging.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally {
        staging.delete()
    }
}
