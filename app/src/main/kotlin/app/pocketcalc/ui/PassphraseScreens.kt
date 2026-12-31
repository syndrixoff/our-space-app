package app.pocketcalc.ui

import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.os.SystemClock
import android.provider.Settings
import app.pocketcalc.pet.Anim
import app.pocketcalc.data.Finger
import app.pocketcalc.data.Session
import app.pocketcalc.data.ThrottleStore
import app.pocketcalc.data.UnlockThrottle
import app.pocketcalc.data.Vault
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.Warn
import app.pocketcalc.ui.theme.FormMessage
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.SecurePage
import app.pocketcalc.ui.theme.shake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.LaunchedEffect

/**
 * While the vault is busy deriving its key (a second or two of Argon2), a spinner and a word on what's happening. The
 * phone's security chip has a say too, and other apps can keep it busy for minutes: then that's said, with what helps.
 */
@Composable
private fun Working(text: String) {
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(12_000)
        slow = true
    }
    CircularProgressIndicator(color = Palette.RoseText, strokeWidth = 3.dp, modifier = Modifier.size(36.dp))
    Text(text, color = Palette.TextDim, fontSize = 14.sp)
    if (slow) {
        Text(
            "Your phone's security chip is busy with other apps. It usually clears by itself; if it doesn't in a few minutes, restart the phone. Nothing is lost.",
            color = Palette.ButterLine, fontSize = 14.sp,
        )
    }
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
    val guide = LocalGuide.current
    var repeating by remember { mutableStateOf(false) }
    val problem = if (passphrase.isEmpty()) null else Vault.problem(passphrase)
    val matches = passphrase.isNotEmpty() && confirm == passphrase
    LaunchedEffect(passphrase.isNotEmpty(), repeating, working, matches) { guide?.lookAway(!working && !matches && (passphrase.isNotEmpty() || repeating)) }
    LaunchedEffect(repeating) { guide?.say(if (repeating) "Still not looking!" else "I won't look!") }
    LaunchedEffect(matches) {
        if (matches && repeating) {
            guide?.play(Anim.JUMP)
            guide?.say("They match!")
        }
    }
    LaunchedEffect(working) { if (working) guide?.play(Anim.DANCE) }

    key(repeating) {
        if (!repeating) SecurePage(
            if (migrating) "Add a passphrase" else "Choose a passphrase",
            if (migrating) "Your messages will also need it after your phone restarts. Nothing is lost." else
                "It encrypts everything here. You only need it after a restart or a full lock.",
        ) {
            Field(error = problem != null && passphrase.length >= Vault.MIN_PASSPHRASE, info = "a good passphrase" to "A short sentence is easier to remember than a word, and harder to guess. At least ${Vault.MIN_PASSPHRASE} characters.") {
                PrivateTextField(value = passphrase, onValueChange = { passphrase = it; guide?.heard() }, hint = "Passphrase", textSecret = true, modifier = Modifier.fillMaxWidth())
            }
            val strength = Vault.strength(passphrase)
            Hearts(strength, listOf("Try four words", "Keep going", "Good enough", "Strong", "Very strong")[strength])
            // While it is only too short, the hearts say so already.
            FormMessage(problem?.takeIf { passphrase.length >= Vault.MIN_PASSPHRASE })
            PrimaryButton("Next", Modifier.fillMaxWidth(), enabled = passphrase.isNotEmpty() && problem == null) { repeating = true }
        } else SecurePage(
            "Type it once more", "So a slip of the finger can't lock you out.",
            onBack = { if (!working) { repeating = false; confirm = "" } },
        ) {
            Field(error = confirm.length >= passphrase.length && !matches) {
                PrivateTextField(value = confirm, onValueChange = { confirm = it; guide?.heard() }, hint = "Repeat passphrase", textSecret = true, enabled = !working, modifier = Modifier.fillMaxWidth())
            }
            FormMessage(if (confirm.length >= passphrase.length && !matches) "The passphrases don't match." else failure)
            Warn("If you forget it, no one can recover your messages.")
            if (working) {
                Working("Securing your vault…")
            } else {
                PrimaryButton(if (migrating) "Protect" else "Create vault", Modifier.fillMaxWidth(), enabled = matches && problem == null) {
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
}

/** Asked once after a restart or Full Lock, between the disguise and the private space. */
@Composable
fun UnlockScreen(onUnlocked: () -> Unit) {
    val context = LocalContext.current
    val gate = LocalAppGate.current
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var wrongTries by remember { mutableIntStateOf(0) }
    var finger by remember { mutableStateOf(Finger.ready(context)) }

    fun useFinger() {
        scope.launch {
            when (Finger.unlock(context)) {
                Finger.Result.DONE -> {
                    gate?.passphraseTried?.invoke(true)
                    onUnlocked()
                }
                Finger.Result.CHANGED -> {
                    finger = false
                    message = "The fingerprints or faces on this phone changed. Use your passphrase, then turn this on again in Settings."
                }
                Finger.Result.FAILED -> message = "That didn't work. Use your passphrase."
                Finger.Result.CANCELLED -> Unit
            }
        }
    }
    LaunchedEffect(Unit) { if (finger) useFinger() }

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
                            Finger.resume(context)
                            gate?.passphraseTried?.invoke(true)
                            onUnlocked()
                        }
                        result.isFailure -> message = "This phone can't open the vault."
                        else -> {
                            passphrase = ""
                            wrongTries++
                            gate?.passphraseTried?.invoke(false)
                            val delay = Throttle.recordFailure(context)
                            message = if (delay > 0) "Wrong passphrase. Wait ${seconds(delay)} before trying again." else "Wrong passphrase."
                        }
                    }
                }
            }
            if (finger) SecondaryButton("Fingerprint or face", Modifier.fillMaxWidth(), icon = AppIcons.Finger) { useFinger() }
        }
    }
}

/** Turning on [Finger]. The passphrase first, so someone holding an unlocked phone can't quietly add a way in. */
@Composable
fun FingerScreen(onDone: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var wrongTries by remember { mutableIntStateOf(0) }

    SecurePage(
        "Fingerprint or face",
        "Opens your messages instead of the passphrase.",
        onBack = onBack,
    ) {
        Warn("Anyone who can hold your finger to the phone, even while you sleep, could use it. Every fingerprint saved on this phone works, so check whose they are.")
        Field(
            Modifier.shake(wrongTries), error = message != null,
            info = "when you still need it" to "You still need the passphrase after several wrong codes, for backups, and if the fingerprints on this phone change.",
        ) {
            PrivateTextField(value = passphrase, onValueChange = { passphrase = it }, hint = "Your passphrase", textSecret = true, modifier = Modifier.fillMaxWidth())
        }
        FormMessage(message)
        if (working) {
            Working("Checking…")
        } else {
            PrimaryButton("Turn on", Modifier.fillMaxWidth(), enabled = passphrase.isNotEmpty()) {
                val wait = Throttle.secondsLeft(context)
                if (wait > 0) {
                    message = "Too many wrong tries. Wait ${seconds(wait)}."
                    wrongTries++
                } else scope.launch {
                    working = true
                    val right = withContext(Dispatchers.Default) { runCatching { Session.checkPassphrase(context, passphrase) }.getOrDefault(false) }
                    if (right) {
                        Throttle.reset(context)
                        when (Finger.turnOn(context)) {
                            Finger.Result.DONE -> onDone()
                            Finger.Result.CANCELLED -> message = null
                            else -> message = "This phone couldn't set it up. Nothing changed."
                        }
                    } else {
                        passphrase = ""
                        wrongTries++
                        val delay = Throttle.recordFailure(context)
                        message = if (delay > 0) "Wrong passphrase. Wait ${seconds(delay)}." else "Wrong passphrase."
                    }
                    working = false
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
            PrimaryButton("Change", Modifier.fillMaxWidth(), enabled = current.isNotEmpty() && next.isNotEmpty() && problem == null && confirm == next) {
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

/** The passphrase throttle ([UnlockThrottle]), kept in the app's settings under neutral names. */
private object Throttle {
    private const val PREFS = "settings"

    fun secondsLeft(context: Context): Long = of(context).secondsLeft()

    fun recordFailure(context: Context): Long = of(context).recordFailure()

    fun reset(context: Context) = of(context).reset()

    private fun of(context: Context): UnlockThrottle {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Wrong tries from before the throttle moved off the wall clock carry over; their old deadline doesn't.
        if (prefs.contains("pu")) prefs.edit().remove("pu").commit()
        val store = object : ThrottleStore {
            override var failures: Int
                get() = prefs.getInt("pf", 0)
                set(value) { prefs.edit().putInt("pf", value).commit() }
            override var failedAt: Long
                get() = prefs.getLong("pe", 0L)
                set(value) { prefs.edit().putLong("pe", value).commit() }
            override var failedInBoot: Int
                get() = prefs.getInt("pb", 0)
                set(value) { prefs.edit().putInt("pb", value).commit() }
        }
        return UnlockThrottle(store, SystemClock::elapsedRealtime) {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
        }
    }
}
