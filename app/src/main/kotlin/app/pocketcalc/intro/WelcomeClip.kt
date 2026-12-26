package app.pocketcalc.intro

import android.content.Context
import app.pocketcalc.crypto.DeviceKey
import app.pocketcalc.data.writeAtomically
import java.io.File

/**
 * Which video the welcome page plays: the user's own, if they picked one, otherwise [DefaultWelcome],
 * generated for this screen.
 *
 * Only the ASCII frames are kept — never the video — and they're sealed with a Keystore key, so the
 * file is unreadable off this phone. It sits in no-backup storage under a neutral name.
 */
object WelcomeClip {
    private const val FILE = "w.bin"
    private const val AAD = "pc-welcome-v3"
    private val key = DeviceKey("settings-blob")

    fun load(context: Context): AsciiClip = custom(context) ?: default(context)

    fun hasCustom(context: Context): Boolean = file(context).exists()

    fun save(context: Context, clip: AsciiClip) {
        writeAtomically(file(context), key.seal(clip.encode(), AAD))
    }

    fun reset(context: Context) {
        file(context).delete()
    }

    private fun default(context: Context): AsciiClip {
        val (width, height) = screenSizePx(context)
        return DefaultWelcome.clip(ClipBuilder.SCREEN_COLS, ClipBuilder.rowsFor(width, height))
    }

    // A file that no longer opens (an older format, or the Keystore key was reset) falls back to the default.
    private fun custom(context: Context): AsciiClip? =
        file(context).takeIf { it.exists() }?.let { runCatching { AsciiClip.parse(key.open(it.readBytes(), AAD)) }.getOrNull() }

    private fun file(context: Context) = File(context.noBackupFilesDir, FILE)
}
