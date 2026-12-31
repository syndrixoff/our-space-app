package app.pocketcalc.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.pet.BrainState
import app.pocketcalc.mind.Got
import app.pocketcalc.pet.Why
import app.pocketcalc.ui.theme.Hand
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.inkShape
import app.pocketcalc.ui.theme.press
import app.pocketcalc.ui.theme.rememberInk
import kotlinx.coroutines.delay
import java.util.Locale

/** How long "she has her brain" stays before the card goes. */
private const val READY_SHOWN_MS = 6_000L

/**
 * The offer of her AI brain, at the top of the panel on her screen, and then how its download is going: offer,
 * downloading (MB so far, Cancel), checking, ready, or stopped with a plain reason (Try again). Only on phones that
 * can hold the models (mind/Kit). [onGet] carries on with mobile data when true.
 */
@Composable
internal fun BrainCard(
    name: String, state: BrainState, colors: RoomColors, onGet: (overMobileData: Boolean) -> Unit, onCancel: () -> Unit,
    onLater: () -> Unit, modifier: Modifier,
) {
    val words = words(name, state) ?: return
    if (state == BrainState.Ready) LaunchedEffect(Unit) {
        delay(READY_SHOWN_MS)
        onLater()
    }
    val ink = rememberInk()
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .inkShape(colors.button, colors.ink, ink, 20.dp, seed = 41)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(words.title, color = colors.panelText, fontSize = 25.sp, lineHeight = 27.sp, fontFamily = Hand)
        Text(words.text, color = colors.panelText, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
        words.bar?.let { ScribbleBar(it, colors.meter, colors.ink, seed = 42, Modifier.padding(vertical = 2.dp).fillMaxWidth()) }
        if (words.go != null || words.other != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                words.go?.let { (label, mobile) -> SmallInkButton(label, colors) { onGet(mobile) } }
                words.other?.let { other ->
                    val cancels = other == Other.CANCEL
                    Text(
                        if (cancels) "Cancel" else "Skip",
                        color = colors.link, fontSize = 22.sp, fontFamily = Hand,
                        modifier = Modifier.press { if (cancels) onCancel() else onLater() }.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

internal enum class Other { CANCEL, LATER }

/** What the card says: [go] is the button (its label, and whether it means using mobile data). */
internal class Words(val title: String, val text: String, val bar: Float? = null, val go: Pair<String, Boolean>? = null, val other: Other? = null)

internal fun words(name: String, state: BrainState): Words? {
    fun size(bytes: Long) = if (bytes >= 1_000_000_000) String.format(Locale.getDefault(), "%.1f GB", bytes / 1e9) else "${bytes / 1_000_000} MB"
    fun of(got: Got) = "${size(got.have)} of ${size(got.total)}"
    fun bar(got: Got) = got.have.toFloat() / got.total
    // A model half here goes with Cancel (which deletes it); otherwise, Skip.
    fun other(got: Got) = if (got.part > 0) Other.CANCEL else Other.LATER
    val title = "Give $name her brain"
    return when (state) {
        BrainState.Hidden -> null
        is BrainState.Offer -> when {
            state.got.have > 0 && state.mobileData -> Words(
                "$name's brain is paused", "${of(state.got)} here. You're on mobile data: the rest uses ${size(state.got.total - state.got.have)} of it.",
                bar(state.got), "Use data" to true, other(state.got),
            )
            state.got.have > 0 -> Words("$name's brain is paused", "${of(state.got)} here.", bar(state.got), "Continue" to false, other(state.got))
            state.mobileData -> Words(title, "You're on mobile data: this uses ${size(state.got.total)} of it. Best on Wi-Fi.", null, "Use data" to true, Other.LATER)
            else -> Words(
                title, "All her models in one go: ${size(state.got.total)}, so she can talk, listen, see and remember. Best on Wi-Fi. They come straight from Hugging Face, which sees your internet address but nothing of yours.",
                null, "Download" to false, Other.LATER,
            )
        }
        is BrainState.Downloading -> Words(
            "Getting $name's brain",
            when {
                !state.connecting -> "${of(state.got)}, now for ${state.forWhat}. You can leave this screen: it keeps going."
                state.got.have > 0 -> "Connecting… ${of(state.got)} here."
                else -> "Connecting…"
            },
            bar(state.got), null, Other.CANCEL,
        )
        BrainState.Checking -> Words("Almost there", "Checking it arrived whole…", 1f)
        BrainState.Ready -> Words("$name has her brain!", "She thinks for herself now. Say hi.")
        is BrainState.Failed -> when (state.why) {
            Why.NO_SPACE -> Words(
                "Not enough space", "She needs ${size(state.needed)} free, and this phone has ${size(state.free)}. Free some up, then try again.",
                null, "Try again" to false, other(state.got),
            )
            Why.NO_CONNECTION -> Words(
                "No connection", "Not even after several tries. Check the connection, then try again." + if (state.got.part > 0) " What came is kept." else "",
                null, "Try again" to false, other(state.got),
            )
            Why.UNAVAILABLE -> Words("Not there right now", "The download isn't available at the moment. Try again later.", null, "Try again" to false, other(state.got))
            Why.WRONG_FILE -> Words(
                "Doesn't match", "The file online is for another version of this app. Update the app, then try again.",
                null, "Try again" to false, Other.LATER,
            )
            Why.DAMAGED -> Words("The download was damaged", "It was deleted, to be safe. Try again.", null, "Try again" to false, Other.LATER)
            Why.LOCKED -> Words("$name's brain is paused", "The app was locked. ${of(state.got)} kept.", bar(state.got), "Continue" to false, Other.CANCEL)
            Why.MOBILE_DATA -> Words(
                "Paused on mobile data", "${of(state.got)} here. It carries on by itself on Wi-Fi.",
                bar(state.got), "Use data" to true, Other.CANCEL,
            )
            Why.TIME_LIMIT -> Words("$name's brain is paused", "Android stopped it after a long time. ${of(state.got)} kept.", bar(state.got), "Continue" to false, Other.CANCEL)
            Why.NOT_STARTED -> Words("Couldn't start", "Android didn't let the download start. Try again.", null, "Try again" to false, other(state.got))
        }
    }
}

/** A small hand-drawn pink pill, like her Feed button. */
@Composable
private fun SmallInkButton(text: String, colors: RoomColors, onClick: () -> Unit) {
    val ink = rememberInk()
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(44.dp)
            .press(ink = ink, onClick = onClick)
            .inkShape(Palette.Rose, colors.ink, ink, 21.dp, seed = text.hashCode())
            .padding(horizontal = 16.dp),
    ) { Text(text, color = Palette.Ink, fontSize = 23.sp, lineHeight = 26.sp, fontFamily = Hand, maxLines = 1) }
}
