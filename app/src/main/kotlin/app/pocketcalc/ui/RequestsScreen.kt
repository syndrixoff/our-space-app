package app.pocketcalc.ui

import app.pocketcalc.ui.theme.fadingScroll
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.chat.Messenger
import app.pocketcalc.data.Session
import app.pocketcalc.pairing.PairRequest
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.FormMessage
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.GlowBackground
import app.pocketcalc.ui.theme.PageColumn
import app.pocketcalc.ui.theme.Info
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PlaceholderCards
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.ScreenTitle
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.SectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Message requests: someone who has this phone's code asking to talk. This app is for two, so there is one at a time, and
 * none at all once you're paired. Accepting leads to the safety number.
 */
@Composable
fun RequestsScreen(onAccepted: () -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var chat by remember { mutableStateOf<Messenger?>(null) }
    var paired by remember { mutableStateOf(false) }
    var takes by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        chat = withContext(Dispatchers.IO) {
            Session.messenger(context).also {
                paired = it.status().partner != null
                takes = it.takesRequests()
            }
        }
    }
    val asked by (chat?.pairingAsk ?: remember { MutableStateFlow<Messenger.PairAsk?>(null) }).collectAsState()
    var saveAs by remember(asked) { mutableStateOf(asked?.name.orEmpty()) }

    fun answer(accept: Boolean) {
        val messenger = chat ?: return
        busy = true
        error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { messenger.answerPairing(accept, saveAs) }
                if (accept) onAccepted()
            } catch (stopped: CancellationException) {
                throw stopped
            } catch (refused: IllegalArgumentException) {
                error = refused.message
            } catch (_: Exception) {
                error = "That didn't work. Ask them to send the request again."
            }
            busy = false
        }
    }

    fun take(on: Boolean) {
        val messenger = chat ?: return
        takes = on
        scope.launch(Dispatchers.IO) { runCatching { messenger.setTakesRequests(on) } }
    }

    GlowBackground(calm = true) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            ScreenTitle("Message requests", onBack)
            if (chat == null) Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) { PlaceholderCards(2) } else PageColumn(
                gap = 16.dp,
                modifier = Modifier.fillMaxSize().fadingScroll().padding(horizontal = 24.dp).padding(bottom = 32.dp),
            ) {
                FormMessage(error)
                val ask = asked
                GlassCard(Modifier.fillMaxWidth()) {
                    if (paired) {
                        Text("No requests", color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text("You're paired, and this app is only for the two of you. Nobody else can ask.", color = Palette.TextDim, fontSize = 14.sp)
                    } else if (ask != null) {
                        Text(ask.name?.let { "$it wants to talk" } ?: "Someone wants to talk", color = Palette.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "They have your code. The name is only what they typed, so check with your partner that it's really them. Then you'll both compare the safety number.",
                            color = Palette.TextDim, fontSize = 14.sp,
                        )
                        SectionLabel("Save as", above = 0.dp)
                        Field { PrivateTextField(value = saveAs, onValueChange = { saveAs = it.take(PairRequest.MAX_NAME * 2) }, hint = "Their name", modifier = Modifier.fillMaxWidth()) }
                        PrimaryButton("Accept", Modifier.fillMaxWidth(), enabled = !busy) { answer(true) }
                        SecondaryButton("Decline", Modifier.fillMaxWidth()) { if (!busy) answer(false) }
                    } else {
                        Text("No requests", color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text("A request shows here when someone scans or pastes the code you gave them.", color = Palette.TextDim, fontSize = 14.sp)
                    }
                }
                if (!paired) GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Let requests in any time", color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text(
                                if (takes) "From anyone who has your code, whenever this app is running." else "Now only while your Pair screen is open.",
                                color = Palette.TextDim, fontSize = 13.sp,
                            )
                        }
                        Info("On: whenever this app is running, for anyone who has your code. Off: only while your Pair screen is open. They must keep their own Pair screen open until you answer.", "message requests")
                        Switch(takes, ::take, colors = SwitchDefaults.colors(checkedTrackColor = Palette.Rose, checkedThumbColor = Color.White))
                    }
                }
            }
        }
    }
}
