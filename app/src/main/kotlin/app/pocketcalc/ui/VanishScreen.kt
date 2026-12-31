package app.pocketcalc.ui

import app.pocketcalc.ui.theme.rise
import androidx.compose.animation.core.EaseInOut
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.chat.Messenger
import app.pocketcalc.chat.VanishMessage
import app.pocketcalc.chat.VanishRoom
import app.pocketcalc.media.Photos
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.InkCream
import app.pocketcalc.ui.theme.Looks
import app.pocketcalc.ui.theme.mix
import app.pocketcalc.ui.theme.LocalCalm
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.RoundIcon
import app.pocketcalc.ui.theme.ScreenTitle
import app.pocketcalc.ui.theme.inkShape
import app.pocketcalc.ui.theme.press
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The look's own dark, darker still. (A light look hands over to its dark pair in here: Looks.lightsOut.)
private val Dark get() = if (Looks.now.id == 0) Color(0xFF17101C) else mix(Palette.Night, Color.Black, 0.42f)
private val Haze get() = if (Looks.now.id == 0) Color(0xFF2E2338) else mix(Palette.Glass, Color.Black, 0.2f)
/** The last moments of a message: it crumbles into dust. */
private const val DUST_MS = 900L

/**
 * Disappearing mode: its own dark room beside the chat. Everything in it lives in memory only ([VanishRoom]): nothing
 * here is stored, copied, quoted, hearted, or shown to the pet. A message's time starts when it's read, and then it
 * crumbles into dust on both phones.
 */
@Composable
internal fun VanishScreen(chat: Messenger, partner: String, online: Boolean, onLeave: () -> Unit) {
    // The lights go off when you come in, and on again when you leave.
    DisposableEffect(Unit) {
        Looks.lightsOut()
        onDispose { Looks.lightsOn() }
    }
    val room = chat.vanish
    val messages by room.messages.collectAsState()
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    // Plain remember: what's typed here isn't kept over a lock, unlike the chat's draft.
    var draft by remember { mutableStateOf("") }
    var seconds by remember { mutableIntStateOf(room.seconds) }
    var shooting by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val able by produceState(true, online) {
        while (true) {
            value = withContext(Dispatchers.IO) { runCatching { chat.partnerCanVanish }.getOrDefault(false) }
            delay(3_000)
        }
    }
    BackHandler(onBack = onLeave)
    LaunchedEffect(messages.lastOrNull()?.id) { if (messages.isNotEmpty()) list.animateScrollToItem(0) }
    // Read means really on screen for a moment: not a bubble the list lays out ahead, just off the edge. Only then does
    // its time start.
    val unread by rememberUpdatedState(messages.filter { !it.fromMe && it.goesAt == null }.mapTo(HashSet()) { it.id })
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.map { it.key } to unread }.collectLatest { (shown, waiting) ->
            val seen = shown.filterIsInstance<String>().filter { it in waiting }
            if (seen.isEmpty()) return@collectLatest
            delay(500)
            withContext(Dispatchers.IO) { seen.forEach { chat.vanishRead(it) } }
        }
    }

    fun send(body: String, photo: app.pocketcalc.media.PreparedPhoto? = null) {
        problem = null
        scope.launch {
            val sent = withContext(Dispatchers.IO) { runCatching { chat.sendVanishing(body, photo) }.isSuccess }
            if (!sent) problem = "Couldn't send that. Try again."
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Dark)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom + WindowInsetsSides.Top)),
    ) {
        ScreenTitle("Disappearing", onBack = onLeave)
        Text(
            if (able) "Never saved: not on this phone, not on $partner's. Your pet can't read it."
            else "$partner's app can't do this yet. It needs this version, and to have been online once since.",
            color = if (able) Palette.TextFaint else Palette.ButterLine, fontSize = 13.sp, modifier = Modifier.rise(1).padding(horizontal = 24.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.rise(2).padding(horizontal = 24.dp, vertical = 12.dp)) {
            for (choice in VanishRoom.CHOICES) {
                val chosen = choice == seconds
                Text(
                    label(choice),
                    color = if (chosen) Palette.Ink else Palette.TextDim,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .press {
                            seconds = choice
                            room.seconds = choice
                        }
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (chosen) Palette.Violet else Haze)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (messages.isEmpty()) {
                Text(
                    "Say something.\nIt's gone ${label(seconds)} after it's read.",
                    color = Palette.TextFaint, fontSize = 17.sp, lineHeight = 25.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).rise(3),
                )
            }
            LazyColumn(
                state = list, reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(messages.asReversed(), key = { it.id }) { message ->
                    VanishBubble(message, Modifier.animateItem(fadeInSpec = tween(220), placementSpec = tween(300, easing = EaseInOut), fadeOutSpec = tween(80))) {
                        viewing = message.id
                    }
                }
            }
        }
        problem?.let { Text(it, color = Palette.Danger, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 24.dp)) }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().rise(4).padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 16.dp).alpha(if (able) 1f else 0.5f),
        ) {
            RoundIcon(AppIcons.Photo, "Take a disappearing photo", size = 48.dp) { if (able) shooting = true }
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier.weight(1f).height(48.dp).inkShape(Haze, InkCream, null, 24.dp, seed = 91),
            ) {
                PrivateTextField(
                    value = draft, onValueChange = { draft = it }, hint = "Say it, then it's gone", enabled = able, textSizeSp = 17f,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
            RoundIcon(AppIcons.Send, "Send disappearing message", size = 48.dp, tint = if (draft.isBlank()) Palette.TextFaint else Palette.Violet) {
                val text = draft.trim()
                if (able && text.isNotEmpty()) {
                    draft = ""
                    send(text)
                }
            }
        }
    }
    if (shooting) {
        InAppCamera(onClose = { shooting = false }) { photo ->
            shooting = false
            send("", photo)
        }
    }
    // Gone while you look at it: the viewer closes too.
    messages.firstOrNull { it.id == viewing && it.photo != null }?.let { message ->
        val image = rememberVanishPhoto(message, 2_048)
        FullScreenDialog(onDismiss = { viewing = null }) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                if (image != null) Image(image, "Disappearing photo", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                RoundIcon(AppIcons.Close, "Close", size = 46.dp, modifier = Modifier.safeDrawingPadding().padding(12.dp).align(Alignment.TopStart)) { viewing = null }
            }
        }
    }
}

private fun label(seconds: Int): String = when {
    seconds < 60 -> "$seconds s"
    seconds < 3_600 -> "${seconds / 60} min"
    else -> "${seconds / 3_600} h"
}

@Composable
private fun rememberVanishPhoto(message: VanishMessage, edge: Int): ImageBitmap? {
    val image by produceState<ImageBitmap?>(null, message.id) {
        value = withContext(Dispatchers.Default) { message.photo?.let { Photos.decode(it, edge) } }
    }
    return image
}

/** One message: its time left as a closing ring once it's read, and dust at the very end. */
@Composable
private fun VanishBubble(message: VanishMessage, modifier: Modifier, onOpen: () -> Unit) {
    val calm = LocalCalm.current
    val goesAt = message.goesAt
    var left by remember(goesAt) { mutableFloatStateOf(if (goesAt == null) 1f else (goesAt - SystemClock.elapsedRealtime()) / (message.seconds * 1_000f)) }
    var dust by remember(goesAt) { mutableFloatStateOf(0f) }
    if (goesAt != null) {
        LaunchedEffect(goesAt) {
            while (true) {
                val ms = goesAt - SystemClock.elapsedRealtime()
                left = (ms / (message.seconds * 1_000f)).coerceIn(0f, 1f)
                dust = (1f - ms / DUST_MS.toFloat()).coerceIn(0f, 1f)
                if (ms <= 0) break
                delay(if (ms < DUST_MS + 60) 16 else 60)
            }
        }
    }
    val arrive by animateFloatAsState(1f, tween(200, easing = EaseOut), label = "arrive")
    val mine = message.fromMe
    val fill = if (mine) Palette.Violet else Haze
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp, if (mine) Alignment.End else Alignment.Start),
        modifier = modifier.fillMaxWidth().alpha(arrive),
    ) {
        if (mine) Countdown(message, left)
        Box(
            Modifier
                .widthIn(max = 270.dp)
                .drawWithContent {
                    if (dust < 1f) drawContent()
                    if (!calm && dust > 0f) crumble(dust, message.id.hashCode())
                }
                .graphicsLayer { alpha = if (calm) 1f else 1f - dust }
                .clip(RoundedCornerShape(20.dp))
                .background(fill),
        ) {
            if (message.photo != null) {
                val image = rememberVanishPhoto(message, 720)
                Box(Modifier.size(width = 220.dp, height = 220.dp / Photos.aspect(message.width, message.height)).press(enabled = image != null, onClick = onOpen)) {
                    if (image != null) Image(image, "Disappearing photo", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().aspectRatio(Photos.aspect(message.width, message.height)))
                }
            } else {
                Text(message.body, color = if (mine) Palette.Ink else Palette.Text, fontSize = 17.sp, lineHeight = 23.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
            }
        }
        if (!mine) Countdown(message, left)
    }
}

/** Before it's read: how far it got. After: the seconds left, in a ring that closes. */
@Composable
private fun Countdown(message: VanishMessage, left: Float) {
    if (message.goesAt == null) {
        if (message.fromMe) {
            Text(if (message.state == VanishMessage.State.WAITING) "waiting" else "not read yet", color = Palette.TextFaint, fontSize = 12.sp)
        }
        return
    }
    val seconds = ceil(left * message.seconds).toInt()
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(32.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = Stroke(2.4f * density, cap = StrokeCap.Round)
            val inset = 3f * density
            val box = Size(size.width - inset * 2, size.height - inset * 2)
            drawArc(Haze, 0f, 360f, false, Offset(inset, inset), box, style = stroke)
            drawArc(if (seconds <= 5) Palette.Danger else Palette.Violet, -90f, 360f * left, false, Offset(inset, inset), box, style = stroke)
        }
        Text(if (seconds >= 60) "${(seconds + 59) / 60}m" else "$seconds", color = Palette.TextDim, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

/** The bubble breaks into grains that drift off, up and to the side, the right edge first. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.crumble(p: Float, seed: Int) {
    val random = Random(seed)
    repeat(110) { i ->
        val x = random.nextFloat()
        val y = random.nextFloat()
        val far = 20f + random.nextFloat() * 60f
        val r = (1.2f + random.nextFloat() * 2.4f) * density
        val phase = random.nextFloat() * 6.28f
        val t = ((p - (1 - x) * 0.35f) / 0.65f).coerceIn(0f, 1f)
        if (t <= 0f || t >= 1f) return@repeat
        val at = Offset(x * size.width + far * t * density + sin(phase + t * 6f) * 6f * density, y * size.height - far * t * t * density)
        drawCircle(if (i % 3 == 0) InkCream else Palette.Violet, r * (1 - t * 0.6f), at, alpha = 1 - t)
    }
}
