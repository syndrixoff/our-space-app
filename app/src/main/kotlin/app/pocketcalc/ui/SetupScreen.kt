package app.pocketcalc.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import app.pocketcalc.ui.theme.SecurePage
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.Info
import app.pocketcalc.ui.theme.Warn
import app.pocketcalc.ui.theme.FormMessage
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.AppIcons
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import app.pocketcalc.data.Finger
import app.pocketcalc.data.MessageStore
import app.pocketcalc.data.Session
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.SecondaryButton
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import app.pocketcalc.mind.Kit
import app.pocketcalc.pet.Anim
import app.pocketcalc.pet.BrainDownload
import app.pocketcalc.pet.BunnyFace
import app.pocketcalc.pet.BrainState
import app.pocketcalc.disguise.Disguise
import app.pocketcalc.disguise.SecretCode

/**
 * Shown once, when [SecretCode.START] is typed on the calculator of a new install:
 * the secret code, then the vault passphrase, a fingerprint in its place if they want one, what the app looks like from
 * outside, Mochi's models if they want them now, and last how to get back in: nothing outside this space will ever say.
 */
@Composable
fun SetupScreen(onFinished: (code: String, disguise: Disguise) -> Unit) {
    val guide = remember { Guide() }
    GuidedSetup(guide) { Steps(guide, onFinished) }
}

/** Where someone is in the setup: Mochi's room, how far along it is, and how she takes it. Runs once for each [step]. */
@Composable
private fun At(guide: Guide, step: String, progress: Float, room: Guide.Room = Guide.Room.STEP, face: BunnyFace = BunnyFace.HAPPY, anim: Anim? = null, says: String? = null) {
    LaunchedEffect(step) {
        guide.room = room
        guide.progress = progress
        guide.lookAway(false)
        guide.feel(face)
        anim?.let(guide::play)
        guide.say(says)
    }
}

@Composable
private fun Steps(guide: Guide, onFinished: (code: String, disguise: Disguise) -> Unit) {
    var begun by remember { mutableStateOf(false) }
    // Plain remember, not rememberSaveable: the code must never be written into saved instance state.
    var chosenCode by remember { mutableStateOf<String?>(null) }
    var vaultReady by remember { mutableStateOf(Session.isUnlocked) }
    var sky by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var askedFinger by remember { mutableStateOf(Finger.isOn(context)) }
    var disguise by remember { mutableStateOf<Disguise?>(null) }
    // Everything from an old phone can come in only while there is nothing here yet.
    var settled by remember { mutableStateOf(MessageStore.exists(context.noBackupFilesDir)) }
    var moved by remember { mutableStateOf(false) }
    var askedModels by remember { mutableStateOf(false) }
    val code = chosenCode
    val chosen = disguise
    if (!begun) {
        At(guide, "hello", 0f, Guide.Room.WELCOME)
        SecurePage("Hi, I'm Mochi.", "I look after a little space for two, hidden inside an ordinary app. Let's make yours.") {
            PrimaryButton("Start", Modifier.fillMaxWidth()) { begun = true }
            Text("No account. No phone number.", color = Palette.TextDim, fontSize = 14.sp)
        }
    } else if (code == null) {
        At(guide, "code", 0.12f, says = "I won't look!")
        CodeStep(onCodeChosen = { chosenCode = it })
    } else if (!vaultReady) {
        At(guide, "passphrase", 0.3f)
        // The app was closed halfway through an earlier setup, after the passphrase: the vault is there already.
        if (remember { Session.vaultExists(context) }) UnlockScreen(onUnlocked = { vaultReady = true })
        else CreatePassphraseScreen(migrating = false, onCreated = { vaultReady = true })
    } else if (!askedFinger && remember { Finger.possible(context) }) {
        At(guide, "finger", 0.45f, face = BunnyFace.LOVING)
        FingerStep(onDone = { askedFinger = true })
    } else if (!settled) {
        At(guide, "move", 0.55f, anim = Anim.LOOK_AROUND)
        MoveStep(onNew = { settled = true }, onMoved = { moved = true; settled = true })
    } else if (chosen != null && !askedModels && remember { Kit.missing(context).isNotEmpty() }) {
        At(guide, "models", 0.8f, face = BunnyFace.EXCITED, anim = Anim.HEART_EYES)
        ModelsStep(onDone = { askedModels = true })
    } else if (chosen != null) {
        At(guide, "tutorial", 0.88f, anim = Anim.BOUNCE)
        Tutorial(chosen, finger = remember { Finger.isOn(context) }, moved, onDone = { onFinished(code, chosen) })
    } else if (sky) {
        At(guide, "sky", 0.72f, Guide.Room.NONE)
        SkySetupScreen(onDone = { disguise = Disguise.SATELLA }, onBack = { sky = false })
    } else {
        At(guide, "disguise", 0.68f, face = BunnyFace.PLAYFUL, anim = Anim.HIDE, says = "Hide and seek!")
        DisguiseStep(onChosen = { if (it == Disguise.SATELLA) sky = true else disguise = it })
    }
}

@Composable
private fun DisguiseStep(onChosen: (Disguise) -> Unit) {
    var picked by remember { mutableStateOf(Disguise.CALCULATOR) }
    SecurePage(
        "Choose a disguise",
        when (picked) {
            Disguise.CALCULATOR -> "A working calculator. Type your code and press = to open your space."
            Disguise.NOTES -> "A working notes app. Save a note titled with your code to open your space."
            Disguise.SATELLA -> "A working solar system. Find the sleeping bunny, tap her and type your code."
        },
        icon = AppIcons.Heart,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            for (option in Disguise.entries) DisguiseTile(option, option == picked, Modifier.weight(1f)) { picked = option }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("You can change it later.", color = Palette.TextDim, fontSize = 14.sp)
            Info("It's under Appearance in Settings. The new icon can take a few seconds to appear.", "the disguise")
        }
        PrimaryButton("Next", Modifier.fillMaxWidth()) { onChosen(picked) }
    }
}

/** Mochi's models, only on phones that can run them. The download goes on by itself; skipped, her screen offers it again. */
@Composable
private fun ModelsStep(onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by BrainDownload.state.collectAsState()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { BrainDownload.refresh(context) } }
    val words = words("Mochi", state)
    SecurePage(words?.title ?: "Give Mochi her brain", words?.text ?: "Looking at what this phone needs…", icon = AppIcons.Download) {
        words?.bar?.let { ScribbleBar(it, Palette.Rose, Palette.Text, seed = 43, Modifier.fillMaxWidth()) }
        val go = words?.go
        if (words == null) SecondaryButton("Skip", Modifier.fillMaxWidth(), onClick = onDone)
        else if (go != null) {
            PrimaryButton(go.first, Modifier.fillMaxWidth()) { scope.launch(Dispatchers.IO) { BrainDownload.start(context, go.second) } }
            SecondaryButton("Skip", Modifier.fillMaxWidth(), onClick = onDone)
        } else PrimaryButton("Next", Modifier.fillMaxWidth(), onClick = onDone)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (state is BrainState.Downloading || state == BrainState.Checking) "It keeps going while you finish." else "You can get it later.", color = Palette.TextDim, fontSize = 14.sp)
            Info("Mochi is the pet in your space. Without this she still plays and says her own lines, and your messages and calls work the same. Her screen shows the download too.", "Mochi's brain")
        }
    }
}

/** Right after the passphrase, which was just typed, so it isn't asked for again. Only on phones that can do it. */
@Composable
private fun FingerStep(onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    SecurePage(
        "Use your fingerprint too?",
        "It can open your messages instead of the passphrase. On phones with a secure face unlock, your face works as well.",
        icon = AppIcons.Finger,
    ) {
        Warn("Every fingerprint saved on this phone will work, and someone could use your finger while you sleep. If that worries you, choose \"Skip\". You can change this later in Settings.")
        FormMessage(message)
        PrimaryButton("Turn on", Modifier.fillMaxWidth(), enabled = !working) {
            working = true
            message = null
            scope.launch {
                when (Finger.turnOn(context)) {
                    Finger.Result.DONE -> onDone()
                    Finger.Result.CANCELLED -> Unit
                    else -> message = "This phone couldn't set it up. You can go on without it."
                }
                working = false
            }
        }
        SecondaryButton("Skip", Modifier.fillMaxWidth()) { if (!working) onDone() }
    }
}

/** One page of the tutorial. */
internal class Lesson(val title: String, val text: String, val more: String, val icon: ImageVector)

/** What to remember before the disguise closes over everything. It never repeats the code itself. */
internal fun lessons(disguise: Disguise, finger: Boolean, moved: Boolean = false): List<Lesson> = listOfNotNull(
    Lesson(
        "Getting back in",
        when (disguise) {
            Disguise.CALCULATOR -> "From now on this app opens as a calculator. Type your secret code and press =."
            Disguise.NOTES -> "From now on this app opens as a notes app. Write a new note with your secret code as its title, and save it."
            Disguise.SATELLA -> "From now on this app opens as a solar system. Go to your bunny's planet, tap her while she sleeps, and type your secret code."
        },
        "Leave the app, and it's the disguise again.",
        AppIcons.Lock,
    ),
    Lesson(
        "Your passphrase",
        if (finger) "After your phone restarts, or after a full lock, the app also asks for your fingerprint. If that doesn't work, type your passphrase."
        else "After your phone restarts, or after a full lock, the app also asks for your passphrase.",
        "You'll need the passphrase after several wrong codes" + (if (finger) ", or when the fingerprints on this phone change" else "") +
            ". Nobody can recover it for you: if you forget it, your messages are gone.",
        AppIcons.Key,
    ),
    Lesson(
        "If you're ever forced",
        "In Settings you can choose a panic code. Type it instead of your secret code, and everything in this app is erased at once, with only the disguise left.",
        "It can't be undone, and your partner's phone keeps its own copy. A backup saved elsewhere is the only way to get things back.",
        AppIcons.Warning,
    ),
    // Someone who moved here is paired already.
    if (moved) null else Lesson(
        "Next: your partner",
        "Your partner sets up the app on their phone too. Then you both open Pair, and one of you scans the other's code.",
        "Calls go straight between your phones, so your partner's phone sees your internet address. You can use Tor instead in Settings, at the top right of every page.",
        AppIcons.Chat,
    ),
)

@Composable
private fun Tutorial(disguise: Disguise, finger: Boolean, moved: Boolean, onDone: () -> Unit) {
    val all = remember { lessons(disguise, finger, moved) }
    var at by remember { mutableIntStateOf(0) }
    val lesson = all[at]
    val guide = LocalGuide.current
    LaunchedEffect(at) {
        guide?.progress = 0.88f + 0.12f * at / all.lastIndex
        if (at > 0) guide?.play(if (at == all.lastIndex) Anim.JUMP else Anim.NUZZLE)
    }
    // A new page each time, so its parts come in again.
    key(at) {
        SecurePage(lesson.title, lesson.text, icon = lesson.icon) {
            GlassCard(Modifier.fillMaxWidth()) { Text(lesson.more, color = Palette.Text, fontSize = 16.sp) }
            PrimaryButton(if (at < all.lastIndex) "Next" else "Finish", Modifier.fillMaxWidth()) { if (at < all.lastIndex) at++ else onDone() }
            if (at > 0) SecondaryButton("Back", Modifier.fillMaxWidth()) { at-- }
            Text("${at + 1} of ${all.size}", color = Palette.TextFaint, fontSize = 13.sp)
        }
    }
}

@Composable
private fun CodeStep(onCodeChosen: (String) -> Unit) {
    val guide = LocalGuide.current
    var code by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var repeating by remember { mutableStateOf(false) }
    val matches = repeating && confirm == code
    val error = when {
        repeating -> if (confirm.length >= code.length && !matches) "The codes don't match." else null
        code == SecretCode.START -> "That one only starts the setup. Choose another."
        code.length >= SecretCode.MIN_LENGTH && !SecretCode.isValid(code) -> "Use ${SecretCode.MIN_LENGTH}–${SecretCode.MAX_LENGTH} digits."
        else -> null
    }
    LaunchedEffect(code.isNotEmpty(), matches) { guide?.lookAway(code.isNotEmpty() && !matches) }
    LaunchedEffect(matches) {
        if (matches) {
            guide?.play(Anim.JUMP)
            guide?.say("They match!")
        }
    }
    key(repeating) {
        if (!repeating) SecurePage(
            "Choose your secret code",
            "It opens your private space from the disguise you pick next. Everyone else just sees an ordinary app.",
            icon = AppIcons.Keypad,
        ) {
            Field(error = error != null, info = "a good code" to "Avoid birthdays and anniversaries: they're the first things someone would try.") {
                PrivateTextField(value = code, onValueChange = { code = it; guide?.heard() }, hint = "${SecretCode.MIN_LENGTH} to ${SecretCode.MAX_LENGTH} digits", numericSecret = true, modifier = Modifier.fillMaxWidth())
            }
            FormMessage(error)
            PrimaryButton("Next", Modifier.fillMaxWidth(), enabled = SecretCode.canChoose(code)) { repeating = true }
        } else SecurePage("Type it once more", "Just to be sure.", onBack = { repeating = false; confirm = "" }, icon = AppIcons.Keypad) {
            Field(error = error != null) {
                PrivateTextField(value = confirm, onValueChange = { confirm = it; guide?.heard() }, hint = "Repeat code", numericSecret = true, modifier = Modifier.fillMaxWidth())
            }
            FormMessage(error)
            PrimaryButton("Set code", Modifier.fillMaxWidth(), enabled = matches) { onCodeChosen(code) }
        }
    }
}
