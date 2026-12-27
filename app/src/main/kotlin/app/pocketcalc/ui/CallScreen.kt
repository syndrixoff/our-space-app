package app.pocketcalc.ui

import androidx.activity.compose.BackHandler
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

/** A voice call with your partner, end-to-end encrypted over Tor. Shown whenever a call is on. */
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

    GlowBackground {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        ) {
            Spacer(Modifier.weight(0.6f))
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(260.dp)) {
                // Ripples spread from the heart while it rings; once connected, a slow glow breathes around it.
                Canvas(Modifier.fillMaxSize()) {
                    val base = 66.dp.toPx()
                    if (ringing) {
                        repeat(3) { i ->
                            val t = (time + i / 3f) % 1f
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
            Text(name ?: "Your partner", color = Palette.Text, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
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
                modifier = Modifier.padding(top = 6.dp),
            )
            if (state is CallState.Active && state.rttMs > 0) DelayChip(state.rttMs, state.direct)
            if (state is CallState.Active) trouble(state.health, name)?.let { SoundTrouble(it) }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 14.dp)) {
                Icon(AppIcons.Lock, null, tint = Palette.TextFaint, modifier = Modifier.size(14.dp))
                // A direct call doesn't go over Tor (DirectPath): don't say it does.
                Text(if (state is CallState.Active && state.direct) "  End-to-end encrypted, phone to phone" else "  End-to-end encrypted over Tor", color = Palette.TextFaint, fontSize = 13.sp)
            }
            Spacer(Modifier.weight(1f))

            when (state) {
                CallState.Ringing -> Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
                    CallButton(AppIcons.HangUp, "Decline", SolidColor(Palette.Danger)) { Calls.decline() }
                    // The answer button nudges side to side, like a phone that wants picking up (worked out per frame, in the layer only).
                    CallButton(
                        AppIcons.Phone, "Accept", SolidColor(Color(0xFF34C77B)),
                        Modifier.graphicsLayer { rotationZ = sin(time * 2 * Math.PI * 3).toFloat() * if (time % 0.5f < 0.25f) 8f else 0f },
                        onClick = onAccept,
                    )
                }
                is CallState.Active -> Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
                    CallButton(
                        if (state.muted) AppIcons.MicOff else AppIcons.Mic, if (state.muted) "Unmute" else "Mute",
                        if (state.muted) SolidColor(Color.White) else SolidColor(Palette.GlassHigh),
                        tint = if (state.muted) Palette.Night else Palette.Text,
                    ) { Calls.setMuted(!state.muted) }
                    CallButton(AppIcons.HangUp, "Hang up", SolidColor(Palette.Danger)) { Calls.hangUp() }
                    CallButton(
                        AppIcons.Speaker, if (state.speaker) "Earpiece" else "Speaker",
                        if (state.speaker) SolidColor(Color.White) else SolidColor(Palette.GlassHigh),
                        tint = if (state.speaker) Palette.Night else Palette.Text,
                    ) { Calls.setSpeaker(!state.speaker) }
                }
                is CallState.Calling, CallState.Connecting -> CallButton(AppIcons.HangUp, "Cancel", SolidColor(Palette.Danger)) { Calls.hangUp() }
                else -> Unit
            }
            Spacer(Modifier.height(24.dp))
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
            .padding(horizontal = 14.dp, vertical = 8.dp),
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
            .padding(top = 10.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Palette.Glass)
            .border(1.dp, Palette.Stroke, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 5.dp),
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
    onClick: () -> Unit,
) {
    // The label is part of the button: a thumb that lands on the word still counts.
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.press(onClick = onClick).clip(RoundedCornerShape(20.dp)).padding(8.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(74.dp).clip(CircleShape).background(background),
        ) { Icon(icon, label, tint = tint, modifier = Modifier.size(32.dp)) }
        Text(label, color = Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
    }
}
