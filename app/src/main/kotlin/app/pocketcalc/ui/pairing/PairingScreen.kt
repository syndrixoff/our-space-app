package app.pocketcalc.ui.pairing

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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

private enum class Step { Codes, Scan, Paste, SafetyNumber }

/**
 * Pairing, in person: each phone shows its signed code, each scans the other's, and then both
 * compare the 60-digit safety number. Messages can't be sent until both confirm it matches.
 */
@Composable
fun PairingScreen(startAtSafetyNumber: Boolean, onDone: () -> Unit) {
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

    BackHandler { if (step == Step.Scan || step == Step.Paste) step = Step.Codes else onDone() }

    LaunchedEffect(Unit) {
        val chat = withContext(Dispatchers.IO) { Session.messenger(context) }
        messenger = chat
        // The code needs this phone's onion address, which Tor creates in the first seconds.
        while (myCode == null) {
            withContext(Dispatchers.IO) {
                myCode = chat.myInvite()
                torProgress = chat.status().torProgress
            }
            if (myCode == null) delay(1000)
        }
    }
    LaunchedEffect(step, messenger) {
        if (step == Step.SafetyNumber) safetyNumber = withContext(Dispatchers.IO) { messenger?.safetyNumber() }
    }

    fun pair(text: String) {
        val chat = messenger ?: return
        scope.launch {
            error = try {
                withContext(Dispatchers.IO) { chat.pair(text) }
                step = Step.SafetyNumber
                null
            } catch (refused: IllegalArgumentException) {
                step = Step.Codes
                refused.message
            } catch (failed: Exception) {
                step = Step.Codes
                "Couldn't pair. Try again."
            }
        }
    }

    GlowBackground(calm = true) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            ScreenTitle(if (step == Step.SafetyNumber) "Safety number" else "Pair", onBack = { if (step == Step.Scan || step == Step.Paste) step = Step.Codes else onDone() })
            Steps(if (step == Step.SafetyNumber) 1 else 0)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState(), enabled = step != Step.Scan)
                    .padding(horizontal = 20.dp)
                    .padding(top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                AnimatedContent(step, transitionSpec = { (fadeIn(tween(220)) + slideInHorizontally { it / 6 }) togetherWith fadeOut(tween(120)) }, label = "step") { shown ->
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        when (shown) {
                            Step.Codes -> {
                                Text(
                                    "Do this together, in person. Each of you shows your code and scans the other's. Nobody else ever sees it: there is no server.",
                                    color = Palette.TextDim,
                                    fontSize = 15.sp,
                                )
                                FormMessage(error)
                                GlassCard(Modifier.fillMaxWidth()) {
                                    SectionLabel("1 · Your code")
                                    val code = myCode
                                    if (code == null) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            CircularProgressIndicator(color = Palette.Rose, strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
                                            Text("Preparing your private address… $torProgress%", color = Palette.TextDim)
                                        }
                                        LinearProgressIndicator(
                                            progress = { torProgress / 100f },
                                            color = Palette.Rose,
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
                                        ) { QrImage(code, Modifier.fillMaxSize().padding(14.dp)) }
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            SecondaryButton(if (showText) "Hide text" else "Show as text", Modifier.weight(1f)) { showText = !showText }
                                            SecondaryButton("Copy", Modifier.weight(1f)) { copySensitive(context, code) }
                                        }
                                        if (showText) SelectionContainer { Text(code, color = Palette.TextFaint, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                                    }
                                }
                                GlassCard(Modifier.fillMaxWidth()) {
                                    SectionLabel("2 · Their code")
                                    PrimaryButton("Scan their QR code", Modifier.fillMaxWidth()) {
                                        error = null
                                        step = Step.Scan
                                    }
                                    SecondaryButton("Paste their code instead", Modifier.fillMaxWidth()) {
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

                            Step.SafetyNumber -> SafetyNumber(
                                number = safetyNumber,
                                onMatch = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { messenger?.confirmVerified() }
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
    }
}

/** Two steps, two dots: exchange codes, then compare the safety number. */
@Composable
private fun Steps(current: Int) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 20.dp),
    ) {
        listOf("Exchange codes", "Compare").forEachIndexed { i, label ->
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
private fun SafetyNumber(number: String?, onMatch: () -> Unit, onMismatch: () -> Unit) {
    Text(
        "Hold your phones side by side. Every digit must be the same on both screens. If they are, nobody could have swapped your codes.",
        color = Palette.TextDim,
        fontSize = 15.sp,
    )
    if (number == null) {
        CircularProgressIndicator(color = Palette.Rose)
        return
    }
    // 12 groups of 5 digits, 3 per line, as Signal shows it.
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Lock, null, tint = Palette.Rose, modifier = Modifier.size(18.dp))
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
                    modifier = Modifier.padding(vertical = 3.dp),
                )
            }
        }
    }
    PrimaryButton("They match", Modifier.fillMaxWidth(), onClick = onMatch)
    SecondaryButton("They don't match", Modifier.fillMaxWidth(), color = Palette.Danger, onClick = onMismatch)
}

/** Copies the code, flagged sensitive so Android 13+ hides it from the clipboard preview. */
private fun copySensitive(context: Context, text: String) {
    val clip = ClipData.newPlainText("code", text)
    if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
