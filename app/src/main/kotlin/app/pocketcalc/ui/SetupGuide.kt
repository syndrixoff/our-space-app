package app.pocketcalc.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.pocketcalc.pet.Anim
import app.pocketcalc.pet.BunnyFace
import app.pocketcalc.pet.BunnyMotion
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.GlowBackground
import app.pocketcalc.ui.theme.LocalCalm
import app.pocketcalc.ui.theme.LocalGuided
import app.pocketcalc.ui.theme.Palette
import kotlinx.coroutines.delay

/** Null outside the setup: the same screens are used from Settings too, without her. */
internal val LocalGuide = staticCompositionLocalOf<Guide?> { null }

/**
 * Mochi showing someone through the setup. She stands above every step, covers her eyes while a secret is typed and is
 * glad when it matches. Nothing typed ever reaches her: the steps only tell her that something is.
 */
@Stable
internal class Guide {
    enum class Room { WELCOME, STEP, SMALL, NONE }

    val motion = BunnyMotion()
    val body = Mochi3DState().also { it.actor.pose = motion.pose }

    /** How much of the page she has. */
    var room by mutableStateOf(Room.WELCOME)
    /** How far the setup is, 0 to 1. */
    var progress by mutableFloatStateOf(0f)
    /** What she says beside her head, for a moment. */
    var says by mutableStateOf<String?>(null)
        private set
    internal var saidAt by mutableIntStateOf(0)
        private set

    fun say(words: String?) {
        says = words
        saidAt++
        if (words != null) motion.talk(words.length * 45)
    }

    fun play(anim: Anim) = body.play(anim, motion)

    fun feel(face: BunnyFace) = motion.feel(face)

    /** Paws over her eyes, for as long as [on]. */
    fun lookAway(on: Boolean) {
        if (on == motion.coveringEyes) return
        if (on) body.actor.stopClip()
        motion.coveringEyes = on
        body.wake()
    }

    /** A key was pressed: an ear twitches at the sound. */
    fun heard() {
        body.actor.flickEar(right = ear, strength = 0.35f)
        ear = !ear
        body.wake(600)
    }

    private var ear = false
}

/** The setup's page: Mochi at the top, the step under her, and how far along it is. */
@Composable
internal fun GuidedSetup(guide: Guide, content: @Composable () -> Unit) {
    val calm = LocalCalm.current
    val density = LocalDensity.current
    // She comes up from behind the "=" key that opened this: 0 hidden, 1 standing.
    val up = remember { Animatable(if (calm) 1f else 0f) }
    val key = remember { Animatable(if (calm) 0f else 1f) }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(calm) {
        guide.motion.still = calm
        if (calm) return@LaunchedEffect
        // Her 3D body takes a moment to load. Past that, she comes in her drawn one.
        var waited = 0
        while (!guide.body.ready && guide.body.failed == null && waited < 2_500) {
            delay(50)
            waited += 50
        }
        guide.motion.showFace(BunnyFace.EXCITED, 1_600)
        guide.body.wake(3_000)
        up.animateTo(1f, tween(620, easing = EaseOut))
        guide.play(Anim.WAVE)
    }
    LaunchedEffect(guide.room) { if (guide.room != Guide.Room.WELCOME) key.animateTo(0f, tween(320, easing = EaseInOut)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(guide, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var last = -1L
            while (true) {
                val now = withFrameNanos { it }
                if (last >= 0) guide.motion.advance(((now - last) / 1e9f).coerceAtMost(0.05f))
                if (guide.motion.busy) guide.body.wake(300)
                last = now
                frame = now
            }
        }
    }
    LaunchedEffect(guide.saidAt) {
        if (guide.says != null) {
            delay(2_600)
            guide.say(null)
        }
    }
    GlowBackground {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val typing = WindowInsets.ime.getBottom(density) > 0
            val bar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            val wanted = when {
                guide.room == Guide.Room.NONE -> 0.dp
                guide.room == Guide.Room.SMALL || typing -> minOf(maxHeight * 0.18f, 152.dp)
                guide.room == Guide.Room.WELCOME -> maxHeight * 0.56f
                else -> maxHeight * 0.36f
            }
            val stage by animateDpAsState(wanted + bar, tween(300, easing = EaseInOut), label = "stage")
            // One colour behind her that melts into the page.
            val glow = Palette.Rose
            Canvas(Modifier.fillMaxSize()) {
                val h = stage.toPx() * 1.25f
                drawRect(Brush.verticalGradient(0f to glow.copy(alpha = 0.55f), 0.55f to glow.copy(alpha = 0.22f), 1f to Color.Transparent, endY = h), size = Size(size.width, h))
                drawCircle(
                    Brush.radialGradient(listOf(Palette.Butter.copy(alpha = 0.30f), Color.Transparent), Offset(size.width / 2, stage.toPx() * 0.62f), stage.toPx() * 0.62f),
                    stage.toPx() * 0.62f, Offset(size.width / 2, stage.toPx() * 0.62f),
                )
            }
            if (guide.room != Guide.Room.NONE) {
                val in3d = guide.body.failed == null
                Canvas(Modifier.fillMaxSize()) {
                    frame
                    val feet = stage.toPx() - 20.dp.toPx() * (1f - key.value) - 76.dp.toPx() * key.value
                    val tall = (feet - bar.toPx()) * 0.82f
                    val sunk = (1f - up.value) * tall * 1.15f
                    guide.body.groundX = size.width / 2f
                    guide.body.groundY = feet + sunk
                    guide.body.height = tall * GUIDE_3D_HEIGHT
                    // Her shadow on the floor.
                    drawOval(
                        Color.Black.copy(alpha = 0.16f * up.value * (1f - key.value)),
                        Offset(size.width / 2 - tall * 0.24f, feet - tall * 0.03f), Size(tall * 0.48f, tall * 0.07f),
                    )
                }
                if (in3d) Mochi3D(guide.body, Modifier.fillMaxSize())
                if (in3d) Mochi3DEffects(guide.body, guide.motion.pose, Modifier.fillMaxSize())
                if (!guide.body.ready) {
                    // Drawn, until her 3D body is there or where it can't be.
                    PetFigure(
                        null,
                        Modifier.fillMaxWidth().height(stage).padding(top = bar + 8.dp, bottom = 8.dp)
                            .graphicsLayer { translationY = (1f - up.value) * size.height * 1.3f; alpha = if (up.value > 0f) 1f else 0f },
                        motion = guide.motion,
                    )
                }
                // The page's own colour below her feet hides what hasn't come up yet; the key stands in front of it.
                Canvas(Modifier.fillMaxSize()) { if (key.value > 0f) equalsKey(stage.toPx(), key.value, up.value) }
            }
            Column(Modifier.fillMaxSize().imePadding().navigationBarsPadding()) {
                Box(
                    Modifier.fillMaxWidth().height(stage).pointerInput(guide) {
                        detectTapGestures {
                            if (!guide.motion.coveringEyes) guide.play(listOf(Anim.WIGGLE, Anim.BLUSH, Anim.JUMP, Anim.NUZZLE).random())
                        }
                    },
                )
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    CompositionLocalProvider(LocalGuide provides guide, LocalGuided provides (guide.room != Guide.Room.NONE), content = content)
                }
            }
            if (guide.room != Guide.Room.NONE) {
                Progress(guide.progress, Modifier.align(Alignment.TopCenter).padding(top = bar + 8.dp))
                val words by rememberUpdatedState(guide.says)
                var shown by remember { mutableStateOf("") }
                words?.let { shown = it }
                AnimatedVisibility(
                    words != null, enter = fadeIn(tween(160)), exit = fadeOut(tween(200)),
                    modifier = Modifier.align(Alignment.TopEnd).offset(y = bar + (stage - bar) * 0.16f).padding(end = 16.dp),
                ) {
                    Box(Modifier.widthIn(max = 128.dp).clip(RoundedCornerShape(20.dp, 20.dp, 20.dp, 4.dp)).background(Palette.PlumHigh).padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text(shown, color = Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

/** Her height in 3D for the space she has: ears included, with room to jump. */
private const val GUIDE_3D_HEIGHT = 0.92f

/** The calculator's "=" key she comes up from behind, pressed in as she does. It sinks away once she has said hello. */
private fun DrawScope.equalsKey(floor: Float, shown: Float, up: Float) {
    val r = 56.dp.toPx()
    val wide = r * 3.4f
    val press = 8.dp.toPx() * (1f - up)
    val top = floor - 20.dp.toPx() - r * 1.5f + press + (1f - shown) * r * 2f
    val left = (size.width - wide) / 2
    val face = Palette.Rose
    // Below the key is page again, so she comes from nowhere.
    drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.5f to Palette.Night, startY = top + r * 0.7f, endY = floor + r), Offset(0f, top + r * 0.7f), Size(size.width, size.height), alpha = shown)
    drawRoundRect(lerp(face, Color.Black, 0.28f), Offset(left, top + 12.dp.toPx() - press), Size(wide, r * 1.5f), CornerRadius(r * 0.75f), alpha = shown)
    drawRoundRect(Brush.verticalGradient(listOf(lerp(face, Color.White, 0.22f), face), top, top + r * 1.5f), Offset(left, top), Size(wide, r * 1.5f), CornerRadius(r * 0.75f), alpha = shown)
    val bar = Size(r * 0.7f, 7.dp.toPx())
    for (y in listOf(-0.16f, 0.16f)) {
        drawRoundRect(Palette.OnRose, Offset(size.width / 2 - bar.width / 2, top + r * (0.75f + y) - bar.height / 2), bar, CornerRadius(bar.height), alpha = shown)
    }
}

@Composable
private fun Progress(part: Float, modifier: Modifier) {
    val now by animateFloatAsState(part, tween(400, easing = EaseInOut), label = "progress")
    val here by animateFloatAsState(if (part > 0f) 1f else 0f, tween(300, easing = EaseInOut), label = "bar")
    Box(modifier.graphicsLayer { alpha = here }.size(120.dp, 4.dp).clip(CircleShape).background(Palette.Text.copy(alpha = 0.18f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(now.coerceIn(0f, 1f)).clip(CircleShape).background(Palette.Text))
    }
}

/** How strong a passphrase is, as hearts that fill: from the second on it can be used. */
@Composable
internal fun Hearts(strength: Int, words: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        repeat(4) { i ->
            val full by animateFloatAsState(if (i < strength) 1f else 0f, tween(260, easing = EaseInOut), label = "heart")
            Icon(
                AppIcons.Heart, null, tint = lerp(Palette.PlumHigh, Palette.HeartRed, full),
                modifier = Modifier.size(24.dp).graphicsLayer { scaleX = 0.8f + 0.2f * full; scaleY = scaleX },
            )
        }
        Spacer(Modifier.weight(1f))
        Text(words, color = Palette.TextDim, fontSize = 14.sp)
    }
}
