package app.pocketcalc.ui.pairing

import app.pocketcalc.ui.theme.fadingScroll
import app.pocketcalc.ui.theme.PlaceholderLine
import app.pocketcalc.ui.theme.Placeholder
import app.pocketcalc.ui.theme.PageColumn
import android.content.Intent
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.pocketcalc.pairing.PairRequest
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.chat.Messenger
import app.pocketcalc.data.Session
import app.pocketcalc.ui.PrivateTextField
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.FormMessage
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.GlowBackground
import app.pocketcalc.ui.theme.LoveGradient
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.ScreenTitle
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.SectionLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Step { Codes, Scan, Paste, Waiting, SafetyNumber }

/**
 * Pairing, in person: one of you scans the other's signed code, which sends the other phone a request to pair; they
 * accept it (or decline). Then both compare the 60-digit safety number. Messages can't be sent until both confirm it
 * matches. Scanning each other's codes, as before, works too.
 */
@Composable
fun PairingScreen(startAtSafetyNumber: Boolean, onDone: () -> Unit, beforeShare: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var messenger by remember { mutableStateOf<Messenger?>(null) }
    var myCode by remember { mutableStateOf<String?>(null) }
    var torProgress by remember { mutableStateOf(0) }
    var step by remember { mutableStateOf(if (startAtSafetyNumber) Step.SafetyNumber else Step.Codes) }
    var showText by remember { mutableStateOf(false) }
    var pasted by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var safetyNumber by remember { mutableStateOf<String?>(null) }
    // Confirmed earlier, and only being looked at again.
    var confirmed by remember { mutableStateOf(false) }
    var myName by remember { mutableStateOf("") }
    var nameLoaded by remember { mutableStateOf(false) }

    // Back from scanning or waiting returns to the codes (waiting is cancelled); from the codes it leaves.
    fun back() {
        when (step) {
            Step.Scan, Step.Paste -> step = Step.Codes
            Step.Waiting -> {
                messenger?.let { chat -> Thread({ chat.cancelPairing() }, "pair-cancel").start() }
                step = Step.Codes
            }
            else -> onDone()
        }
    }
    BackHandler { back() }
    // Both phones have to keep this open while Tor finds the way, and a screen that goes off locks the app.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(Unit) {
        val chat = withContext(Dispatchers.IO) { Session.messenger(context) }
        messenger = chat
        myName = withContext(Dispatchers.IO) { chat.myName() }.orEmpty()
        nameLoaded = true
        // The code needs this phone's onion address, which Tor creates in the first seconds.
        while (myCode == null) {
            withContext(Dispatchers.IO) {
                myCode = chat.myCode()
                torProgress = chat.status().torProgress
            }
            if (myCode == null) delay(1000)
        }
    }
    // Your name, saved a moment after you stop typing. It goes with your request to pair, or your answer to one.
    LaunchedEffect(myName, nameLoaded) {
        val chat = messenger ?: return@LaunchedEffect
        if (!nameLoaded) return@LaunchedEffect
        delay(400)
        withContext(Dispatchers.IO) { chat.setMyName(myName) }
    }
    LaunchedEffect(step, messenger) {
        if (step != Step.SafetyNumber) return@LaunchedEffect
        val (known, number) = withContext(Dispatchers.IO) { (messenger?.status()?.partner?.verified == true) to messenger?.safetyNumber() }
        confirmed = known
        safetyNumber = number
    }
    // While this screen is open, a phone that scans this one's code may ask to pair. Leaving drops any request, and
    // stops waiting for an answer to ours (nothing is kept from it).
    DisposableEffect(messenger) {
        val chat = messenger
        chat?.openForPairing(true)
        onDispose {
            chat?.openForPairing(false)
            if (chat != null) Thread({ chat.cancelPairing() }, "pair-cancel").start()
        }
    }
    val asked by (messenger?.pairingAsk ?: remember { MutableStateFlow<Messenger.PairAsk?>(null) }).collectAsState()
    // A phone that asked was turned away: say why.
    LaunchedEffect(messenger) { messenger?.pairNotice?.collect { if (it != null) error = it } }
    // Their answer to our request.
    LaunchedEffect(messenger) {
        messenger?.pairAnswer?.collect { answer ->
            if (step != Step.Waiting) return@collect
            when (answer) {
                true -> step = Step.SafetyNumber
                false -> {
                    error = "Your partner declined."
                    step = Step.Codes
                }
                null -> Unit
            }
        }
    }

    /** Their code, scanned or pasted: check it, then ask their phone to pair. */
    fun pair(text: String) {
        val chat = messenger ?: return
        val name = myName
        error = null
        step = Step.Waiting
        scope.launch {
            try {
                val done = withContext(Dispatchers.IO) {
                    chat.setMyName(name)
                    chat.requestPairing(text)
                }
                if (done && step == Step.Waiting) step = Step.SafetyNumber
            } catch (refused: IllegalArgumentException) {
                error = refused.message
                step = Step.Codes
            } catch (failed: Exception) {
                if (step == Step.Waiting) {
                    error = "Couldn't reach their phone in 3 minutes. Check both phones are online, keep their Pair screen open, then scan again."
                    step = Step.Codes
                }
            }
        }
    }

    /** Someone who scanned this phone's code asked to pair; [saveAs] is what to call them. */
    fun answer(accept: Boolean, saveAs: String?) {
        val chat = messenger ?: return
        val name = myName
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    chat.setMyName(name)
                    chat.answerPairing(accept, saveAs)
                }
                if (accept) step = Step.SafetyNumber
            } catch (refused: IllegalArgumentException) {
                error = refused.message
                step = Step.Codes
            }
        }
    }

    GlowBackground(calm = true) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            ScreenTitle(if (step == Step.SafetyNumber) "Safety number" else "Pair", onBack = ::back)
            Steps(if (step == Step.SafetyNumber) 1 else 0)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .fadingScroll(enabled = step != Step.Scan)
                    .padding(horizontal = 24.dp)
                    .padding(top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                AnimatedContent(step, transitionSpec = { (fadeIn(tween(220)) + slideInHorizontally { it / 6 }) togetherWith fadeOut(tween(120)) }, label = "step") { shown ->
                    PageColumn(gap = 16.dp) {
                        when (shown) {
                            Step.Codes -> {
                                Text(
                                    "Do this together, in person. One of you scans the other's code, and the other phone taps Accept. Nobody else ever sees it: there is no server.",
                                    color = Palette.TextDim,
                                    fontSize = 15.sp,
                                )
                                FormMessage(error)
                                GlassCard(Modifier.fillMaxWidth()) {
                                    SectionLabel("Your name", above = 0.dp)
                                    Text("Your partner sees it when you pair.", color = Palette.TextDim, fontSize = 14.sp)
                                    Field {
                                        PrivateTextField(
                                            value = myName,
                                            onValueChange = { myName = it.take(PairRequest.MAX_NAME * 2) },
                                            hint = "Your name",
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                                GlassCard(Modifier.fillMaxWidth()) {
                                    SectionLabel("Your code", above = 0.dp)
                                    val code = myCode
                                    if (code == null) {
                                        // Where the code will be.
                                        Placeholder(Modifier.fillMaxWidth().aspectRatio(1f), RoundedCornerShape(22.dp))
                                        Text("Preparing your private address… $torProgress%", color = Palette.TextDim)
                                        LinearProgressIndicator(
                                            progress = { torProgress / 100f },
                                            color = Palette.RoseText,
                                            trackColor = Palette.Stroke,
                                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                                        )
                                    } else {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .aspectRatio(1f)
                                                .clip(RoundedCornerShape(22.dp))
                                                .background(LoveGradient)
                                                .padding(4.dp)
                                                .clip(RoundedCornerShape(19.dp))
                                                .background(Color.White),
                                        ) { QrImage(code, Modifier.fillMaxSize().padding(16.dp)) }
                                        // Far apart: send the code in any app. The app doesn't lock for the couple of minutes that
                                        // takes (as for the photo picker), so this screen is still open when their phone asks.
                                        PrimaryButton("Send", Modifier.fillMaxWidth()) {
                                            beforeShare()
                                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, code)
                                            runCatching { context.startActivity(Intent.createChooser(send, null)) }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            SecondaryButton(if (showText) "Hide text" else "Show as text", Modifier.weight(1f)) { showText = !showText }
                                            SecondaryButton("Copy", Modifier.weight(1f)) {
                                                copySensitive(context, code)
                                                beforeShare()
                                            }
                                        }
                                        Text(
                                            "Sent it? Come straight back to this screen and keep it open until their phone asks to pair.",
                                            color = Palette.TextDim,
                                            fontSize = 13.sp,
                                        )
                                        if (showText) SelectionContainer { Text(code, color = Palette.TextFaint, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                                    }
                                }
                                GlassCard(Modifier.fillMaxWidth()) {
                                    SectionLabel("Or scan theirs", above = 0.dp)
                                    PrimaryButton("Scan", Modifier.fillMaxWidth()) {
                                        error = null
                                        step = Step.Scan
                                    }
                                    SecondaryButton("Paste code", Modifier.fillMaxWidth()) {
                                        error = null
                                        step = Step.Paste
                                    }
                                }
                            }

                            Step.Scan -> {
                                Text("Point the camera at your partner's code.", color = Palette.TextDim, fontSize = 15.sp)
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(0.75f)
                                        .clip(RoundedCornerShape(26.dp))
                                        .border(2.dp, LoveGradient, RoundedCornerShape(26.dp)),
                                ) {
                                    QrScanner(onScanned = ::pair, modifier = Modifier.fillMaxSize())
                                    ScanLine(Modifier.fillMaxSize())
                                }
                                SecondaryButton("Cancel", Modifier.fillMaxWidth()) { step = Step.Codes }
                            }

                            Step.Paste -> {
                                Text("Paste the code your partner copied for you.", color = Palette.TextDim, fontSize = 15.sp)
                                Field {
                                    // The code is ~2,600 characters: scroll inside a short box so Pair stays on screen.
                                    PrivateTextField(value = pasted, onValueChange = { pasted = it }, hint = "Their code", singleLine = false, textSizeSp = 13f, modifier = Modifier.fillMaxWidth().heightIn(max = 140.dp))
                                }
                                PrimaryButton("Pair", Modifier.fillMaxWidth(), enabled = pasted.isNotBlank()) { pair(pasted) }
                                SecondaryButton("Cancel", Modifier.fillMaxWidth()) { step = Step.Codes }
                            }

                            Step.Waiting -> {
                                GlassCard(Modifier.fillMaxWidth()) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        CircularProgressIndicator(color = Palette.RoseText, strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
                                        Text("Asking their phone…", color = Palette.Text, fontWeight = FontWeight.Bold)
                                    }
                                    Text(
                                        "Ask your partner to tap Accept on their phone. Keep both Pair screens open. The first time, Tor can take a couple of minutes to find their phone: it keeps trying.",
                                        color = Palette.TextDim,
                                        fontSize = 15.sp,
                                    )
                                }
                                SecondaryButton("Cancel", Modifier.fillMaxWidth(), onClick = ::back)
                            }

                            Step.SafetyNumber -> SafetyNumber(
                                number = safetyNumber,
                                confirmed = confirmed,
                                onMatch = {
                                    scope.launch {
                                        if (!confirmed) withContext(Dispatchers.IO) { messenger?.confirmVerified() }
                                        onDone()
                                    }
                                },
                                onMismatch = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { messenger?.unpair() }
                                        error = "Pairing cancelled. Someone may have swapped the codes. Pair again, face to face."
                                        step = Step.Codes
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        asked?.let { ask -> PairAsk(ask.name, onAccept = { saveAs -> answer(true, saveAs) }, onDecline = { answer(false, null) }) }
    }
}

/** Someone who just scanned this phone's code is asking to pair, by the [name] they sent; you choose what to call them. */
@Composable
private fun PairAsk(name: String?, onAccept: (String) -> Unit, onDecline: () -> Unit) {
    var saveAs by remember(name) { mutableStateOf(name.orEmpty()) }
    Dialog(onDismissRequest = {}) {
        GlassCard(Modifier.fillMaxWidth(), padding = 22.dp) {
            Text(if (name != null) "$name wants to pair" else "Pair with this phone?", color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                "A phone that just scanned your code is asking to pair. Only accept if it's your partner, next to you right now. " +
                    "Then you'll both check the safety number.",
                color = Palette.TextDim,
                fontSize = 15.sp,
            )
            SectionLabel("Save as", above = 0.dp)
            Field {
                PrivateTextField(value = saveAs, onValueChange = { saveAs = it.take(PairRequest.MAX_NAME * 2) }, hint = "Their name", modifier = Modifier.fillMaxWidth())
            }
            PrimaryButton("Accept", Modifier.fillMaxWidth()) { onAccept(saveAs) }
            SecondaryButton("Decline", Modifier.fillMaxWidth(), onClick = onDecline)
        }
    }
}

/** Two steps, two dots: scan a code (and accept), then compare the safety number. */
@Composable
private fun Steps(current: Int) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 24.dp),
    ) {
        listOf("Scan one code", "Compare").forEachIndexed { i, label ->
            val on = i <= current
            val width by animateDpAsState(if (i == current) 28.dp else 10.dp, label = "dot")
            Box(Modifier.size(width, 10.dp).clip(CircleShape).background(if (on) LoveGradient else SolidColor(Palette.Stroke)))
            if (i == current) Text(label, color = Palette.TextDim, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** A soft line sweeping down the camera view, so it's clear the scanner is looking. */
@Composable
private fun ScanLine(modifier: Modifier) {
    val y by rememberInfiniteTransition(label = "scan").animateFloat(
        0.08f, 0.92f, infiniteRepeatable(tween(1_600), RepeatMode.Reverse), label = "y",
    )
    Canvas(modifier) {
        val at = size.height * y
        drawRect(
            Brush.verticalGradient(listOf(Color.Transparent, Palette.Rose.copy(alpha = 0.55f), Color.Transparent), at - 28.dp.toPx(), at + 28.dp.toPx()),
            topLeft = Offset(0f, at - 28.dp.toPx()),
            size = Size(size.width, 56.dp.toPx()),
        )
    }
}

@Composable
private fun SafetyNumber(number: String?, confirmed: Boolean, onMatch: () -> Unit, onMismatch: () -> Unit) {
    Text(
        "Hold your phones side by side. Every digit must be the same on both screens. If they are, nobody could have swapped your codes.",
        color = Palette.TextDim,
        fontSize = 15.sp,
    )
    if (number == null) {
        GlassCard(Modifier.fillMaxWidth()) { repeat(4) { PlaceholderLine(1f, 26.dp) } }
        return
    }
    // 12 groups of 5 digits, 3 per line, as Signal shows it.
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Lock, null, tint = Palette.RoseText, modifier = Modifier.size(18.dp))
            Text("  Your safety number", color = Palette.TextDim, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            number.chunked(15).forEach { line ->
                Text(
                    line.chunked(5).joinToString("  "),
                    color = Palette.Text,
                    // Sized in dp-equivalent so a large system font can't wrap a line and scramble the groups.
                    fontSize = with(LocalDensity.current) { 20.dp.toSp() },
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center,
                    softWrap = false,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }
    }
    PrimaryButton(if (confirmed) "Done" else "They match", Modifier.fillMaxWidth(), onClick = onMatch)
    // It unpairs, so when someone is only looking it takes a second tap.
    var sure by remember(confirmed) { mutableStateOf(!confirmed) }
    SecondaryButton(if (confirmed && sure) "Tap again to unpair" else "They don't match", Modifier.fillMaxWidth(), color = Palette.Danger) { if (sure) onMismatch() else sure = true }
}

/** Copies the code, flagged sensitive so Android 13+ hides it from the clipboard preview. */
private fun copySensitive(context: Context, text: String) {
    val clip = ClipData.newPlainText("code", text)
    if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
