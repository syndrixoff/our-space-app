package app.pocketcalc.ui

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.pocketcalc.data.Backup
import app.pocketcalc.data.Session
import app.pocketcalc.disguise.SecretCode
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.FormMessage
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.Hand
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.shake
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Making and restoring backups (Backup), for the settings screen: [backUp] and [restore] start them, [note] says how
 * the last one went. A backup asks for your passphrase and code first, then where to keep it (Android's own "Save as",
 * so Google Drive, a USB stick or any folder); a restore asks which file, then the passphrase and code it was made with.
 */
internal class Backups(val backUp: () -> Unit, val restore: () -> Unit, val note: String?, val busy: Boolean)

@Composable
internal fun rememberBackups(onRestored: () -> Unit): Backups {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gate = LocalAppGate.current
    var asking by remember { mutableStateOf<Asking?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // Plain remember, never saveable: the passphrase and code wait here only while "Save as" is open.
    var secrets by remember { mutableStateOf<Pair<String, String>?>(null) }
    var chosen by remember { mutableStateOf<Uri?>(null) }

    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        gate?.afterPicker()
        val (passphrase, code) = secrets ?: return@rememberLauncherForActivityResult
        secrets = null
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        note = "Making the backup…"
        scope.launch {
            val made = withContext(Dispatchers.IO) {
                runCatching {
                    val written = MessageDigest.getInstance("SHA-256")
                    DigestOutputStream(context.contentResolver.openOutputStream(uri, "wt") ?: error("no stream"), written).use { out ->
                        Backup.write(Session.store(context), out, context.noBackupFilesDir, passphrase, code)
                    }
                    // Read it back: a full disk or a flaky USB stick shows now, not the day it's needed. (Some cloud
                    // folders can't be read back at once; then there's nothing to compare.)
                    val kept = runCatching {
                        val digest = MessageDigest.getInstance("SHA-256")
                        DigestInputStream(context.contentResolver.openInputStream(uri) ?: error("no stream"), digest).use { input ->
                            val buffer = ByteArray(1 shl 16)
                            while (input.read(buffer) >= 0) Unit
                        }
                        digest.digest()
                    }.getOrNull()
                    check(kept == null || kept.contentEquals(written.digest())) { "the copy differs" }
                    runCatching { Session.store(context).setMeta(Backup.LAST, System.currentTimeMillis().toString()) }
                }.onFailure { runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) } }.isSuccess
            }
            busy = false
            note = if (made) "Backup saved. It opens only in this app, with your passphrase and code." else "Couldn't make the backup."
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        gate?.afterPicker()
        if (uri != null) {
            chosen = uri
            asking = Asking.RESTORE
        }
    }

    when (asking) {
        Asking.BACK_UP -> AskSecrets(
            title = "Back up",
            text = "Your messages, photos, voice notes and your pet's memory, in one file only this app can open, with your " +
                "passphrase and code. Forget them and no one can ever open it.",
            button = "Choose where to keep it",
            onDismiss = { asking = null },
        ) { passphrase, code, wrong ->
            val right = withContext(Dispatchers.IO) { Session.checkPassphrase(context, passphrase) }
            when {
                !right -> wrong("That's not your passphrase.")
                gate == null || !gate.checkCode(code) -> wrong("That's not the code.")
                else -> {
                    asking = null
                    secrets = passphrase to code
                    gate.beforePicker()
                    runCatching { saveAs.launch("calc-" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()) + ".bin") }.onFailure {
                        gate.afterPicker()
                        secrets = null
                    }
                }
            }
        }
        Asking.RESTORE -> AskSecrets(
            title = "Restore",
            text = "The passphrase and code you had when you made this backup. What's here stays; the backup's history is added to it.",
            button = "Restore",
            onDismiss = {
                asking = null
                chosen = null
            },
        ) { passphrase, code, wrong ->
            val uri = chosen ?: return@AskSecrets
            val restored = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { Backup.restore(Session.store(context), it, context.noBackupFilesDir, passphrase, code) }
                }.getOrNull()
            }
            if (restored == null) {
                wrong("That passphrase and code don't open this file.")
            } else {
                asking = null
                chosen = null
                // The pet reads her memory again from the vault.
                Session.dropPet()
                note = "Restored ${restored.messages} messages and ${restored.media} photos and voice notes."
                onRestored()
            }
        }
        null -> Unit
    }

    return Backups(
        backUp = {
            note = null
            asking = Asking.BACK_UP
        },
        restore = {
            note = null
            gate?.beforePicker()
            runCatching { open.launch(arrayOf("*/*")) }.onFailure { gate?.afterPicker() }
        },
        note = note,
        busy = busy,
    )
}

private enum class Asking { BACK_UP, RESTORE }

/** Asks for a passphrase and a code. [onSubmit] runs on the main thread and calls `wrong` with a message to try again. */
@Composable
private fun AskSecrets(
    title: String,
    text: String,
    button: String,
    onDismiss: () -> Unit,
    onSubmit: suspend (passphrase: String, code: String, wrong: (String) -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    // Plain remember, never saveable: secrets must not reach saved instance state.
    var passphrase by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var wrongs by remember { mutableIntStateOf(0) }
    var working by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = { if (!working) onDismiss() }) {
        GlassCard(Modifier.fillMaxWidth(), padding = 22.dp) {
            Text(title, color = Palette.Text, fontSize = 30.sp, fontFamily = Hand)
            Text(text, color = Palette.TextDim, fontSize = 15.sp)
            Field(Modifier.shake(wrongs), error = message != null) {
                PrivateTextField(value = passphrase, onValueChange = { passphrase = it }, hint = "Passphrase", textSecret = true, modifier = Modifier.fillMaxWidth())
            }
            Field(error = message != null) {
                PrivateTextField(value = code, onValueChange = { code = it }, hint = "Secret code", numericSecret = true, modifier = Modifier.fillMaxWidth())
            }
            FormMessage(if (working) null else message)
            PrimaryButton(
                if (working) "Checking…" else button, Modifier.fillMaxWidth(),
                enabled = !working && passphrase.isNotEmpty() && SecretCode.isValid(code),
            ) {
                working = true
                message = null
                scope.launch {
                    onSubmit(passphrase, code) { why ->
                        message = why
                        wrongs++
                    }
                    working = false
                }
            }
            SecondaryButton("Cancel", Modifier.fillMaxWidth(), enabled = !working, onClick = onDismiss)
        }
    }
}
