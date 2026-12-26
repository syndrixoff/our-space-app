package app.pocketcalc.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.pocketcalc.chat.Attachment
import app.pocketcalc.data.Session
import app.pocketcalc.disguise.SecretCode
import app.pocketcalc.media.MediaCache
import app.pocketcalc.media.Photos
import app.pocketcalc.media.VoicePlayer
import app.pocketcalc.media.VoiceRecorder
import app.pocketcalc.media.Waveform
import androidx.compose.ui.graphics.StrokeCap
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.FormMessage
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.Hand
import app.pocketcalc.ui.theme.InkCream
import app.pocketcalc.ui.theme.InkIcon
import app.pocketcalc.ui.theme.InkIcons
import app.pocketcalc.ui.theme.Key
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.RoundIcon
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.inkShape
import app.pocketcalc.ui.theme.moved
import app.pocketcalc.ui.theme.press
import app.pocketcalc.ui.theme.rememberInk
import app.pocketcalc.ui.theme.rememberMoves
import app.pocketcalc.ui.theme.shake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A media message's bytes, from memory if seen recently, otherwise from the encrypted database. */
@Composable
internal fun rememberAttachment(uid: String?): Attachment? {
    val context = LocalContext.current
    val cached = uid?.let { MediaCache.attachment(it) }
    val loaded by produceState(cached, uid) {
        if (uid == null || value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching { Session.messenger(context).attachment(uid) }.getOrNull()?.also { MediaCache.put(uid, it) }
        }
    }
    return loaded
}

/** A photo decoded for showing at about [edge] px, kept in memory while the app is open. */
@Composable
internal fun rememberPhoto(uid: String, edge: Int): ImageBitmap? {
    val attachment = rememberAttachment(uid)
    val key = "$uid@$edge"
    val image by produceState(MediaCache.image(key), attachment) {
        val data = attachment?.data ?: return@produceState
        if (value != null) return@produceState
        value = withContext(Dispatchers.Default) { Photos.decode(data, edge) }?.also { MediaCache.put(key, it) }
    }
    return image
}

/**
 * As in the design: a hand-drawn round play button (mint on their bubbles, plum-dark on yours), a waveform of round
 * strokes that fills with pink as it plays, and the length in brush lettering. The button's ink redraws on a tap and
 * the icon pops between play and pause.
 */
@Composable
internal fun VoiceContent(uid: String, mine: Boolean) {
    val attachment = rememberAttachment(uid)
    val playing by VoicePlayer.playing.collectAsState()
    val progress = playing?.takeIf { it.uid == uid }?.progress
    val shown by animateFloatAsState(progress ?: 0f, tween(120), label = "progress")
    val line = if (mine) Palette.Ink else Palette.Text
    val filled = if (mine) Palette.Ink else Palette.Rose
    val bars = remember(attachment?.wave) { Waveform.decode(attachment?.wave.orEmpty()) }
    val ink = rememberInk()
    val moves = rememberMoves()
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.width(220.dp).padding(vertical = 1.dp)) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                .press(enabled = attachment != null, ink = ink) {
                    attachment?.let { VoicePlayer.toggle(uid, it.data, it.durationMs) }
                    moves.play(listOf(Key(), Key(sx = 1.25f), Key(sx = 0.9f), Key()), 480)
                }
                .inkShape(if (mine) Palette.Ink else Palette.Mint, if (mine) Palette.Ink else InkCream, ink, 22.dp, seed = 31),
        ) {
            if (attachment == null) {
                CircularProgressIndicator(color = if (mine) Palette.Rose else Palette.TealInk, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            } else {
                InkIcon(
                    if (progress != null) InkIcons.Pause else InkIcons.Play,
                    if (mine) Palette.Rose else Palette.TealInk,
                    ink,
                    Modifier.moved(moves),
                    size = 25.dp,
                    width = 2.4f,
                )
            }
        }
        Spacer(Modifier.width(11.dp))
        Canvas(Modifier.weight(1f).height(28.dp)) {
            val stroke = 3.dp.toPx()
            val step = size.width / bars.size
            bars.forEachIndexed { i, level ->
                val h = (0.12f + 0.88f * level) * (size.height - stroke)
                val x = i * step + step / 2
                val played = (i + 0.5f) / bars.size <= shown
                drawLine(
                    if (played) filled else line.copy(alpha = if (mine) 0.45f else 1f),
                    Offset(x, (size.height - h) / 2), Offset(x, (size.height + h) / 2),
                    strokeWidth = stroke, cap = StrokeCap.Round,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        val ms = attachment?.durationMs ?: 0L
        val left = if (progress != null) (ms * (1 - progress)).toLong() else ms
        Text(clock(left), color = line, fontSize = 19.sp, fontFamily = Hand)
    }
}

/** The photo, filling its bubble at its own shape. */
@Composable
internal fun PhotoContent(uid: String, maxWidth: androidx.compose.ui.unit.Dp, onOpen: () -> Unit) {
    val attachment = rememberAttachment(uid)
    val image = rememberPhoto(uid, 720)
    val ratio = attachment?.let { Photos.aspect(it.width, it.height) } ?: 1f
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(minOf(maxWidth, 260.dp))
            .aspectRatio(ratio)
            .press(enabled = image != null, onClick = onOpen)
            .clip(RoundedCornerShape(16.dp))
            .background(Palette.PlumHigh),
    ) {
        if (image == null) {
            CircularProgressIndicator(color = Palette.Rose, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
        } else {
            Image(image, "Photo", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

/**
 * A photo on its own, black around it: pinch to zoom, double tap to zoom in or out, tap X to close. Photos never leave
 * the vault by themselves: the save button writes a copy, where you choose, only after the secret code.
 */
@Composable
internal fun PhotoViewer(uid: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val image = rememberPhoto(uid, 2_048)
    val attachment = rememberAttachment(uid)
    val gate = LocalAppGate.current
    var asking by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    // Android's own "Save as" screen: you choose where the copy goes.
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
        gate?.afterPicker()
        val jpeg = attachment?.data
        if (uri != null && jpeg != null) scope.launch {
            val saved = withContext(Dispatchers.IO) { Photos.writeCopy(context, uri, jpeg) }
            note = if (saved) "Saved." else "Couldn't save it."
        }
    }
    LaunchedEffect(note) {
        if (note != null) {
            delay(2_500)
            note = null
        }
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 5f)
        offset = if (scale == 1f) Offset.Zero else offset + pan
    }
    FullScreenDialog(onDismiss = onClose) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (image == null) {
                CircularProgressIndicator(color = Palette.Rose, modifier = Modifier.align(Alignment.Center))
            } else {
                Image(
                    image, "Photo",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = {
                                if (scale > 1f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                }
                            })
                        }
                        .transformable(transform)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
                )
            }
            RoundIcon(AppIcons.Close, "Close", size = 46.dp, modifier = Modifier.safeDrawingPadding().padding(12.dp).align(Alignment.TopStart), onClick = onClose)
            if (gate != null && attachment != null) {
                RoundIcon(AppIcons.Download, "Save a copy", size = 46.dp, modifier = Modifier.safeDrawingPadding().padding(12.dp).align(Alignment.TopEnd)) {
                    asking = true
                }
            }
            note?.let {
                Text(
                    it, color = Palette.Text, fontSize = 16.sp,
                    modifier = Modifier
                        .safeDrawingPadding()
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 28.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Palette.PlumHigh)
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }
        if (asking && gate != null) {
            SaveWithCode(gate.checkCode, onDismiss = { asking = false }) {
                asking = false
                gate.beforePicker()
                runCatching { saveAs.launch(Photos.copyName()) }.onFailure {
                    gate.afterPicker()
                    note = "Couldn't save it."
                }
            }
        }
    }
}

/**
 * Saving takes a copy out of the vault, so it asks for the code typed on the cover first. A wrong code counts with the
 * cover's ([AppGate.checkCode]): too many lock the app fully, and this closes with it.
 */
@Composable
private fun SaveWithCode(checkCode: suspend (String) -> Boolean, onDismiss: () -> Unit, onRightCode: () -> Unit) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    // Plain remember, never saveable: codes must not reach saved instance state.
    var code by remember { mutableStateOf("") }
    var wrong by remember { mutableIntStateOf(0) }
    Dialog(onDismissRequest = onDismiss) {
        GlassCard(Modifier.fillMaxWidth(), padding = 22.dp) {
            Text("Save a copy?", color = Palette.Text, fontSize = 30.sp, fontFamily = Hand)
            Text(
                "The copy leaves the vault: anyone who opens the folder you save it in can see it, and so can other apps. " +
                    "Type your secret code to save it.",
                color = Palette.TextDim, fontSize = 15.sp,
            )
            Field(Modifier.shake(wrong), error = wrong > 0) {
                PrivateTextField(value = code, onValueChange = { code = it }, hint = "Secret code", numericSecret = true, modifier = Modifier.fillMaxWidth())
            }
            FormMessage(if (wrong > 0) "That's not the code." else null)
            PrimaryButton(if (checking) "Checking…" else "Save", Modifier.fillMaxWidth(), enabled = !checking && SecretCode.isValid(code)) {
                checking = true
                scope.launch {
                    val right = checkCode(code)
                    checking = false
                    if (right) {
                        onRightCode()
                    } else {
                        wrong++
                        code = ""
                    }
                }
            }
            SecondaryButton("Cancel", Modifier.fillMaxWidth(), onClick = onDismiss)
        }
    }
}

/**
 * Shown in place of the message field while recording: a pulsing dot, the time, a live level meter,
 * a bin to throw it away and a button to send it. Sends itself at the two-minute limit.
 */
@Composable
internal fun RecordingBar(recorder: VoiceRecorder, onCancel: () -> Unit, onSend: () -> Unit) {
    val level by recorder.level.collectAsState()
    var elapsed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(recorder) {
        while (true) {
            elapsed = recorder.elapsedMs
            if (elapsed >= VoiceRecorder.MAX_MS || recorder.limitReached) {
                onSend()
                break
            }
            delay(100)
        }
    }
    val pulse by rememberInfiniteTransition(label = "rec").animateFloat(0.35f, 1f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "dot")
    // The meter remembers the last few levels and scrolls, like a live waveform.
    val history = remember { ArrayDeque<Float>() }
    LaunchedEffect(level) {
        history.addLast(level)
        while (history.size > 28) history.removeFirst()
    }
    val sendInk = rememberInk()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 14.dp),
    ) {
        RoundIcon(AppIcons.Trash, "Discard", size = 48.dp, tint = Palette.Danger, onClick = onCancel)
        Spacer(Modifier.width(9.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .inkShape(Palette.PlumHigh, InkCream, null, 24.dp, seed = 41)
                .padding(horizontal = 16.dp),
        ) {
            Box(Modifier.size(10.dp).graphicsLayer { alpha = pulse }.clip(CircleShape).background(Palette.Danger))
            Text(clock(elapsed), color = Palette.Text, fontSize = 20.sp, fontFamily = Hand)
            Canvas(Modifier.weight(1f).height(26.dp)) {
                val values = history.toList()
                val gap = 3.dp.toPx()
                val w = 3.dp.toPx()
                values.asReversed().forEachIndexed { i, v ->
                    val x = size.width - (i + 1) * (w + gap) + w / 2
                    if (x < 0) return@forEachIndexed
                    val h = (0.12f + 0.88f * v) * (size.height - w)
                    drawLine(Palette.Rose, Offset(x, (size.height - h) / 2), Offset(x, (size.height + h) / 2), strokeWidth = w, cap = StrokeCap.Round)
                }
            }
        }
        Spacer(Modifier.width(9.dp))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(48.dp).press(ink = sendInk, onClick = onSend).inkShape(Palette.Rose, InkCream, sendInk, 24.dp, seed = 42),
        ) { InkIcon(InkIcons.Send, Palette.Ink, sendInk, size = 27.dp, width = 2.4f) }
    }
}

internal fun clock(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(seconds / 60, seconds % 60)
}
