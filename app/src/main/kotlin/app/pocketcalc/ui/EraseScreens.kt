package app.pocketcalc.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import app.pocketcalc.data.Backup
import app.pocketcalc.data.Session
import app.pocketcalc.disguise.SecretCode
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.FormMessage
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.SecurePage
import app.pocketcalc.ui.theme.Warn
import app.pocketcalc.ui.theme.shake
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_WRONG = 5

/** What an erase can't do, said before it is set up or used. */
private const val LIMITS = "Your partner's phone keeps its own copy of everything, and isn't told. Backups you saved elsewhere stay too."

/** Why [next] can't be the panic code, or null. [isSecret] says whether it is the code that opens the space. */
internal fun panicProblem(next: String, confirm: String, isSecret: Boolean): String? = when {
    next.isNotEmpty() && !SecretCode.isValid(next) -> "Use ${SecretCode.MIN_LENGTH}–${SecretCode.MAX_LENGTH} digits."
    next == SecretCode.START -> "That one is in every guide to this app. Choose another."
    isSecret -> "That's your secret code. Choose another."
    confirm.isNotEmpty() && confirm != next -> "The panic codes don't match."
    else -> null
}

/** Sets, changes or removes the panic code: typed at the cover instead of the secret code, it erases the app. */
@Composable
fun PanicCodeScreen(secretCode: SecretCode, panicCode: SecretCode, onDone: () -> Unit, onTooManyTries: () -> Unit, onBack: () -> Unit) {
    // Plain remember, never saveable: codes must not reach saved instance state.
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var wrong by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val had = remember { panicCode.isSet }
    val problem = panicProblem(next, confirm, isSecret = next.isNotEmpty() && next == current)

    /** Does [change] if the secret code is right; it returns what's wrong, if anything. */
    fun with(change: () -> String?) {
        working = true
        scope.launch {
            val (right, no) = withContext(Dispatchers.Default) { if (secretCode.matches(current)) true to change() else false to null }
            working = false
            when {
                !right -> {
                    wrong++
                    current = ""
                    if (wrong >= MAX_WRONG) onTooManyTries() else message = "That's not your secret code (${MAX_WRONG - wrong} tries left)."
                }
                no != null -> message = no
                else -> onDone()
            }
        }
    }

    SecurePage(
        "Panic code",
        "Type it at the disguise instead of your secret code, and everything in this app is erased at once.",
        icon = AppIcons.Trash, onBack = onBack,
    ) {
        Warn("It doesn't ask first, and it can't be undone. $LIMITS")
        LastBackup()
        Field(Modifier.shake(wrong), error = message != null) {
            PrivateTextField(value = current, onValueChange = { current = it }, hint = "Secret code", numericSecret = true, modifier = Modifier.fillMaxWidth())
        }
        Field(
            error = problem != null && next.isNotEmpty(),
            info = "a good panic code" to "Something you can type under stress, but not close to your secret code: a slip of the finger would erase everything.",
        ) {
            PrivateTextField(value = next, onValueChange = { next = it }, hint = "Panic code", numericSecret = true, modifier = Modifier.fillMaxWidth())
        }
        Field(error = confirm.isNotEmpty() && confirm != next) {
            PrivateTextField(value = confirm, onValueChange = { confirm = it }, hint = "Repeat panic code", numericSecret = true, modifier = Modifier.fillMaxWidth())
        }
        FormMessage(problem ?: message)
        PrimaryButton(
            if (had) "Change" else "Set code", Modifier.fillMaxWidth(),
            enabled = !working && problem == null && current.isNotEmpty() && SecretCode.canChoose(next) && confirm == next,
        ) {
            with {
                if (tooClose(current, next)) "Too close to your secret code: one slip would erase everything."
                else {
                    panicCode.set(next)
                    null
                }
            }
        }
        if (had) SecondaryButton("Remove", Modifier.fillMaxWidth(), enabled = !working && current.isNotEmpty()) {
            with {
                panicCode.clear()
                null
            }
        }
    }
}

/** One wrong, missing, extra or swapped digit apart. */
internal fun tooClose(a: String, b: String): Boolean {
    if (a == b) return true
    val (short, long) = if (a.length <= b.length) a to b else b to a
    if (long.length - short.length > 1) return false
    if (long.length != short.length) return long.indices.any { long.removeRange(it, it + 1) == short }
    val off = a.indices.filter { a[it] != b[it] }
    return off.size == 1 || off.size == 2 && off[1] == off[0] + 1 && a[off[0]] == b[off[1]] && a[off[1]] == b[off[0]]
}

/** The same erase, from Settings, for someone leaving: the passphrase, then everything is gone. */
@Composable
fun EraseScreen(onErase: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val gate = LocalAppGate.current
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var wrong by remember { mutableIntStateOf(0) }
    var working by remember { mutableStateOf(false) }
    SecurePage(
        "Erase everything",
        "Messages, photos, calls, letters, the pairing and Mochi's memory go from this phone, and location sharing stops. Only the disguise stays.",
        icon = AppIcons.Trash, onBack = onBack,
    ) {
        Warn("It can't be undone. $LIMITS")
        LastBackup()
        Field(Modifier.shake(wrong), error = wrong > 0 && passphrase.isEmpty()) {
            PrivateTextField(value = passphrase, onValueChange = { passphrase = it }, hint = "Passphrase", textSecret = true, modifier = Modifier.fillMaxWidth())
        }
        FormMessage(if (wrong > 0 && passphrase.isEmpty()) "That's not your passphrase." else null)
        PrimaryButton(if (working) "Checking…" else "Erase", Modifier.fillMaxWidth(), enabled = !working && passphrase.isNotEmpty()) {
            working = true
            scope.launch {
                val right = withContext(Dispatchers.Default) { runCatching { Session.checkPassphrase(context, passphrase) }.getOrDefault(false) }
                gate?.passphraseTried?.invoke(right)
                if (right) onErase() else {
                    working = false
                    passphrase = ""
                    wrong++
                }
            }
        }
        SecondaryButton("Cancel", Modifier.fillMaxWidth(), enabled = !working, onClick = onBack)
    }
}

/** When this phone last saved a backup, so nobody erases the only copy without knowing. */
@Composable
private fun LastBackup() {
    val context = LocalContext.current
    var last by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        last = withContext(Dispatchers.IO) {
            val at = runCatching { Session.store(context).meta(Backup.LAST)?.toLong() }.getOrNull()
            if (at == null) "No backup made on this phone yet."
            else "Last backup: ${Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}."
        }
    }
    Text(last ?: "Looking for your last backup…", color = Palette.TextDim, fontSize = 14.sp)
}
