package app.pocketcalc.ui

import app.pocketcalc.ui.theme.rise
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.core.content.ContextCompat
import app.pocketcalc.call.CallVideo
import app.pocketcalc.call.RouteState
import app.pocketcalc.ui.theme.RoundIcon
import app.pocketcalc.ui.theme.SecondaryButton
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.call.CallHealth
import app.pocketcalc.call.CallState
import app.pocketcalc.call.RecordingState
import app.pocketcalc.call.Calls
import app.pocketcalc.data.Session
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.GlowBackground
import app.pocketcalc.ui.theme.LoveGradient
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.press
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A call with your partner, end-to-end encrypted: straight between the phones, or over Tor. Shown whenever a call is on. */
@Composable
fun CallScreen(state: CallState, onAccept: () -> Unit) {
    // Back doesn't end a call by accident; the buttons do.
    BackHandler {}
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    val name by produceState<String?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { Session.running()?.partnerName() }.getOrNull()?.takeIf { it.isNotBlank() } }
    }
    val ringing = state == CallState.Ringing || state is CallState.Calling || state == CallState.Connecting
    val time by rememberInfiniteTransition(label = "call").animateFloat(
        0f, 1f, infiniteRepeatable(tween(2_400, easing = LinearEasing)), label = "t",
    )

    val context = LocalContext.current
    var cameraProblem by remember { mutableStateOf<String?>(null) }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) Calls.setCamera(true) else cameraProblem = "The camera needs your permission."
    }
    fun turnCamera(on: Boolean) {
        cameraProblem = null
        if (on && ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            askCamera.launch(Manifest.permission.CAMERA)
        } else Calls.setCamera(on)
    }
    val video = Calls.video
    if (state is CallState.Active && (state.myCamera || state.theirCamera) && video != null) {
        VideoCall(state, video, name ?: "Your partner", clock(now - state.since), cameraProblem, ::turnCamera) { cameraProblem = "This camera won't open." }
        return
    }

    GlowBackground {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        ) {
            Spacer(Modifier.weight(0.6f))
            Box(contentAlignment = Alignment.Center, modifier = Modifier.rise(0).size(if ((state as? CallState.Active)?.let { it.route == RouteState.ASKED || it.recording == RecordingState.ASKED } == true) 140.dp else 260.dp)) {
                // Ripples spread from the heart while it rings; once connected, a slow glow breathes around it.
                Canvas(Modifier.fillMaxSize()) {
                    val base = 66.dp.toPx()
                    if (ringing) {
                        repeat(3) { i ->
                            val t = EaseOut.transform((time + i / 3f) % 1f)
                            drawCircle(Palette.Rose.copy(alpha = (1f - t) * 0.45f), radius = base + t * (size.minDimension / 2 - base), style = Stroke(2.dp.toPx()))
                        }
                    } else if (state is CallState.Active) {
                        val breathe = (sin(time * 2 * Math.PI) * 0.5 + 0.5).toFloat()
                        drawCircle(
                            Brush.radialGradient(listOf(Palette.Violet.copy(alpha = 0.35f), Color.Transparent), center, base * 1.9f),
                            radius = base * (1.6f + 0.15f * breathe),
                        )
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(132.dp).clip(CircleShape).background(LoveGradient),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(122.dp).clip(CircleShape).background(Palette.PlumHigh)) {
                        Logo(Modifier.size(64.dp))
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Text(name ?: "Your partner", color = Palette.Text, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center, modifier = Modifier.rise(1))
            Text(
                when (state) {
                    // "Ringing" only once their phone really has the call: until then, it's still on its way.
                    is CallState.Calling -> if (state.reached) "Ringing…" else "Calling…"
                    CallState.Ringing -> "Incoming call"
                    CallState.Connecting -> "Connecting securely…"
                    is CallState.Active -> clock(now - state.since)
                    is CallState.Ended -> state.reason
                    CallState.Idle -> ""
                },
                color = Palette.TextDim,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.rise(2).padding(top = 8.dp),
            )
            if (state is CallState.Active && state.rttMs > 0) DelayChip(state.rttMs, state.direct)
            if (state is CallState.Active) Spacer(Modifier.height(12.dp))
            if (state is CallState.Active) RoutePart(state.route, name ?: "your partner")
            cameraProblem?.let { SoundTrouble(it) }
            if (state is CallState.Active) RecordingSign(state.recording, name ?: "your partner", Modifier.padding(top = 16.dp))
            if (state is CallState.Active && state.recording == RecordingState.ASKED) RecordingQuestion(name ?: "your partner", Modifier.padding(top = 16.dp))
            if (state is CallState.Active) trouble(state.health, name)?.let { SoundTrouble(it) }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.rise(3).padding(top = 16.dp)) {
                Icon(AppIcons.Lock, null, tint = Palette.TextFaint, modifier = Modifier.size(14.dp))
                // A direct call doesn't go over Tor (DirectPath): don't say it does.
                Text(if (state is CallState.Active && state.direct) "  End-to-end encrypted, phone to phone, not over Tor" else "  End-to-end encrypted, over Tor", color = Palette.TextFaint, fontSize = 13.sp)
            }
            Spacer(Modifier.weight(1f))

            when (state) {
                CallState.Ringing -> Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
                    CallButton(AppIcons.HangUp, "Decline", SolidColor(HangUpRed)) { Calls.decline() }
                    // The answer button nudges side to side, like a phone that wants picking up (worked out per frame, in the layer only).
                    CallButton(
                        AppIcons.Phone, "Accept", SolidColor(Color(0xFF1B7F4B)),
                        Modifier.graphicsLayer { rotationZ = sin(time * 2 * Math.PI * 3).toFloat() * if (time % 0.5f < 0.25f) 8f else 0f },
                        onClick = onAccept,
                    )
                }
                is CallState.Active -> CallControls(state, onCamera = ::turnCamera)
                is CallState.Calling, CallState.Connecting -> CallButton(AppIcons.HangUp, "Cancel", SolidColor(HangUpRed)) { Calls.hangUp() }
                else -> Unit
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** The buttons of a call that's on. */
@Composable
private fun CallControls(state: CallState.Active, onCamera: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    fun lit(on: Boolean) = if (on) SolidColor(Palette.Bright) else SolidColor(Palette.PlumHigh)
    fun ink(on: Boolean) = if (on) Palette.Night else Palette.Text
    Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = modifier.fillMaxWidth()) {
        CallButton(if (state.muted) AppIcons.MicOff else AppIcons.Mic, if (state.muted) "Unmute" else "Mute", lit(state.muted), tint = ink(state.muted), size = 56.dp) { Calls.setMuted(!state.muted) }
        // An older version of the app on their phone can't show pictures.
        if (state.canVideo) CallButton(AppIcons.Camera, "Video", lit(state.myCamera), tint = ink(state.myCamera), size = 56.dp) { onCamera(!state.myCamera) }
        CallButton(AppIcons.Speaker, "Speaker", lit(state.speaker), tint = ink(state.speaker), size = 56.dp) { Calls.setSpeaker(!state.speaker) }
        // Only asks: nothing is recorded before they say yes. Lit from the asking on, and then it takes it back or stops it.
        val taping = state.recording == RecordingState.ASKING || state.recording == RecordingState.ON
        CallButton(AppIcons.Record, if (state.recording == RecordingState.ON) "Stop" else "Record", lit(taping), tint = if (taping) HangUpRed else Palette.Text, size = 56.dp) {
            when (state.recording) {
                RecordingState.NONE -> Calls.askToRecord()
                RecordingState.ASKING, RecordingState.ON -> Calls.stopRecording()
                // Their question is on the screen: that is what to answer.
                RecordingState.ASKED -> Unit
            }
        }
        CallButton(AppIcons.HangUp, "Hang up", SolidColor(HangUpRed), size = 56.dp) { Calls.hangUp() }
    }
}

/**
 * A call with pictures: theirs as big as fits, yours in its corner. Words, questions and buttons have rooms of their own above
 * and below, so nothing lies over the picture; it gives way while a question is open.
 */
@Composable
private fun VideoCall(
    state: CallState.Active, video: CallVideo, name: String, time: String, problem: String?, onCamera: (Boolean) -> Unit, onCameraProblem: () -> Unit,
) {
    var front by remember { mutableStateOf(true) }
    StayLit()
    GlowBackground(calm = true) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                Text(name, color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                Text(time + if (state.direct) " · direct, not over Tor" else " · over Tor", color = Palette.TextDim, fontSize = 14.sp)
                if (!state.direct) Text("Pictures over Tor are small and may stutter.", color = Palette.TextDim, fontSize = 13.sp)
                RecordingSign(state.recording, name, Modifier.padding(top = 8.dp))
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (state.theirCamera) {
                    TheirPicture(video, Modifier.align(Alignment.Center).aspectRatio(state.theirShape.takeIf { it > 0f } ?: 0.75f).clip(RoundedCornerShape(24.dp)))
                    if (state.theirShape == 0f) Text("Waiting for $name's picture…", color = Palette.Text, fontSize = 16.sp, modifier = Modifier.align(Alignment.Center))
                } else {
                    Text("${name.replaceFirstChar { it.uppercase() }}'s camera is off.", color = Palette.TextDim, fontSize = 16.sp, modifier = Modifier.align(Alignment.Center))
                }
                if (state.myCamera) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
                    ) {
                        MyPicture(video, front, Modifier.size(80.dp, 104.dp).clip(RoundedCornerShape(16.dp)), onCameraProblem)
                        RoundIcon(AppIcons.Swap, "Switch camera", size = 44.dp) { front = !front }
                    }
                }
            }
            RoutePart(state.route, name)
            if (state.recording == RecordingState.ASKED) RecordingQuestion(name)
            (problem ?: trouble(state.health, name))?.let { SoundTrouble(it) }
            CallControls(state, onCamera)
        }
    }
}

/** Direct or Tor, when the two of you chose differently: only the one on Tor is asked, and doing nothing means Tor. */
@Composable
private fun RoutePart(route: RouteState, name: String) {
    val they = name.replaceFirstChar { it.uppercase() }
    val said = when (route) {
        RouteState.WAITING -> "$they uses Tor for calls, so this one does too. They can switch to direct."
        RouteState.REFUSED -> "$they is staying on Tor for this call."
        else -> null
    }
    if (said != null) Text(said, color = Palette.TextDim, fontSize = 14.sp, textAlign = TextAlign.Center)
    if (route == RouteState.STAYED) {
        Text(
            "On Tor. Go direct instead", color = Palette.TextDim, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.press { Calls.goDirect(true) }.padding(12.dp),
        )
    }
    if (route == RouteState.ASKED) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "$they calls directly, and you use Tor. Direct is clearer, but shows $name's phone your internet address. For this call only.",
                color = Palette.Text, fontSize = 15.sp, textAlign = TextAlign.Center,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SecondaryButton("Stay on Tor") { Calls.goDirect(false) }
                SecondaryButton("Go direct") { Calls.goDirect(true) }
            }
        }
    }
}

/** Dark enough for its white icon in every look, where the looks' own red for words isn't. */
private val HangUpRed = Color(0xFFC42F3E)

/** That the call is being recorded, or that you asked for it: on both phones, for as long as it's so. */
@Composable
private fun RecordingSign(recording: RecordingState, name: String, modifier: Modifier = Modifier) {
    if (recording == RecordingState.ASKING) Text("Asking $name to record…", color = Palette.TextDim, fontSize = 14.sp, modifier = modifier)
    if (recording == RecordingState.ON) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = modifier.clip(RoundedCornerShape(12.dp)).background(Palette.Danger.copy(alpha = 0.22f)).padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(Palette.Danger))
            Spacer(Modifier.width(8.dp))
            Text("Recording. Mochi is listening.", color = Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** They want to record this call: it says what is kept, and only a yes starts it. */
@Composable
private fun RecordingQuestion(name: String, modifier: Modifier = Modifier) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp), modifier = modifier.padding(4.dp)) {
        Text(
            "${name.replaceFirstChar { it.uppercase() }} asks to record this call. The sound and a written copy would be kept on both phones, never the video, and Mochi may remember it. Either of you can stop it or delete it later.",
            color = Palette.Text, fontSize = 15.sp, textAlign = TextAlign.Center,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SecondaryButton("No") { Calls.answerRecording(false) }
            SecondaryButton("Record") { Calls.answerRecording(true) }
        }
    }
}

/**
 * Why there's no sound, when there isn't: this phone's own trouble first (you can fix that one), then theirs, then the
 * line. A phone whose sound system broke stays that way until it restarts (seen on a vivo after a SIM call).
 */
private fun trouble(health: CallHealth, name: String?): String? {
    val them = name ?: "your partner"
    val atStart = them.replaceFirstChar { it.uppercase() }
    return when {
        !health.myMic -> "Your microphone isn't working, so $them can't hear you. If this keeps up, restart your phone."
        !health.mySpeaker -> "Your phone can't play sound right now. If this keeps up, restart your phone."
        !health.theirMic -> "$atStart's microphone isn't working, so you can't hear them."
        !health.theirSpeaker -> "$atStart's phone can't play sound right now, so they can't hear you."
        !health.hearing -> "The connection is stuck. Waiting for $them's voice…"
        else -> null
    }
}

@Composable
private fun SoundTrouble(text: String) {
    Text(
        text,
        color = Palette.Text,
        fontSize = 14.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .padding(top = 12.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Palette.Danger.copy(alpha = 0.22f))
            .border(1.dp, Palette.Danger.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** How far behind real time your partner's voice is: green is easy talking, amber needs a little patience. */
@Composable
private fun DelayChip(rttMs: Int, direct: Boolean) {
    val seconds = (rttMs / 2 + 80) / 1000f
    val color = when {
        seconds < 0.8f -> Palette.Mint
        seconds < 1.5f -> Palette.Peach
        else -> Palette.Danger
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(top = 12.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Palette.Glass)
            .border(1.dp, Palette.Stroke, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text("  Delay about %.1f s".format(seconds) + if (direct) " · direct" else " · via Tor", color = Palette.TextDim, fontSize = 13.sp)
    }
}

@Composable
private fun CallButton(
    icon: ImageVector,
    label: String,
    background: Brush,
    modifier: Modifier = Modifier,
    tint: Color = Color.White,
    size: Dp = 74.dp,
    onClick: () -> Unit,
) {
    // The label is part of the button: a thumb that lands on the word still counts.
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.press(onClick = onClick).clip(RoundedCornerShape(20.dp)).padding(horizontal = 4.dp, vertical = 8.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(size).clip(CircleShape).background(background),
        ) { Icon(icon, label, tint = tint, modifier = Modifier.size(32.dp)) }
        Text(label, color = Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
    }
}
