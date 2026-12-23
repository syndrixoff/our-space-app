package app.pocketcalc.ui

import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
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
import app.pocketcalc.data.Session
import app.pocketcalc.data.Vault
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.FormMessage
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.SecurePage
import app.pocketcalc.ui.theme.shake
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** While the vault is busy deriving its key (a second or two of Argon2), a spinner and a word on what's happening. */
@Composable
private fun Working(text: String) {
    CircularProgressIndicator(color = Palette.Rose, strokeWidth = 3.dp, modifier = Modifier.size(36.dp))
    Text(text, color = Palette.TextDim, fontSize = 14.sp)
}

/**
 * Creates the vault. [migrating] is true on phones that already had the app before passphrases existed;
 * their messages are kept and re-protected under the new passphrase.
 */
@Composable
fun CreatePassphraseScreen(migrating: Boolean, onCreated: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Plain remember, never saveable: passphrases must not reach saved instance state.
    var passphrase by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val problem = when {
        passphrase.isNotEmpty() -> Vault.problem(passphrase) ?: if (confirm.isNotEmpty() && confirm != passphrase) "The passphrases don't match." else null
        else -> null
    }

    SecurePage(
        if (migrating) "Add a passphrase" else "Choose a passphrase",
        if (migrating) "Your messages will also need it after your phone restarts. Nothing is lost." else
            "It encrypts everything here. You type it only after a restart or a full lock; the rest of the time your code is enough.",
    ) {
        Field(error = problem != null) {
            PrivateTextField(value = passphrase, onValueChange = { passphrase = it }, hint = "Passphrase", textSecret = true, modifier = Modifier.fillMaxWidth())
        }
        Field(error = confirm.isNotEmpty() && confirm != passphrase) {
            PrivateTextField(value = confirm, onValueChange = { confirm = it }, hint = "Repeat passphrase", textSecret = true, modifier = Modifier.fillMaxWidth())
        }
        FormMessage(problem ?: failure)
        Text(
            "If you forget it, no one can recover your messages. A short sentence in Tamil or English is easier to remember than a word.",
            color = Palette.TextFaint,
            fontSize = 13.sp,
        )
        if (working) {
            Working("Securing your vault…")
        } else {
            PrimaryButton(
                if (migrating) "Protect my messages" else "Create vault",
                Modifier.fillMaxWidth(),
                enabled = passphrase.isNotEmpty() && problem == null && confirm == passphrase,
            ) {
                working = true
                scope.launch {
                    val created = withContext(Dispatchers.Default) { runCatching { Session.create(context, passphrase) }.isSuccess }
                    working = false
                    if (created) onCreated() else failure = "Couldn't create the vault. Try again."
                }
            }
        }
    }
}

/** Asked once after a restart or Full Lock, between the calculator and the welcome video. */
@Composable
fun UnlockScreen(onUnlocked: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var wrongTries by remember { mutableIntStateOf(0) }

    SecurePage("Welcome back", "Your passphrase opens your messages after a restart or a full lock.") {
        Field(Modifier.shake(wrongTries), error = message != null) {
            PrivateTextField(value = passphrase, onValueChange = { passphrase = it }, hint = "Passphrase", textSecret = true, modifier = Modifier.fillMaxWidth())
        }
        FormMessage(message)
        if (working) {
            Working("Unlocking…")
        } else {
            PrimaryButton("Unlock", Modifier.fillMaxWidth(), enabled = passphrase.isNotEmpty()) {
                val wait = Throttle.secondsLeft(context)
                if (wait > 0) {
                    message = "Too many wrong tries. Wait ${seconds(wait)}."
                    wrongTries++
                } else scope.launch {
                    working = true
                    val result = withContext(Dispatchers.Default) { runCatching { Session.unlock(context, passphrase) } }
                    working = false
                    when {
                        result.getOrNull() == true -> {
                            Throttle.reset(context)
                            onUnlocked()
                        }
                        result.isFailure -> message = "This phone can't open the vault."
                        else -> {
                            passphrase = ""
                            wrongTries++
                            val delay = Throttle.recordFailure(context)
                            message = if (delay > 0) "Wrong passphrase. Wait ${seconds(delay)} before trying again." else "Wrong passphrase."
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ChangePassphraseScreen(onChanged: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var wrongTries by remember { mutableIntStateOf(0) }
    val problem = when {
        next.isNotEmpty() -> Vault.problem(next) ?: if (confirm.isNotEmpty() && confirm != next) "The new passphrases don't match." else null
        else -> null
    }

    SecurePage("Change passphrase", "Your messages stay as they are; only the passphrase that unlocks them changes.", onBack = onBack) {
        Field(Modifier.shake(wrongTries), error = message != null) {
            PrivateTextField(value = current, onValueChange = { current = it }, hint = "Current passphrase", textSecret = true, modifier = Modifier.fillMaxWidth())
        }
        Field(error = problem != null) {
            PrivateTextField(value = next, onValueChange = { next = it }, hint = "New passphrase", textSecret = true, modifier = Modifier.fillMaxWidth())
        }
        Field(error = confirm.isNotEmpty() && confirm != next) {
            PrivateTextField(value = confirm, onValueChange = { confirm = it }, hint = "Repeat new passphrase", textSecret = true, modifier = Modifier.fillMaxWidth())
        }
        FormMessage(problem ?: message)
        if (working) {
            Working("Re-protecting your vault…")
        } else {
            PrimaryButton("Change passphrase", Modifier.fillMaxWidth(), enabled = current.isNotEmpty() && next.isNotEmpty() && problem == null && confirm == next) {
                val wait = Throttle.secondsLeft(context)
                if (wait > 0) {
                    message = "Too many wrong tries. Wait ${seconds(wait)}."
                    wrongTries++
                } else scope.launch {
                    working = true
                    val changed = withContext(Dispatchers.Default) { runCatching { Session.changePassphrase(context, current, next) }.getOrDefault(false) }
                    working = false
                    if (changed) {
                        Throttle.reset(context)
                        onChanged()
                    } else {
                        current = ""
                        wrongTries++
                        val delay = Throttle.recordFailure(context)
                        message = if (delay > 0) "Current passphrase is wrong. Wait ${seconds(delay)}." else "Current passphrase is wrong."
                    }
                }
            }
        }
    }
}

private fun seconds(count: Long) = if (count == 1L) "1 second" else "$count seconds"

/**
 * Slows guessing on the phone itself: after 3 wrong passphrases each try waits twice as long as the
 * last, up to 5 minutes. Persisted, so restarting the app doesn't reset it.
 */
private object Throttle {
    private const val PREFS = "settings"
    private const val FAILURES = "pf"
    private const val UNTIL = "pu"

    fun secondsLeft(context: Context): Long {
        val until = prefs(context).getLong(UNTIL, 0)
        return ((until - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
    }

    /** Records a wrong try; returns how many seconds to wait now. */
    fun recordFailure(context: Context): Long {
        val failures = prefs(context).getInt(FAILURES, 0) + 1
        val delay = if (failures < 3) 0L else min(300L, 1L shl min(failures - 3, 9))
        prefs(context).edit().putInt(FAILURES, failures).putLong(UNTIL, System.currentTimeMillis() + delay * 1000).apply()
        return delay
    }

    fun reset(context: Context) {
        prefs(context).edit().remove(FAILURES).remove(UNTIL).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
