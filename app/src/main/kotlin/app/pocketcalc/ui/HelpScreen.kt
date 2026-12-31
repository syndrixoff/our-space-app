package app.pocketcalc.ui

import app.pocketcalc.ui.theme.fadingScroll
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.data.Finger
import app.pocketcalc.disguise.Disguise
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.GlowBackground
import app.pocketcalc.ui.theme.PageColumn
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.ScreenTitle
import app.pocketcalc.ui.theme.SectionLabel
import app.pocketcalc.ui.theme.press

/** One question and its answer. */
internal class HelpAnswer(val question: String, val text: String)

/** The help, by section. It is all in the app: opening a web page would leave a trace outside Tor. */
internal fun help(disguise: Disguise, finger: Boolean): List<Pair<String, List<HelpAnswer>>> {
    val (back, pass) = lessons(disguise, finger)
    return listOf(
        "Getting in" to listOf(
            HelpAnswer("How do I get back in?", back.text.removePrefix("From now on this") .let { "This$it" } + " " + back.more),
            HelpAnswer("When do I need my passphrase?", pass.text + " " + pass.more),
            HelpAnswer("I forgot my secret code", "It can't be shown or reset. A backup brings your messages back on a new install, if you made one and know both the code and the passphrase it was made with. Without them no one can open it, so keep both somewhere safe."),
            HelpAnswer("What does the panic code do?", "Typed at the disguise instead of your secret code, it erases everything in this app at once: messages, photos, the pairing, Mochi and the keys. Only the disguise stays. Set it in Settings. It can't be undone, makes no backup, and doesn't reach your partner's phone."),
            HelpAnswer("How do I leave for good?", "Settings, Erase everything. It unpairs, stops location sharing and empties this app. Your partner isn't told, but their phone keeps what was already sent, and nothing can delete that from here."),
            HelpAnswer("Can someone tell this app is hidden?", "Not from the icon, the name, the first screen or the alerts. Someone who searches the phone thoroughly still could, for example by its size or battery use."),
        ),
        "Messages" to listOf(
            HelpAnswer("How do we pair?", "Both open Pair. One scans the other's code, or pastes it if you're apart, and the other accepts. Then compare the safety number: it must be the same on both phones."),
            HelpAnswer("Why are messages late?", "They go straight from phone to phone through Tor, with no server in between, so both phones must be on and online. If yours stops the app in the background, allow it under Settings, Messages & alerts."),
            HelpAnswer("What do the alerts say?", "A line that fits the disguise, such as \"${app.pocketcalc.disguise.Hints.lines(disguise, app.pocketcalc.disguise.DayPart.MORNING).first()}\". It means a message arrived. A call rings with a more pressing line, and also never says it's a call. Neither shows who it is."),
            HelpAnswer("Do messages arrive after a restart?", "Only after you open the app and unlock it. Until then your partner's phone keeps them and tries again."),
        ),
        "Calls" to listOf(
            HelpAnswer("Do calls go through Tor?", "Normally not. Calls go straight between your phones, which is clear and quick but shows your internet address to your partner's phone. Turn off Direct calls in Settings to use Tor. If only one of you uses Tor, the call stays on Tor unless that person agrees to go direct."),
            HelpAnswer("How do I make a video call?", "Start a call, then tap Video. Each of you turns on only your own. If you leave the app, your camera goes off."),
            HelpAnswer("Why does a call sound delayed?", "It is going through Tor, because one of you chose that or because your networks don't let the phones reach each other. The call screen says which way it goes. Tor hides both addresses but adds delay, and video over it is small and may stutter."),
            HelpAnswer("Are calls recorded?", "Only if you both agree during that call. Only the sound is kept, never the video. Either of you can stop it, and deleting it removes it from both phones."),
        ),
        "Mochi" to listOf(
            HelpAnswer("Does what I tell her leave my phone?", "No. She hears, sees and thinks on this phone. Only her downloads use the internet. They come straight from Hugging Face, which then sees your internet address, but nothing you say."),
            HelpAnswer("When does she read our chat?", "Only if you let her in her menu, and then once each time you open the app, while it's on the screen. You can also start it yourself in Settings. She never reads disappearing messages."),
            HelpAnswer("Can I rely on her in an emergency?", "No. She can miss danger or get things wrong. Call your local emergency number, or use SOS to alert your partner."),
        ),
        "Your data" to listOf(
            HelpAnswer("How do I move to a new phone?", "Put both phones side by side. On the new one, set up the app and choose Move here; on the old one open Settings, Move to a new phone, and scan the code. Everything goes across, pairing included, over the Wi-Fi they share or by Bluetooth. The old phone then stops and can be erased."),
            HelpAnswer("What if I lost my old phone?", "Set up the app on a new phone, pair again, then restore your backup in Settings. Recorded calls aren't in backups."),
            HelpAnswer("What happens if I uninstall?", "Everything on this phone is deleted for good. Make a backup first."),
        ),
    )
}

@Composable
fun HelpScreen(disguise: Disguise, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val sections = remember(disguise) { help(disguise, Finger.isOn(context)) }
    var open by remember { mutableStateOf<String?>(null) }
    GlowBackground(calm = true) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            ScreenTitle("Help", onBack)
            PageColumn(
                gap = 16.dp,
                modifier = Modifier.fillMaxSize().fadingScroll().padding(horizontal = 24.dp).padding(bottom = 32.dp),
            ) {
                for ((title, answers) in sections) {
                    SectionLabel(title, icon = icons[title])
                    GlassCard(Modifier.fillMaxWidth(), padding = 6.dp) {
                        for (answer in answers) HelpItem(answer, open == answer.question) { open = if (open == answer.question) null else answer.question }
                    }
                }
            }
        }
    }
}

private val icons = mapOf(
    "Getting in" to AppIcons.Key, "Messages" to AppIcons.ChatLine, "Calls" to AppIcons.PhoneLine, "Mochi" to AppIcons.PawLine, "Your data" to AppIcons.LockLine,
)

@Composable
private fun HelpItem(answer: HelpAnswer, open: Boolean, onTap: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { stateDescription = if (open) "Open" else "Closed" }
            .press(onClick = onTap).padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(answer.question, color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(if (open) "–" else "+", color = Palette.TextFaint, fontSize = 22.sp)
        }
        AnimatedVisibility(
            open,
            enter = expandVertically(tween(240, easing = EaseInOut)) + fadeIn(tween(240, easing = EaseInOut)),
            exit = shrinkVertically(tween(200, easing = EaseInOut)) + fadeOut(tween(160, easing = EaseInOut)),
        ) { Text(answer.text, color = Palette.TextDim, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp)) }
    }
}
