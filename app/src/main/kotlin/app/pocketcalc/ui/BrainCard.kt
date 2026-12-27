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
import app.pocketcalc.pet.PetModelFile
import app.pocketcalc.pet.Why
import app.pocketcalc.ui.theme.Hand
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.inkShape
import app.pocketcalc.ui.theme.press
import app.pocketcalc.ui.theme.rememberInk
import kotlinx.coroutines.delay
import java.util.Locale

private const val MB = 1024L * 1024
private const val GB = MB * 1024
/** "940 MB": the brain's size as the offer says it. */
private val TOTAL_MB = (PetModelFile.SIZE + MB / 2) / MB
/** How long "she has her brain" stays before the card goes. */
private const val READY_SHOWN_MS = 6_000L

/**
 * The offer of her AI brain, at the top of the panel on her screen, and then how its download is going: offer,
 * downloading (MB so far, Cancel), checking, ready, or stopped with a plain reason (Try again). Only on phones that
 * can hold the brain (BrainOffer.shows). [onGet] carries on with mobile data when true.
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
        verticalArrangement = Arrangement.spacedBy(6.dp),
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
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                words.go?.let { (label, mobile) -> SmallInkButton(label, colors) { onGet(mobile) } }
                words.other?.let { other ->
                    val cancels = other == Other.CANCEL
                    Text(
                        if (cancels) "Cancel" else "Not now",
                        color = colors.link, fontSize = 22.sp, fontFamily = Hand,
                        modifier = Modifier.press { if (cancels) onCancel() else onLater() }.padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

private enum class Other { CANCEL, LATER }

/** What the card says: [go] is the button (its label, and whether it means using mobile data). */
private class Words(val title: String, val text: String, val bar: Float? = null, val go: Pair<String, Boolean>? = null, val other: Other? = null)

private fun words(name: String, state: BrainState): Words? {
    fun mb(bytes: Long) = "${bytes / MB} of $TOTAL_MB MB"
    fun gb(bytes: Long) = String.format(Locale.getDefault(), "%.1f GB", bytes.toDouble() / GB)
    fun bar(have: Long) = have.toFloat() / PetModelFile.SIZE
    // Something already here goes with Cancel (which deletes it); nothing yet, with Not now.
    fun other(have: Long) = if (have > 0) Other.CANCEL else Other.LATER
    val title = "Give $name her brain"
    return when (state) {
        BrainState.Hidden -> null
        is BrainState.Offer -> when {
            state.have > 0 && state.mobileData -> Words(
                "$name's brain is paused", "${mb(state.have)} here. You're on mobile data: the rest uses ${(PetModelFile.SIZE - state.have) / MB} MB of it.",
                bar(state.have), "Use mobile data" to true, Other.CANCEL,
            )
            state.have > 0 -> Words("$name's brain is paused", "${mb(state.have)} here.", bar(state.have), "Continue" to false, Other.CANCEL)
            state.mobileData -> Words(title, "You're on mobile data: this uses $TOTAL_MB MB of it. Best on Wi-Fi.", null, "Use mobile data" to true, Other.LATER)
            else -> Words(
                title, "$TOTAL_MB MB, best on Wi-Fi. It comes through Tor, like everything here: private, but slower.",
                null, "Get it" to false, Other.LATER,
            )
        }
        is BrainState.Downloading -> Words(
            "Getting $name's brain",
            when {
                !state.connecting -> "${mb(state.have)}. You can leave this screen: it keeps going."
                state.have > 0 -> "Connecting privately… ${mb(state.have)} here."
                else -> "Connecting privately…"
            },
            bar(state.have), null, Other.CANCEL,
        )
        BrainState.Checking -> Words("Almost there", "Checking it arrived whole…", 1f)
        BrainState.Ready -> Words("$name has her brain!", "She thinks for herself now. Say hi.")
        is BrainState.Failed -> when (state.why) {
            Why.NO_SPACE -> Words(
                "Not enough space", "She needs ${gb(state.needed)} free, and this phone has ${gb(state.free)}. Free some up, then try again.",
                null, "Try again" to false, other(state.have),
            )
            Why.NO_CONNECTION -> Words(
                "Couldn't get through", "Not even after several tries. Check the connection, then try again." + if (state.have > 0) " What came is kept." else "",
                null, "Try again" to false, other(state.have),
            )
            Why.UNAVAILABLE -> Words("Not there right now", "The download isn't available at the moment. Try again later.", null, "Try again" to false, other(state.have))
            Why.WRONG_FILE -> Words(
                "Doesn't match", "The file online is for another version of this app. Update the app, then try again.",
                null, "Try again" to false, Other.LATER,
            )
            Why.DAMAGED -> Words("The download was damaged", "It was deleted, to be safe. Try again.", null, "Try again" to false, Other.LATER)
            Why.LOCKED -> Words("$name's brain is paused", "The app was locked. ${mb(state.have)} kept.", bar(state.have), "Continue" to false, Other.CANCEL)
            Why.MOBILE_DATA -> Words(
                "Paused on mobile data", "${mb(state.have)} here. It carries on by itself on Wi-Fi.",
                bar(state.have), "Use mobile data" to true, Other.CANCEL,
            )
            Why.TIME_LIMIT -> Words("$name's brain is paused", "Android stopped it after a long time. ${mb(state.have)} kept.", bar(state.have), "Continue" to false, Other.CANCEL)
            Why.NOT_STARTED -> Words("Couldn't start", "Android didn't let the download start. Try again.", null, "Try again" to false, other(state.have))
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
            .height(42.dp)
            .press(ink = ink, onClick = onClick)
            .inkShape(Palette.Rose, colors.ink, ink, 21.dp, seed = text.hashCode())
            .padding(horizontal = 18.dp),
    ) { Text(text, color = Palette.Ink, fontSize = 23.sp, lineHeight = 26.sp, fontFamily = Hand, maxLines = 1) }
}
