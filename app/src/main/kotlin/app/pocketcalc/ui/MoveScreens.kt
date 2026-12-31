package app.pocketcalc.ui

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.data.Session
import app.pocketcalc.move.MoveCode
import app.pocketcalc.move.MoveIn
import app.pocketcalc.move.MoveLinks
import app.pocketcalc.move.MoveOut
import app.pocketcalc.move.MoveState
import app.pocketcalc.move.MoveWay
import app.pocketcalc.ui.pairing.QrImage
import app.pocketcalc.ui.pairing.QrScanner
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.FormMessage
import app.pocketcalc.ui.theme.Info
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.SecurePage
import app.pocketcalc.ui.theme.Warn
import app.pocketcalc.ui.theme.shake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What went wrong, and what to do about it. [new]: on the new phone. */
internal fun moveFailure(why: MoveState.Why, new: Boolean): String = when (why) {
    MoveState.Why.NOT_FOUND -> "The phones couldn't reach each other. Put both on the same Wi-Fi, or turn on a hotspot on one and join it with the other, then start again on the new phone. Some public Wi-Fi keeps phones apart."
    MoveState.Why.BROKE ->
        if (new) "The connection broke before it was finished, and nothing was kept here. If your old phone asks, choose \"Keep\" there. Then try again."
        else "The connection broke before it was finished. Nothing has changed on this phone, and you can try again."
    MoveState.Why.OLDER_APP -> "The new phone has an older version of this app. Update it there first."
    MoveState.Why.NO_SPACE -> "The new phone doesn't have enough free space. Twice the size of your chat is needed for a moment."
    MoveState.Why.NOT_EMPTY -> "The new phone already has a space of its own. Moving works only into a new one."
}

@Composable
private fun StayAwake() {
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
private fun Going(state: MoveState) {
    val (text, part) = when (state) {
        is MoveState.Looking -> (if (state.way == MoveWay.WIFI) "Looking for your new phone on this Wi-Fi…" else "Looking for it by Bluetooth. This can take 20 seconds…") to 0f
        is MoveState.Going -> "${(state.part * 100).toInt()}% ${if (state.way == MoveWay.WIFI) "over Wi-Fi" else "over Bluetooth, which is slow"}" to state.part
        else -> "Making sure everything arrived…" to 1f
    }
    ScribbleBar(part, Palette.Rose, Palette.Text, seed = 47, Modifier.fillMaxWidth())
    Text(text, color = Palette.Text, fontSize = 16.sp)
    Text("Keep both phones close, with this app open.", color = Palette.TextDim, fontSize = 14.sp)
}

/** In the setup of a new phone, once its vault is there: a new space, or the one from the old phone. */
@Composable
internal fun MoveStep(onNew: () -> Unit, onMoved: () -> Unit) {
    var moving by remember { mutableStateOf(false) }
    if (moving) {
        MoveHere(onMoved, onBack = { moving = false })
        return
    }
    SecurePage("New here, or moving?", "If your space is on another phone, you can bring everything over from it, pairing included.", icon = AppIcons.Swap) {
        PrimaryButton("New", Modifier.fillMaxWidth(), onClick = onNew)
        SecondaryButton("Move here", Modifier.fillMaxWidth()) { moving = true }
    }
}

@Composable
private fun MoveHere(onMoved: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val move = remember { MoveIn(context) }
    val state by move.state.collectAsState()
    DisposableEffect(Unit) { onDispose { move.close() } }
    // The code to scan needs the room more than she does.
    val guide = LocalGuide.current
    DisposableEffect(guide) {
        guide?.room = Guide.Room.SMALL
        onDispose { guide?.room = Guide.Room.STEP }
    }
    fun begin() {
        scope.launch(Dispatchers.IO) { move.start() }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { begin() }
    LaunchedEffect(Unit) {
        val wanted = MoveLinks.bluetoothPermissions(new = true)
        if (!MoveLinks.hasBluetooth(context) || MoveLinks.bluetoothAllowed(context, new = true) || wanted.isEmpty()) begin() else ask.launch(wanted.toTypedArray())
    }
    StayAwake()
    when (val now = state) {
        MoveState.Done -> SecurePage("Everything is here", "Your chat, photos, pairing and Mochi's memory have moved. Your partner doesn't need to do anything.", icon = AppIcons.Heart) {
            Text("Erase your old phone when it asks. Mochi's models are downloaded again here.", color = Palette.TextDim, fontSize = 14.sp)
            PrimaryButton("Next", Modifier.fillMaxWidth(), onClick = onMoved)
        }
        is MoveState.Failed -> SecurePage("That didn't work", moveFailure(now.why, new = true), icon = AppIcons.Warning, onBack = onBack) {
            PrimaryButton("Try again", Modifier.fillMaxWidth()) { begin() }
            SecondaryButton("Back", Modifier.fillMaxWidth(), onClick = onBack)
        }
        is MoveState.Showing -> SecurePage(
            "Scan this with your old phone", "On the old phone open Settings, Move to a new phone.", icon = AppIcons.Swap, onBack = onBack,
        ) {
            if (now.code != null) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(20.dp)).background(Color.White)) {
                    QrImage(now.code, Modifier.fillMaxSize().padding(16.dp))
                }
                Warn("Show it only to your own old phone.")
            } else FormMessage("Turn on Wi-Fi or Bluetooth first. Without a shared Wi-Fi, a hotspot on one of the phones works too.")
            PrimaryButton(if (now.code == null) "Try again" else "New code", Modifier.fillMaxWidth()) { begin() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Changed Wi-Fi or Bluetooth? Make a new code.", color = Palette.TextDim, fontSize = 14.sp)
                Info("The phones talk directly, over the Wi-Fi or hotspot they share, or else by Bluetooth. Nothing goes over the internet, and everything is encrypted with a key from this code.", "moving")
            }
        }
        else -> SecurePage("Moving in", "This phone is getting everything from your old one.", icon = AppIcons.Swap) {
            if (now == MoveState.Starting) Text("Making a code…", color = Palette.TextDim, fontSize = 16.sp) else Going(now)
        }
    }
}

/** On the old phone, from Settings: the passphrase, the new phone's code, and off it goes. */
@Composable
fun MoveAwayScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val gate = LocalAppGate.current
    val scope = rememberCoroutineScope()
    var allowed by remember { mutableStateOf(false) }
    var move by remember { mutableStateOf<MoveOut?>(null) }
    var notOurs by remember { mutableIntStateOf(0) }
    val current = move
    if (current != null) {
        val state by current.state.collectAsState()
        DisposableEffect(current) { onDispose { current.close() } }
        StayAwake()
        val now = state
        if (now is MoveState.Failed) SecurePage("That didn't work", moveFailure(now.why, new = false), icon = AppIcons.Warning, onBack = onBack) {
            PrimaryButton("Scan again", Modifier.fillMaxWidth()) { move = null }
            SecondaryButton("Bluetooth", Modifier.fillMaxWidth(), icon = AppIcons.Sliders) {
                gate?.beforePicker?.invoke()
                runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            }
            SecondaryButton("Wi-Fi", Modifier.fillMaxWidth(), icon = AppIcons.Sliders) {
                gate?.beforePicker?.invoke()
                runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
            }
        } else SecurePage("Moving out", "Messages to this phone wait until the new one is ready.", icon = AppIcons.Swap) { Going(now) }
        return
    }
    if (!allowed) {
        var passphrase by remember { mutableStateOf("") }
        var wrong by remember { mutableIntStateOf(0) }
        var working by remember { mutableStateOf(false) }
        // Asked now, so nothing gets in the way once the phones are looking for each other. A no leaves Wi-Fi.
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            gate?.afterPicker?.invoke()
            allowed = true
        }
        SecurePage(
            "Move to a new phone",
            "Everything goes straight to the phone beside you: messages, photos, calls, Mochi's memory and the pairing. This one then stops being yours.",
            icon = AppIcons.Swap, onBack = onBack,
        ) {
            Text("On the new phone, install the app, start the setup and choose \"Move here\".", color = Palette.Text, fontSize = 16.sp)
            Warn("Scan only a phone you are holding yourself. Whoever's code you scan gets your whole space.")
            Field(Modifier.shake(wrong), error = wrong > 0 && passphrase.isEmpty()) {
                PrivateTextField(value = passphrase, onValueChange = { passphrase = it }, hint = "Passphrase", textSecret = true, modifier = Modifier.fillMaxWidth())
            }
            FormMessage(if (wrong > 0 && passphrase.isEmpty()) "That's not your passphrase." else null)
            PrimaryButton(if (working) "Checking…" else "Next", Modifier.fillMaxWidth(), enabled = !working && passphrase.isNotEmpty()) {
                working = true
                scope.launch {
                    val right = withContext(Dispatchers.Default) { runCatching { Session.checkPassphrase(context, passphrase) }.getOrDefault(false) }
                    gate?.passphraseTried?.invoke(right)
                    working = false
                    passphrase = ""
                    if (!right) wrong++
                    else if (!MoveLinks.hasBluetooth(context) || MoveLinks.bluetoothAllowed(context, new = false)) allowed = true
                    else {
                        gate?.beforePicker?.invoke()
                        ask.launch((MoveLinks.bluetoothPermissions(new = false) + Manifest.permission.CAMERA).toTypedArray())
                    }
                }
            }
        }
        return
    }
    SecurePage("Scan your new phone", "It shows a code once you choose \"Move here\" in its setup.", icon = AppIcons.CameraLine, onBack = onBack) {
        key(notOurs) {
            Box(Modifier.fillMaxWidth().aspectRatio(0.75f).clip(RoundedCornerShape(24.dp)).border(2.dp, Palette.Rose, RoundedCornerShape(24.dp))) {
                QrScanner(onScanned = { text ->
                    val code = MoveCode.read(text)
                    if (code == null) notOurs++ else move = MoveOut(context, code).also { it.start() }
                }, modifier = Modifier.fillMaxSize())
            }
        }
        FormMessage(if (notOurs > 0) "That isn't a code for moving." else null)
        SecondaryButton("Cancel", Modifier.fillMaxWidth(), onClick = onBack)
    }
}

/** All that is left on the old phone once it has handed everything over, until it is erased. */
@Composable
fun MovedScreen(onErase: () -> Unit, onKeep: () -> Unit) {
    val context = LocalContext.current
    val sure = remember { Session.isSurelyRetired(context) }
    var asking by remember { mutableStateOf(false) }
    if (sure) SecurePage("You've moved", "Your new phone has everything and is using it. This one no longer sends or receives.", icon = AppIcons.Check) {
        Text("Erasing empties this app here. The disguise stays.", color = Palette.TextDim, fontSize = 14.sp)
        PrimaryButton("Erase", Modifier.fillMaxWidth(), onClick = onErase)
    } else SecurePage("Did it arrive?", "The connection broke at the very last step. Look at your new phone: does it say \"Everything is here\"?", icon = AppIcons.Question) {
        Warn("Only one phone may go on. If both do, messages get lost.")
        if (asking) {
            Text("Erase this phone? If the new one doesn't have your chat, it's gone.", color = Palette.Text, fontSize = 16.sp)
            PrimaryButton("Erase", Modifier.fillMaxWidth(), onClick = onErase)
            SecondaryButton("Cancel", Modifier.fillMaxWidth()) { asking = false }
        } else {
            PrimaryButton("Yes, it did", Modifier.fillMaxWidth()) { asking = true }
            SecondaryButton("No, keep", Modifier.fillMaxWidth(), onClick = onKeep)
        }
    }
}
