package app.pocketcalc.data

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import app.pocketcalc.disguise.Disguise
import app.pocketcalc.pet.BrainDownload
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Takes everything out of this app, for the panic code and for "Erase everything" in Settings: afterwards it is the
 * disguise it was, with nothing behind it, and [app.pocketcalc.disguise.SecretCode.START] starts a new setup.
 *
 * The keys go first. The database and everything else is encrypted with them, so from that moment nothing here can be
 * read again, even if the phone is switched off halfway; what is left is deleted when the app next opens.
 *
 * It tells nobody: the partner's phone keeps its own copy, gets no message, and stops hearing from this one. The last
 * place shared runs out there by itself.
 */
object Erase {
    // Neutral names, as everywhere.
    private const val MARK = "e.bin"
    private const val PREFS = "settings"
    private const val COVER_NOTES = "notes"

    // Not the screen's: closing the app doesn't stop it halfway.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    /** The app ended before an erase was done. */
    fun unfinished(context: Context): Boolean = mark(context).exists()

    /** Returns when it is all gone. */
    suspend fun everything(context: Context) {
        val app = context.applicationContext
        _running.value = true
        scope.async {
            try {
                wipe(app)
            } finally {
                _running.value = false
            }
        }.await()
    }

    /** One step failing never keeps the next from running. */
    private fun wipe(app: Context) {
        runCatching { mark(app).createNewFile() }
        runCatching { dropKeys() }
        runCatching { Files.deleteIfExists(File(app.noBackupFilesDir, Session.VAULT_FILE).toPath()) }
        runCatching { app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit() }
        // Ends calls, location sharing, delivery and Tor, and forgets the key in memory.
        runCatching { Session.lockFully(app) }
        runCatching { BrainDownload.cancel(app) }
        runCatching { app.getSystemService(NotificationManager::class.java).cancelAll() }
        val disguise = runCatching { Disguise.current(app) }.getOrDefault(Disguise.CALCULATOR)
        val keep = buildSet {
            add(mark(app))
            add(File(app.dataDir, "lib"))
            add(File(app.dataDir, "shared_prefs/$PREFS.xml"))
            // What anyone sees on the cover stays, or an emptied notes app would give the game away.
            if (disguise == Disguise.NOTES) add(File(app.dataDir, "shared_prefs/$COVER_NOTES.xml"))
            // The page of the solar system on the screen; nothing private is ever in it.
            if (disguise == Disguise.SATELLA) add(File(app.dataDir, "app_webview"))
        }
        if (disguise != Disguise.NOTES) runCatching { app.getSharedPreferences(COVER_NOTES, Context.MODE_PRIVATE).edit().clear().commit() }
        var gone = empty(app.dataDir, keep)
        for (dir in app.getExternalFilesDirs(null).toList() + app.externalCacheDirs.toList()) if (dir != null) gone = empty(dir) && gone
        // Last, and one by one: Android refuses while a service that shows one is still ending.
        runCatching {
            app.getSystemService(NotificationManager::class.java).run { for (channel in notificationChannels) runCatching { deleteNotificationChannel(channel.id) } }
        }
        // Camera, microphone, location and the rest: a calculator without them, once the app has closed.
        if (Build.VERSION.SDK_INT >= 33) runCatching {
            val asked = app.packageManager.getPackageInfo(app.packageName, android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
            val given = asked.filter { app.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED && dangerous(app, it) }
            if (given.isNotEmpty()) app.revokeSelfPermissionsOnKill(given)
        }
        runCatching { Session.isRetired(app) }
        // Something still there: tried again when the app next opens.
        if (gone) runCatching { mark(app).delete() }
    }

    private fun dangerous(app: Context, permission: String): Boolean = runCatching {
        app.packageManager.getPermissionInfo(permission, 0).let { if (Build.VERSION.SDK_INT >= 28) it.protection else it.protectionLevel and 0xF } ==
            android.content.pm.PermissionInfo.PROTECTION_DANGEROUS
    }.getOrDefault(false)

    /** Every key this app has in the phone's security chip. Without them the vault opens for nobody, whatever they know. */
    private fun dropKeys() {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        for (alias in keys.aliases().toList()) runCatching { keys.deleteEntry(alias) }
    }

    private fun mark(context: Context) = File(context.noBackupFilesDir, MARK)

    /**
     * Deletes what is in [dir] except [keep], leaving the folders at the top, which Android expects. Never follows a link
     * out of it. False if something wouldn't go.
     */
    internal fun empty(dir: File, keep: Set<File> = emptySet(), top: Boolean = true): Boolean {
        var gone = true
        for (file in dir.listFiles().orEmpty()) {
            if (file in keep) continue
            if (file.isDirectory && !Files.isSymbolicLink(file.toPath())) {
                gone = empty(file, keep, top = false) && gone
                if (!top && keep.none { it.startsWith(file) }) gone = runCatching { Files.deleteIfExists(file.toPath()) }.isSuccess && gone
            } else {
                gone = runCatching { Files.deleteIfExists(file.toPath()) }.isSuccess && gone
            }
        }
        return gone
    }
}
