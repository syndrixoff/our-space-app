package app.pocketcalc.ui

import app.pocketcalc.ui.theme.fadingScroll
import app.pocketcalc.ui.theme.PlaceholderPet
import app.pocketcalc.ui.theme.Placeholder
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.EaseOut
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import app.pocketcalc.pet.LocalTone
import app.pocketcalc.pet.PlayGuard
import app.pocketcalc.pet.Tone
import app.pocketcalc.pet.ToneTurn
import app.pocketcalc.pet.ChatReaction
import app.pocketcalc.pet.ChatWatch
import app.pocketcalc.pet.PetTransitions
import app.pocketcalc.pet.Heard
import app.pocketcalc.pet.SosCalm
import app.pocketcalc.pet.PetModelHost
import app.pocketcalc.pet.BrainDownload
import app.pocketcalc.pet.BrainState
import androidx.compose.runtime.collectAsState
import app.pocketcalc.pet.PetPrompt
import app.pocketcalc.pet.PetTalk
import app.pocketcalc.ui.theme.press
import app.pocketcalc.pet.Daylight
import app.pocketcalc.ui.theme.Hand
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.StrokeCap
import app.pocketcalc.ui.theme.HeartLayer
import app.pocketcalc.ui.theme.Key
import app.pocketcalc.ui.theme.Wobble
import app.pocketcalc.ui.theme.inkSheet
import app.pocketcalc.ui.theme.moved
import app.pocketcalc.ui.theme.rememberFountain
import app.pocketcalc.ui.theme.rememberMoves
import app.pocketcalc.ui.theme.wobblyPath
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import app.pocketcalc.ui.theme.InkIcon
import app.pocketcalc.ui.theme.InkIcons
import app.pocketcalc.ui.theme.LocalCalm
import app.pocketcalc.ui.theme.inkShape
import app.pocketcalc.ui.theme.rememberInk
import app.pocketcalc.ui.theme.rememberRise
import app.pocketcalc.ui.theme.rise
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import app.pocketcalc.ui.theme.Palette
import androidx.compose.animation.core.animateFloatAsState
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.Job
import app.pocketcalc.pet.BunnyPart
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import android.view.HapticFeedbackConstants
import android.os.SystemClock
import android.os.Build
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.window.Dialog
import app.pocketcalc.chat.Messenger
import app.pocketcalc.data.Session
import app.pocketcalc.pet.Anim
import app.pocketcalc.pet.By
import app.pocketcalc.pet.Care
import app.pocketcalc.pet.Eyes
import app.pocketcalc.pet.Mood
import app.pocketcalc.pet.Mouth
import app.pocketcalc.pet.Names
import app.pocketcalc.pet.PetKeeper
import app.pocketcalc.pet.Hidden
import app.pocketcalc.pet.HiddenNote
import app.pocketcalc.pet.Keepsake
import app.pocketcalc.pet.PetNotes
import app.pocketcalc.pet.PetWhims
import app.pocketcalc.pet.Prompted
import app.pocketcalc.pet.PetVoice
import app.pocketcalc.pet.PetCue
import app.pocketcalc.pet.PetLogic
import app.pocketcalc.pet.PetState
import app.pocketcalc.pet.Pose
import app.pocketcalc.pet.RuleBrain
import app.pocketcalc.pet.Species
import app.pocketcalc.pet.Bunny
import app.pocketcalc.pet.BunnyFace
import app.pocketcalc.pet.BunnyMotion
import app.pocketcalc.pet.BunnyPose
import app.pocketcalc.pet.drawPet
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Card get() = Palette.Glass
private const val DOUBLE_TAP_MS = 320L
/** Her words appear this fast, one character at a time (her mouth moves meanwhile). */
private const val TYPE_MS = 35L
/** How many of the latest messages are read for the chat's mood (only the last hour of them counts). */
private const val CHAT_MOOD_MESSAGES = 80

/** SpeechBubble's lines that aren't her words: the thinking dots, and the hint at something hidden. */
private const val THINKING_LINE = -1
private const val HINT_LINE = -2
/** Wobbles round the bubble's outline. */
private const val WOBBLES = 48

/** Still no words this long after an event while the brain is writing: thinking dots in her bubble. */
private const val THINKING_AFTER_MS = 300L
/** Her screen's frame pacing: 60 a second while something's happening, 30 while she's idle (a little slack each). */
private const val BUSY_FRAME_NS = 14_700_000L
private const val IDLE_FRAME_NS = 31_000_000L
/** The 3D Mochi's height (feet to ear tips) as a share of the 2D art's height, so the two match. */
private const val MOCHI_3D_HEIGHT = 0.88f

/** A floating emoji (heart, Zzz, food…) in pet-area pixels, measured once when it's made. */
private class Floater(val text: TextLayoutResult, val from: Offset, val to: Offset, val born: Long, val life: Long)

/**
 * The pet you raise together. Everything it does is drawn live, so it can react the instant you
 * touch it: eyes follow your finger, a poke squishes it, a double tap makes it jump, holding hugs it
 * and stroking it pets it. Feeding, playing, hugging and petting are shared with your partner, whose
 * pet reacts too, live if you're both looking.
 */
@Composable
fun PetScreen(onBack: () -> Unit, onSettings: () -> Unit, onTalk: (() -> Unit)? = null) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }
    // Her move for each event comes from the built-in lines at once; her words from the AI brain (PetTalk), or
    // built-in lines when it's slow, missing or failing.
    val brain: PetVoice = remember { RuleBrain() }
    var talk by remember { mutableStateOf<PetTalk?>(null) }
    DisposableEffect(Unit) { onDispose { talk?.close() } }
    var bubbleShown by remember { mutableIntStateOf(Int.MAX_VALUE) }
    val bunny = remember { runCatching { Bunny.load(context) }.getOrNull() }
    var messenger by remember { mutableStateOf<Messenger?>(null) }
    var pet by remember { mutableStateOf<PetState?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var canCare by remember { mutableStateOf(false) }

    // Her body: planned moves plus springs. The other pets borrow its pose too, through one reused Pose.
    val motion = remember { BunnyMotion() }
    // The bunny in 3D (mochi.glb), acting from the same pose, when chosen in the menu (2D otherwise, until 3D is up,
    // and whenever it can't run).
    val mochi3d = remember { Mochi3DState().also { it.actor.pose = motion.pose } }
    var in3d by remember { mutableStateOf(false) }
    // Disabled until an explicit opt-in has been read from this vault.
    var noticesChat by remember { mutableStateOf(false) }
    var consentDialog by remember { mutableStateOf(false) }
    var savingConsent by remember { mutableStateOf(false) }
    var consentError by remember { mutableStateOf(false) }
    var watch by remember { mutableStateOf<ChatWatch?>(null) }
    var atmosphere by remember { mutableStateOf<String?>(null) }
    var hour by remember { mutableIntStateOf(LocalTime.now().hour) }
    fun reaction() = ChatReaction.of(if (noticesChat) atmosphere else null, SosCalm.active(),
        pet?.energy ?: 100, hour)
    // Landed after a throw: she shakes it off.
    LaunchedEffect(mochi3d) {
        mochi3d.actor.onLanded = {
            if (!reaction().quiet && !motion.still) {
                motion.showFace(BunnyFace.HAPPY, 800)
                motion.play(Anim.WIGGLE)
            }
        }
    }
    // Her unpredictability: idle activities, rare moments, when she talks.
    val whims = remember { PetWhims() }
    // Kinds of care either of you has ever given her: the first of each always gets a word.
    val careSeen = remember { HashSet<Care>() }
    val petPose = remember { Pose() }
    // "Remove animations" on: she holds still, only her face changes (BunnyMotion.still).
    val calm = LocalCalm.current
    LaunchedEffect(calm) {
        if (calm) mochi3d.actor.stopClip()
        motion.still = calm
    }
    val density = LocalDensity.current
    // Where the panel starts: the room and her feet are placed from it.
    var panelTop by remember { mutableFloatStateOf(0f) }
    var partnerName by remember { mutableStateOf<String?>(null) }
    var showingMenu by remember { mutableStateOf(false) }
    val heart = remember { heartPath() }
    val envelopeEdge = remember { Stroke(width = with(density) { 1.5.dp.toPx() }) }
    // Her carrot and ball when thrown, and hearts thrown up from her, all by physics.
    val toys = remember(density) { Toys(gravity = 2600f * density.density) }
    val fountain = rememberFountain()
    val ballClip = remember { Path() }
    val ballStripe = remember(density) { Stroke(width = with(density) { 2.5.dp.toPx() }) }
    // Where her canvas is on the screen, for throwing hearts from her.
    var canvasAt by remember { mutableStateOf(Offset.Zero) }
    // Her clock, bumped once a frame so only the pet redraws.
    var clock by remember { mutableLongStateOf(0L) }
    val floaters = remember { ArrayList<Floater>() }
    var bubble by remember { mutableStateOf<String?>(null) }
    // The brain is writing her words: dots in her bubble until they come.
    var thinking by remember { mutableStateOf(false) }
    // Her brain, when this phone could hold it but hasn't got it: the offer, then its download.
    val brainOffer by BrainDownload.state.collectAsState()
    val recent = remember { ArrayDeque<String>() }
    var area by remember { mutableStateOf(IntSize.Zero) }
    var stroked by remember { mutableStateOf(0f) }
    var lastPetSent by remember { mutableLongStateOf(0L) }
    var lastTapAt by remember { mutableLongStateOf(0L) }
    var bubbleJob by remember { mutableStateOf<Job?>(null) }
    // Which line it is: the same one while it grows, so the bubble pops in once and not again for every word.
    var bubbleLine by remember { mutableIntStateOf(0) }
    // Her line is still being written: the bubble stays up for the rest.
    var bubbleHeld by remember { mutableStateOf(false) }
    var showingNames by remember { mutableStateOf(false) }
    // Hidden notes: what waits for you, what you hid, your keepsakes. Their words go nowhere but these dialogs.
    var notes by remember { mutableStateOf(PetNotes.State.NONE) }
    var opened by remember { mutableStateOf<HiddenNote?>(null) }
    var revealing by remember { mutableStateOf(false) }
    var showingHide by remember { mutableStateOf(false) }
    var showingKeepsakes by remember { mutableStateOf(false) }
    val textMeasurer = rememberTextMeasurer()
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    /** Where her feet are, on a screen [width] wide, and how big she's drawn. */
    fun ground(width: Float) = Offset(width / 2f, panelTop - with(density) { GroundAbovePanel.toPx() })
    fun petHeight() = minOf(with(density) { PetHeight.toPx() }, ground(0f).y * 0.6f) * (pet?.stage?.scale ?: 1f)

    fun float(emoji: String, count: Int = 1, rise: Float = 0.5f, life: Long = 1400) {
        // Floating things are animation too: none while she holds still, nor while she's calm after an SOS.
        if (motion.still || SosCalm.active() || (reaction().quiet && emoji != "💤")) return
        val w = area.width.toFloat()
        val g = ground(w)
        val h = petHeight()
        repeat(count) {
            val start = Offset(w / 2 + (Random.nextFloat() - 0.5f) * w * 0.3f, g.y - h * 0.45f)
            val text = textMeasurer.measure(emoji, TextStyle(fontSize = (26f + Random.nextFloat() * 10f).sp))
            floaters += Floater(text, start, start + Offset((Random.nextFloat() - 0.5f) * w * 0.3f, -g.y * 0.75f * rise), clock + it * 120L, life)
        }
    }

    /** Hearts thrown up from her chest. */
    fun hearts() {
        if (motion.still || reaction().quiet) return
        val w = area.width.toFloat()
        val g = ground(w)
        fountain.burst(canvasAt + Offset(g.x, g.y - petHeight() * 0.42f), count = 6, power = 1.25f)
    }

    /** What she calls your partner, from the vault: their nickname, else their contact name; "your partner" until either is set. */
    suspend fun reloadNames() {
        partnerName = runCatching {
            withContext(Dispatchers.IO) { Session.pet(context).names.partner?.takeIf { it.isNotBlank() } ?: messenger?.partnerName() }
        }.getOrNull()
    }

    fun react(request: Anim) {
        val current = reaction()
        val anim = current.resolve(request)
        // After an SOS she's calm and plain: nothing playful.
        if (current == ChatReaction.SOS && !SosCalm.allows(request)) return
        // In 3D, jump, wave, eat, sleep and dance come from her own clips; everything else from the 2D engine.
        mochi3d.play(anim, motion)
        if (current.quiet && (anim == Anim.LOOK_AROUND || anim == Anim.NUZZLE)) {
            motion.showFace(BunnyFace.of(current.mood ?: Mood.CALM), 1600)
        }
        when (anim) {
            Anim.NUZZLE, Anim.HEART_EYES, Anim.BLUSH -> hearts()
            Anim.YAWN, Anim.SLEEP -> float("💤", count = 2, rise = 0.35f, life = 1800)
            else -> Unit
        }
    }

    // The bubble types itself out while her mouth moves, then clears itself, so the screen doesn't have to check the
    // time every frame. Live words: a line that grows keeps what's typed and types on from there, and [more] keeps it
    // up until the rest comes.
    fun showBubble(text: String, millis: Long, more: Boolean = false) {
        val before = bubble
        val grows = before != null && text.startsWith(before)
        val from = if (grows) bubbleShown.coerceAtMost(before!!.length) else 0
        if (!grows) bubbleLine++
        bubble = text
        bubbleShown = from
        bubbleHeld = more
        bubbleJob?.cancel()
        bubbleJob = scope.launch {
            val left = text.length - from
            val typing = (left * TYPE_MS).toInt().coerceAtMost(2_500)
            motion.talk(typing)
            while (bubbleShown < text.length) {
                delay(TYPE_MS)
                bubbleShown = (bubbleShown + (left * TYPE_MS / typing.coerceAtLeast(1)).toInt().coerceAtLeast(1)).coerceAtMost(text.length)
            }
            if (more) return@launch
            delay(millis)
            bubble = null
        }
    }

    fun silenceVoice() {
        talk?.next()
        bubbleJob?.cancel()
        bubbleHeld = false
        bubble = null
        thinking = false
    }

    fun setAwareness(enabled: Boolean) {
        if (savingConsent) return
        savingConsent = true
        consentError = false
        if (!enabled) {
            noticesChat = false
            atmosphere = null
            watch?.clear()
            silenceVoice()
        }
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Session.pet(context).noticesChat = enabled }
                noticesChat = enabled
                consentDialog = false
            } catch (_: Exception) {
                consentError = true
                consentDialog = true
            } finally {
                savingConsent = false
            }
        }
    }

    // The chat's mood over the last hour, read here from both sides' messages: only the one word goes on to her brain.
    // None after an SOS (she stays plain), or when you turned it off.
    suspend fun chatMood(): Tone? {
        if (!noticesChat || SosCalm.active()) return null
        return runCatching {
            withContext(Dispatchers.IO) {
                val turns = Session.store(context).latest(CHAT_MOOD_MESSAGES)
                    .filterNot { it.media }.map { ToneTurn(it.fromMe, it.sentAt, it.text) }
                LocalTone.guarded(turns, System.currentTimeMillis(),
                    model = { LocalTone.load { context.assets.open(LocalTone.ASSET) } },
                    guard = { PlayGuard.load { context.assets.open(PlayGuard.ASSET) } })
            }
        }.getOrNull()
    }

    fun speak(cue: PetCue, by: By) {
        val state = pet ?: return
        if (!ChatWatch.fits(cue, atmosphere.takeIf { noticesChat && !SosCalm.active() })) return
        val hour = LocalTime.now().hour
        // Her body reacts at once, with the built-in move for this event.
        val now = brain.react(state, cue, by, hour, recent.toList())
        // A rare moment is worth seeing through: her reaction doesn't cut it short.
        if (!motion.inRareMoment) react(now.anim)
        // After an SOS she stays plain: her body may answer a tap, but only the SOS itself gets words.
        if (SosCalm.mutes(cue) || !reaction().allowsWords(cue)) return
        val voice = talk
        if (voice == null) {
            showBubble(if (now.emote.isEmpty() || reaction().quiet) now.say else "${now.say} ${now.emote}", 3_500)
            return
        }
        // The words come as the brain writes them, or a built-in line after 7 s (never the brain on SOS). The newest
        // event wins: an older one still waiting stays quiet, and its half-written line goes.
        val turn = voice.next()
        if (bubbleHeld) {
            bubbleJob?.cancel()
            bubble = null
            bubbleHeld = false
        }
        scope.launch {
            // Thinking dots while the brain writes; a quick answer (a built-in line, SOS) comes before they show.
            val dots = launch {
                delay(THINKING_AFTER_MS)
                if (voice.isNewest(turn) && PetModelHost.loaded) thinking = true
            }
            val names = runCatching { withContext(Dispatchers.IO) { Session.pet(context).names } }.getOrDefault(Names(null, null))
            val online = if (runCatching { withContext(Dispatchers.IO) { messenger?.status()?.partnerOnline } }.getOrNull() == true) "both" else "you"
            val observed = chatMood().takeIf { noticesChat && !SosCalm.active() }
            if (!voice.isNewest(turn) || !ChatWatch.fits(cue, observed?.eventMood) || SosCalm.mutes(cue)) {
                dots.cancel()
                if (voice.isNewest(turn)) thinking = false
                return@launch
            }
            val tone = observed?.expression
            atmosphere = tone
            if (!reaction().allowsWords(cue)) {
                dots.cancel()
                silenceVoice()
                return@launch
            }
            fun relevant() = voice.isNewest(turn) && !SosCalm.mutes(cue) && atmosphere == tone &&
                ChatWatch.fits(cue, atmosphere.takeIf { noticesChat })
            val heard = Heard(cue.id, by.id, System.currentTimeMillis(), state, Names(names.you, names.partner ?: partnerName), online, observed?.mood)
            val keeper = runCatching { withContext(Dispatchers.IO) { Session.pet(context) } }.getOrNull()
            // Each checked sentence shows as soon as it's written; they arrive on the brain's thread.
            val live = { words: String ->
                scope.launch {
                    if (relevant()) {
                        dots.cancel()
                        thinking = false
                        showBubble(words, 0, more = true)
                    }
                }
                Unit
            }
            val spoken = if (relevant()) runCatching {
                withContext(voice.dispatcher) { voice.line(heard, keeper, turn, live) }
            }.getOrNull() else null
            dots.cancel()
            if (!voice.isNewest(turn)) return@launch
            thinking = false
            val reply = spoken?.reply?.takeIf { relevant() }
            if (reply == null) {
                // Nothing fits, or a newer event took over: she keeps her move and stays quiet.
                if (voice.isNewest(turn) && bubbleHeld) {
                    bubbleJob?.cancel()
                    bubble = null
                    bubbleHeld = false
                }
                return@launch
            }
            showBubble(if (reply.emote.isEmpty() || reaction().quiet) reply.say else "${reply.say} ${reply.emote}", 3_500)
            recent.addLast(reply.say)
            while (recent.size > 3) recent.removeFirst()
            // If the brain chose a different move and she's done with the first, she does that one too.
            Anim.of(reply.anim)?.let { a ->
                if (tone == atmosphere && reaction().resolve(a) != reaction().resolve(now.anim) &&
                    motion.playing == null && (!mochi3d.ready || mochi3d.actor.playing == null)) react(a)
            }
            if (!motion.still && reaction() == ChatReaction.NORMAL && tone == atmosphere) {
                Mood.entries.firstOrNull { it.id == reply.mood }?.let { motion.showFace(BunnyFace.of(it), 3500) }
            }
        }
    }

    /** She talks on about 1 in 3 touches and care buttons; partner events, firsts, milestones and SOS always get a word. */
    fun say(cue: PetCue, by: By, why: Prompted) {
        if (whims.speaks(why)) speak(cue, by)
    }

    /** A touch that gives her care neither of you has given before is a first. */
    fun touchReason(care: Care) = if (care in careSeen) Prompted.TOUCH else Prompted.FIRST

    /** Any interaction may become one of her rare moments instead of the [usual] move (or none). */
    fun move(usual: Anim?) {
        val rare = if (reaction().quiet || motion.still) null else whims.rareMoment()
        when {
            rare != null -> motion.play(rare)
            usual != null -> react(usual)
        }
    }

    suspend fun reload() {
        val chat = messenger ?: return
        val events = withContext(Dispatchers.IO) { chat.petEvents() }
        careSeen.clear()
        events.mapTo(careSeen) { it.care }
        val before = pet
        pet = PetLogic.state(events, System.currentTimeMillis(), zone)
        canCare = withContext(Dispatchers.IO) { chat.status().canSend }
        val now = pet
        if (before != null && now != null && now.level > before.level) {
            // Level up: a shower of stars, and the pet says so.
            float("\u2B50", count = 5, rise = 0.8f, life = 1_600)
            float("\u2728", count = 4, rise = 0.6f, life = 1_400)
            react(Anim.DANCE)
            say(PetCue.LEVEL_UP, By.NONE, Prompted.MILESTONE)
        }
        if (before != null && now != null && now.streak > before.streak && now.streak in listOf(3, 7, 14, 30, 50, 100, 365)) {
            say(PetCue.STREAK_MILESTONE, By.NONE, Prompted.MILESTONE)
        }
        loaded = true
    }

    /** Hidden notes, from the vault. While something waits for you, she hides it behind her back. */
    suspend fun reloadNotes() {
        val chat = messenger ?: return
        notes = withContext(Dispatchers.IO) { PetNotes.state(chat.sharedItems(PetNotes.NOTE), chat.sharedItems(PetNotes.FOUND)) }
        motion.hidingSomething = notes.forMe != null && !revealing
    }

    /** Hides something for your partner to find, end-to-end encrypted like the pet's other events. */
    suspend fun hide(kind: Hidden, text: String?): Boolean {
        val chat = messenger ?: return false
        val ok = withContext(Dispatchers.IO) { runCatching { chat.share(PetNotes.NOTE, PetNotes.data(kind, text)) }.isSuccess }
        if (ok) reloadNotes()
        return ok
    }

    /** Deletes the things you found, and your "found" marks for them, from this phone. */
    suspend fun forgetKeepsakes() {
        val chat = messenger ?: return
        withContext(Dispatchers.IO) {
            val rows = PetNotes.keepsakeRows(chat.sharedItems(PetNotes.NOTE), chat.sharedItems(PetNotes.FOUND))
            for ((kind, ids) in rows) chat.forgetShared(kind, ids)
        }
        reloadNotes()
    }

    fun care(care: Care) {
        val chat = messenger ?: return
        scope.launch {
            val sent = withContext(Dispatchers.IO) { runCatching { chat.sendPet(care) }.isSuccess }
            if (!sent) {
                showBubble("Pair with your partner first, then we can play!", 3_000)
                return@launch
            }
            reload()
        }
    }

    // Every frame, only while the screen shows: her body moves on, floaters fade, Zzz while she's sleepy.
    // Hidden, nothing runs and her clock stops, so she carries on where she was.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Her brain is wanted while her screen shows; it's let go a minute after it goes (PetModelHost).
            PetModelHost.open(context)
            // Or offered, if it isn't here; a download that stopped carries on.
            launch(Dispatchers.IO) { BrainDownload.refresh(context) }
            try {
            var last = -1L
            var lastZ = 0L
            var moodCheckedAt = -10_000L
            var sleepy = false
            var nextIdleAt = 0L
            var lastReaction: ChatReaction? = null
            while (true) {
                val nanos = if (motion.still) {
                    // Holding still, she needn't be drawn every frame: only shown faces have to run out.
                    delay(100)
                    System.nanoTime()
                } else {
                    withFrameNanos { it }
                }
                // At most 60 frames a second while something's happening, 30 while she's just being herself.
                val busy = motion.busy || toys.ballOut || toys.carrotFlying || floaters.isNotEmpty()
                if (busy) mochi3d.wake(300)
                if (last >= 0 && nanos - last < if (busy) BUSY_FRAME_NS else IDLE_FRAME_NS) continue
                if (last >= 0) {
                    val dt = (nanos - last) / 1_000_000_000f
                    motion.advance(dt)
                    toys.step(dt.coerceAtMost(0.05f))
                    val g = ground(area.width.toFloat())
                    mochi3d.groundX = g.x
                    mochi3d.groundY = g.y
                    mochi3d.height = petHeight() * MOCHI_3D_HEIGHT
                }
                last = nanos
                val now = motion.pose.timeMs
                clock = now
                var i = floaters.size - 1
                while (i >= 0) {
                    if (now > floaters[i].born + floaters[i].life) floaters.removeAt(i)
                    i--
                }
                if (now - moodCheckedAt > 2_000 || lastReaction != reaction()) {
                    moodCheckedAt = now
                    pet?.mood(hour)?.let { mood ->
                        val current = reaction()
                        if (current != lastReaction) {
                            if (current.quiet) {
                                mochi3d.actor.stopClip()
                                motion.reset()
                                floaters.clear()
                                motion.startIdle(null)
                                motion.showFace(BunnyFace.of(current.mood ?: Mood.CALM), 1200)
                            }
                            current.entry?.let { react(it) }
                            lastReaction = current
                            nextIdleAt = now
                        }
                        val shown = current.mood ?: mood
                        sleepy = shown == Mood.SLEEPY
                        feel(motion, shown)
                    }
                }
                if (sleepy && now - lastZ > 2_500) {
                    lastZ = now
                    float("💤", rise = 0.3f, life = 2000)
                }
                // Her own life: an activity to suit the hour, her energy and her mood, changed every few minutes.
                // Any touch quiets it for a while (BunnyMotion).
                val state = pet
                if (state != null && now >= nextIdleAt) {
                    val hour = LocalTime.now().hour
                    val current = reaction()
                    motion.startIdle(if (current.quiet || motion.still) null else whims.idle(hour, state.energy, current.mood ?: state.mood(hour)))
                    nextIdleAt = now + whims.idleMillis()
                }
            }
            } finally {
                PetModelHost.close()
            }
        }
    }

    LaunchedEffect(Unit) {
        val chat = withContext(Dispatchers.IO) { Session.messenger(context) }
        messenger = chat
        reload()
        reloadNames()
        in3d = runCatching { withContext(Dispatchers.IO) { Session.pet(context).in3d } }.getOrDefault(false)
        val privacy = runCatching {
            withContext(Dispatchers.IO) { Session.pet(context).let { it.chatWatch to it.noticesChat } }
        }.getOrNull()
        watch = privacy?.first
        noticesChat = privacy?.second == true
        talk = runCatching { withContext(Dispatchers.IO) { PetTalk(PetPrompt.load(context), zone) } }.getOrNull()
        // Opened soon after an SOS: she says so, plainly; otherwise hello.
        val sos = SosCalm.last
        // Or, if the chat turned tense (or sweet again after), she notices that instead.
        // Not before there's a pet: her one word about it would be lost.
        suspend fun refreshAtmosphere(): PetCue? {
            if (pet == null) return null
            val observed = chatMood().takeIf { noticesChat && !SosCalm.active() }
            val previous = atmosphere
            atmosphere = observed?.expression
            if (previous != atmosphere && !SosCalm.active() && !reaction().allowsWords(PetCue.OPENED_APP)) {
                silenceVoice()
            }
            return watch?.next(observed?.eventMood, System.currentTimeMillis())
        }
        val transitions = PetTransitions()
        suspend fun refreshNeeds(): PetCue? {
            val state = pet ?: return null
            val online = withContext(Dispatchers.IO) { runCatching { chat.status().partnerOnline }.getOrDefault(false) }
            val visible = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            // Presence is shown in the chat header anyway, so it doesn't wait for chat awareness; a quiet mood still holds it.
            val cue = transitions.update(state.hunger, state.energy, hour, online, visible && !reaction().quiet,
                System.currentTimeMillis())
            return cue.takeIf { visible && !SosCalm.active() && atmosphere !in setOf("low", "tense", "pause") }
        }
        refreshNeeds()
        val chatCue = refreshAtmosphere()
        when {
            SosCalm.active() && sos != null -> speak(sos, if (sos == PetCue.SOS_SENT) By.YOU else By.PARTNER)
            chatCue != null -> speak(chatCue, By.NONE)
            pet != null -> {
                val opening = withContext(Dispatchers.IO) {
                    runCatching { Session.pet(context).withMemory { it.opening(System.currentTimeMillis()) } }
                        .getOrDefault(PetCue.OPENED_APP)
                }
                speak(opening, if (opening == PetCue.LONG_ABSENCE) By.NONE else By.YOU)
            }
        }
        launch {
            chat.petMessage.collect {
                if (noticesChat && pet != null && !SosCalm.active() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    val cue = refreshAtmosphere()
                    if (cue != null) speak(cue, By.NONE)
                    else if (noticesChat && !reaction().quiet && !thinking && bubble == null) {
                        transitions.social(PetCue.MESSAGE_RECEIVED, System.currentTimeMillis())?.let { speak(it, By.PARTNER) }
                    }
                }
            }
        }
        // Changes from either phone, and a gentle refresh for time passing.
        launch { chat.pet.collect { reload() } }
        launch { chat.shared.collect { reloadNotes() } }
        launch {
            chat.partnerPet.collect { event ->
                when (event.care) {
                    Care.FEED -> say(PetCue.FED, By.PARTNER, Prompted.PARTNER)
                    Care.PLAY -> say(PetCue.PLAYED, By.PARTNER, Prompted.PARTNER)
                    Care.HUG -> say(PetCue.HUGGED, By.PARTNER, Prompted.PARTNER)
                    Care.PET -> say(PetCue.PETTED, By.PARTNER, Prompted.PARTNER)
                    else -> Unit
                }
            }
        }
        while (true) {
            delay(30_000)
            hour = LocalTime.now().hour
            // Back on Wi-Fi: a download paused for mobile data carries on; the offer's mobile data warning comes and goes.
            withContext(Dispatchers.IO) { BrainDownload.refresh(context) }
            reload()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                val chatChange = refreshAtmosphere()
                val need = refreshNeeds()
                if (chatChange != null) speak(chatChange, By.NONE)
                else if (need != null && !thinking && bubble == null) {
                    speak(need, if (need == PetCue.PARTNER_CAME_ONLINE) By.PARTNER else By.NONE)
                }
            }
        }
    }

    val colors = roomFor(Daylight.isDay(hour))
    Box(
        Modifier
            .fillMaxSize()
            .background(if (loaded && pet != null) colors.wall else Palette.Night)
            .onSizeChanged { area = it }
            // Watch every touch on the screen without taking it, so the eyes can follow the finger.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val point = event.changes.firstOrNull()?.position ?: continue
                        mochi3d.wake()
                        if (event.changes.none { it.pressed }) {
                            motion.lookDone()
                            continue
                        }
                        val g = ground(size.width.toFloat())
                        val cy = g.y - petHeight() * 0.62f
                        motion.lookAt((point.x - g.x) / (size.width / 2f), (point.y - cy) / (size.height / 2f))
                    }
                }
            },
    ) {
        if (!loaded) {
            PlaceholderPet()
            return@Box
        }
        val state = pet
        if (state == null) {
            Adopt(canCare, bunny, onSettings) { species, name ->
                val chat = messenger ?: return@Adopt
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { runCatching { chat.sendPet(Care.ADOPT, species, PetLogic.cleanName(name)) }.isSuccess }
                    if (ok) {
                        reload()
                        speak(PetCue.OPENED_APP, By.YOU)
                    }
                }
            }
            return@Box
        }

        /** Which side of her a finger is on: -1 (our left) .. 1. */
        fun side(x: Float, ground: Offset, height: Float) = ((x - ground.x) / (260f * height / 900f)).coerceIn(-1f, 1f)

        fun showFace(face: BunnyFace, millis: Long) {
            val current = reaction()
            motion.showFace(if (current.quiet) BunnyFace.of(current.mood ?: Mood.CALM) else face, millis.toInt())
        }

        fun buzz(kind: Int) {
            view.performHapticFeedback(kind)
        }

        fun hug() {
            buzz(HapticFeedbackConstants.LONG_PRESS)
            val why = touchReason(Care.HUG)
            move(Anim.HEART_EYES)
            care(Care.HUG)
            say(PetCue.HUGGED, By.YOU, why)
        }

        // A tap reacts at once; a second tap right after turns it into a jump, without making the first one wait.
        fun reveal() {
            val note = notes.forMe ?: return
            if (revealing) return
            revealing = true
            motion.hidingSomething = false
            react(Anim.DANCE)
            float("💕", count = 4)
            scope.launch {
                delay(1_300)
                opened = note
                val chat = messenger
                withContext(Dispatchers.IO) { runCatching { chat?.share(PetNotes.FOUND, PetNotes.found(note.id)) } }
                revealing = false
                reloadNotes()
            }
        }

        fun tappedOn(part: BunnyPart) {
            // Something hidden for you: any tap or tickle gets it.
            if (notes.forMe != null) {
                reveal()
                return
            }
            if (clock - lastTapAt < DOUBLE_TAP_MS) {
                lastTapAt = 0L
                buzz(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
                showFace(BunnyFace.EXCITED, 900)
                move(Anim.JUMP)
                return
            }
            lastTapAt = clock
            when (part) {
                BunnyPart.EAR_LEFT, BunnyPart.EAR_RIGHT -> {
                    // The ear already flicked when the finger landed.
                    showFace(BunnyFace.SURPRISED, 600)
                    move(null)
                    say(PetCue.POKED, By.YOU, Prompted.TOUCH)
                }
                BunnyPart.HEAD -> {
                    // A pat: eyes close happily; her head dipped into the hand as it landed. Pats count as petting, now and then.
                    showFace(BunnyFace.CALM, 1_100)
                    move(null)
                    if (clock - lastPetSent > 30_000) {
                        lastPetSent = clock
                        val why = touchReason(Care.PET)
                        care(Care.PET)
                        say(PetCue.PETTED, By.YOU, why)
                    }
                }
                BunnyPart.BELLY -> {
                    showFace(BunnyFace.PLAYFUL, 900)
                    move(Anim.WIGGLE)
                    say(PetCue.TICKLED, By.YOU, Prompted.TOUCH)
                }
                BunnyPart.FEET -> {
                    showFace(BunnyFace.EXCITED, 700)
                    move(Anim.BOUNCE)
                }
                BunnyPart.NONE -> Unit
            }
        }

        /** A finger moving across her, [delta] pixels in [millis]: slow, she leans into it; fast, she wobbles. */
        fun stroke(delta: Offset, at: Offset, millis: Long, ground: Offset, height: Float) {
            stroked += abs(delta.x) + abs(delta.y)
            val svg = height / 900f
            val speed = (abs(delta.x) + abs(delta.y)) / svg / (millis.coerceAtLeast(1L) / 1000f)
            motion.stroke(delta.x / svg, side(at.x, ground, height), speed)
            showFace(BunnyFace.CALM, 400)
        }

        fun strokeDone() {
            motion.strokeEnd()
            // A proper stroke counts as petting: shared, at most twice a minute.
            if (stroked > 400f && clock - lastPetSent > 30_000) {
                lastPetSent = clock
                val why = touchReason(Care.PET)
                care(Care.PET)
                say(PetCue.PETTED, By.YOU, why)
            }
            move(null)
            stroked = 0f
        }

        val partner = partnerName ?: "your partner"
        // Her room, then her, then the words and buttons over them. Sections rise in 100 ms apart:
        // the header, her bubble, the room with her in it, the meters, the buttons, the link.
        val furniture = rememberRise(2)
        Spacer(Modifier.fillMaxSize().room(colors, { panelTop }, { furniture.value }, toys))
        if (state.species == Species.BUNNY && in3d && mochi3d.failed == null) {
            Mochi3D(
                mochi3d,
                Modifier.fillMaxSize().graphicsLayer {
                    val p = furniture.value
                    translationY = (1f - p) * 34.dp.toPx()
                    alpha = p.coerceIn(0f, 1f)
                },
            )
        }

        // In 3D: blush, heart eyes, tears and dizzy stars drawn over her face.
        if (state.species == Species.BUNNY && in3d) {
            Mochi3DEffects(
                mochi3d,
                motion.pose,
                Modifier.fillMaxSize().graphicsLayer {
                    val p = furniture.value
                    translationY = (1f - p) * 34.dp.toPx()
                    alpha = p.coerceIn(0f, 1f)
                },
            )
        }

        // Her, drawn live. One handler for every touch, so she reacts the moment a finger lands.
        Canvas(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { canvasAt = it.positionInRoot() }
                .graphicsLayer {
                    val p = furniture.value
                    translationY = (1f - p) * 34.dp.toPx()
                    alpha = p.coerceIn(0f, 1f)
                }
                .pointerInput(state.species, state.stage, in3d) {
                    // Every touch on her, the same way Bunny lab tries them (PetTouch.kt).
                    petTouches(
                        hit = { at ->
                            val ground = ground(size.width.toFloat())
                            val height = petHeight()
                            val rig = bunny?.takeIf { state.species == Species.BUNNY }
                            // The other pets react to a touch anywhere on them the way the bunny's belly does.
                            rig?.hit(at, ground, height) ?: if (onPet(at, ground, height)) BunnyPart.BELLY else BunnyPart.NONE
                        },
                        touch = object : PetTouch {
                            override fun landed(part: BunnyPart, at: Offset) {
                                // Whatever she was doing gives way to the touch at once.
                                mochi3d.touched()
                                buzz(HapticFeedbackConstants.KEYBOARD_TAP)
                                // The instant a finger lands she's pushed in, away from it (an ear flicks).
                                motion.poke(part, side(at.x, ground(size.width.toFloat()), petHeight()))
                                when (part) {
                                    BunnyPart.EAR_LEFT -> mochi3d.actor.flickEar(right = false)
                                    BunnyPart.EAR_RIGHT -> mochi3d.actor.flickEar(right = true)
                                    else -> mochi3d.actor.jiggle(0.6f)
                                }
                            }

                            override fun holding(progress: Float) = motion.hold(progress)

                            override fun hugged() = hug()

                            override fun stroked(delta: Offset, at: Offset, millis: Long) =
                                stroke(delta, at, millis, ground(size.width.toFloat()), petHeight())

                            override fun strokeEnded() = strokeDone()

                            override fun tickled() {
                                showFace(BunnyFace.PLAYFUL, 1_200)
                                move(Anim.WIGGLE)
                                mochi3d.actor.jiggle(0.8f)
                                say(PetCue.TICKLED, By.YOU, Prompted.TOUCH)
                            }

                            override fun tapped(part: BunnyPart) = tappedOn(part)

                            // Only in 3D can she be picked up and thrown.
                            override fun pick(at: Offset): Boolean {
                                if (!(in3d && mochi3d.ready) || motion.still || reaction().quiet) return false
                                if (!mochi3d.grab(at.x, at.y)) return false
                                showFace(BunnyFace.SURPRISED, 60_000)
                                return true
                            }

                            override fun carried(at: Offset) = mochi3d.drag(at.x, at.y)

                            override fun dropped() {
                                showFace(BunnyFace.SURPRISED, 900)
                                mochi3d.release()
                            }
                        },
                    )
                },
        ) {
            val now = clock
            val g = ground(size.width)
            val h = petHeight()
            // Something hidden for you: the envelope leans against her.
            if (notes.forMe != null && !revealing) {
                val bob = if (motion.still) 0f else sin(now / 420.0).toFloat() * h * 0.01f
                envelope(Offset(g.x + h * 0.3f, g.y - h * 0.22f + bob), h * 0.196f, heart, envelopeEdge)
            }
            val rig = bunny
            if (state.species == Species.BUNNY && rig != null) {
                // Drawn in 3D once that's up, when chosen; in 2D otherwise, until then, and where 3D can't run.
                if (!(in3d && mochi3d.ready)) rig.draw(this, motion.pose, g, h)
            } else {
                val unit = h / 3.1f
                petPose.follow(motion.pose, state.species)
                drawPet(state.species, petPose, Offset(g.x, g.y - unit), unit)
            }
            // Her toys in the air.
            toys.frame
            if (toys.ballOut) drawBall(toys.ball, BALL_RADIUS_DP.dp.toPx(), toys.ballTurn, ballClip, ballStripe)
            if (toys.carrotFlying) drawCarrot(toys.carrot, 30.dp.toPx() * toys.carrotScale, toys.carrotTurn)
            // Floating hearts, Zzz and food, drawn here too so they cost no screen updates.
            for (i in floaters.indices) {
                val f = floaters[i]
                if (now < f.born) continue
                val t = ((now - f.born).toFloat() / f.life).coerceIn(0f, 1f)
                val at = Offset(
                    f.from.x + (f.to.x - f.from.x) * t - f.text.size.width / 2f,
                    f.from.y + (f.to.y - f.from.y) * t - f.text.size.height / 2f,
                )
                drawText(f.text, topLeft = at, alpha = 1f - t * t)
            }
        }

        Column(Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(start = 24.dp, end = 24.dp, top = 12.dp).rise(0),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(state.name, color = colors.title, fontSize = 42.sp, lineHeight = 40.sp, fontFamily = Hand)
                    Text(aboutHer(state, zone), color = colors.subtitle, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
                Box {
                    val ink = rememberInk()
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(46.dp)
                            .semantics { contentDescription = "Menu" }
                            .press(ink = ink) { showingMenu = true }
                            .inkShape(colors.menu, colors.ink, ink, 23.dp, seed = 3),
                    ) { InkIcon(InkIcons.More, colors.title, ink, size = 26.dp, width = 2.8f) }
                    DropdownMenu(
                        expanded = showingMenu,
                        onDismissRequest = { showingMenu = false },
                        containerColor = Palette.PlumHigh,
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        DropdownMenuItem(text = { Text("Nicknames and words", color = Palette.Text, fontWeight = FontWeight.Bold) }, onClick = {
                            showingMenu = false
                            showingNames = true
                        })
                        if (state.species == Species.BUNNY) {
                            val label = when {
                                !in3d -> "Show her in 3D"
                                mochi3d.failed != null -> "Show her in 2D (3D: ${mochi3d.failed})"
                                else -> "Show her in 2D"
                            }
                            DropdownMenuItem(text = { Text(label, color = Palette.Text, fontWeight = FontWeight.Bold) }, onClick = {
                                showingMenu = false
                                val choice = !in3d
                                in3d = choice
                                scope.launch { runCatching { withContext(Dispatchers.IO) { Session.pet(context).in3d = choice } } }
                            })
                        }
                        DropdownMenuItem(
                            enabled = !savingConsent,
                            text = { Text(if (noticesChat) "Turn off chat awareness" else "Chat awareness (off)", color = Palette.Text, fontWeight = FontWeight.Bold) },
                            onClick = {
                                showingMenu = false
                                if (noticesChat) setAwareness(false) else consentDialog = true
                            },
                        )
                        if (app.pocketcalc.BuildConfig.DEBUG) {
                            DropdownMenuItem(text = { Text(PetModelHost.debugSource, color = Palette.TextDim) },
                                onClick = {}, enabled = false)
                        }
                        if (notes.keepsakes.isNotEmpty()) {
                            DropdownMenuItem(text = { Text("Keepsakes (${notes.keepsakes.size})", color = Palette.Text, fontWeight = FontWeight.Bold) }, onClick = {
                                showingMenu = false
                                showingKeepsakes = true
                            })
                        }
                    }
                }
                SettingsButton(fill = colors.menu, tint = colors.title, edge = colors.ink, onClick = onSettings)
            }
            // What she says, or dots while she thinks of it; while something's hidden with her for you, and she has
            // nothing else to say, she hints at it.
            val hint = if (notes.forMe != null && !revealing) "Psst. I am holding something from $partner." else null
            if (bubble != null || thinking || hint != null) {
                val says = bubble ?: if (thinking) null else hint
                SpeechBubble(
                    line = if (bubble != null) bubbleLine else if (thinking) THINKING_LINE else HINT_LINE,
                    text = says, shown = if (bubble != null) bubbleShown else Int.MAX_VALUE,
                    colors, Modifier.padding(top = 16.dp).rise(1),
                )
            }
            Spacer(Modifier.weight(1f))

            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .onPlaced { panelTop = it.positionInParent().y }
                    .inkSheet(colors.panel, colors.ink, seed = 7)
                    .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 12.dp),
            ) {
                if (brainOffer != BrainState.Hidden) {
                    BrainCard(
                        state.name, brainOffer, colors,
                        onGet = { overMobileData -> scope.launch(Dispatchers.IO) { BrainDownload.start(context, overMobileData) } },
                        onCancel = { scope.launch(Dispatchers.IO) { BrainDownload.cancel(context) } },
                        onLater = BrainDownload::dismiss,
                        modifier = Modifier.rise(3),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.rise(3)) {
                    Meter("Full", 100 - state.hunger, colors, 1, Modifier.weight(1f))
                    Meter("Happy", state.happiness, colors, 2, Modifier.weight(1f))
                    Meter("Energy", state.energy, colors, 3, Modifier.weight(1f))
                    Meter("Bond", state.bond, colors, 4, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.rise(4)) {
                    CareButton("Feed her", Palette.Rose, Palette.Ink, colors.ink, canCare, seed = 21, Modifier.weight(1.5f)) {
                        val why = touchReason(Care.FEED)
                        // A carrot from her bowl, thrown in an arc into her mouth; she chews as it lands.
                        if (motion.still) move(Anim.EAT) else {
                            val w = area.width.toFloat()
                            val g = ground(w)
                            toys.throwCarrot(bowlSpot(w, panelTop, density.density), Offset(g.x, g.y - petHeight() * 0.39f), 0.62f) { move(Anim.EAT) }
                        }
                        care(Care.FEED)
                        say(PetCue.FED, By.YOU, why)
                    }
                    CareButton("Play", colors.button, colors.buttonText, colors.ink, canCare, seed = 22, Modifier.weight(1f)) {
                        val why = touchReason(Care.PLAY)
                        // Her ball, thrown up past her: it bounces on the floor, rolls and comes home; she leaps for it.
                        if (!motion.still) {
                            val w = area.width.toFloat()
                            toys.throwBall(
                                ballSpot(w, panelTop, density.density), ground(w), BALL_RADIUS_DP * density.density, w,
                                height = 150f * density.density,
                            )
                        }
                        move(Anim.JUMP)
                        care(Care.PLAY)
                        say(PetCue.PLAYED, By.YOU, why)
                    }
                    CareButton("Hug", colors.button, colors.buttonText, colors.ink, canCare, seed = 23, Modifier.weight(1f)) {
                        val why = touchReason(Care.HUG)
                        move(Anim.HEART_EYES)
                        care(Care.HUG)
                        say(PetCue.HUGGED, By.YOU, why)
                    }
                }
                if (onTalk != null && remember(brainOffer::class, (brainOffer as? BrainState.Downloading)?.forWhat) { app.pocketcalc.pet.LfmFile.has(context) }) {
                    app.pocketcalc.ui.theme.PrimaryButton("Talk to ${state.name}", Modifier.fillMaxWidth().rise(5), onClick = onTalk)
                }
                val ink = rememberInk()
                val flies = rememberMoves()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .rise(5)
                        .press(ink = ink) {
                            // The envelope flies up to her, then the dialog opens.
                            flies.play(listOf(Key(), Key(x = 20f, y = -90f, turn = -25f, sx = 1.5f), Key(x = 86f, y = -290f, turn = 30f, sx = 0.7f)), 800, FastOutSlowInEasing)
                            showingHide = true
                        }
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    InkIcon(InkIcons.Mail, colors.link, ink, Modifier.moved(flies), size = 28.dp, first = 0)
                    Text("Hide something for $partner", color = colors.link, fontSize = 23.sp, lineHeight = 26.sp, fontFamily = Hand)
                }
            }
        }
        if (consentDialog) {
            Dialog(onDismissRequest = { if (!savingConsent) consentDialog = false }) {
                Column(Modifier.clip(RoundedCornerShape(24.dp)).background(Palette.PlumHigh)
                    .verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Chat awareness", color = Palette.Text, fontWeight = FontWeight.Bold)
                    Text("With both partners' agreement, ${state.name} can use recent messages from both of you to choose a reaction. Up to 80 messages from the past hour are analyzed on this phone. Only a mood label goes to the local voice. Guesses can be wrong.", color = Palette.Text)
                    Text("This switch affects this phone only. Your partner won't be notified. You can turn it off in this menu.", color = Palette.TextDim)
                    if (consentError) Text("Couldn't save the change. Please try again.", color = Palette.RoseText)
                    if (!savingConsent) {
                        app.pocketcalc.ui.theme.PrimaryButton("We agree", Modifier.fillMaxWidth()) { setAwareness(true) }
                        app.pocketcalc.ui.theme.SecondaryButton("Keep off", Modifier.fillMaxWidth()) { setAwareness(false) }
                    }
                }
            }
        }
        if (showingNames) {
            PetNames(state.name, notes.keepsakes.size, { forgetKeepsakes() }) {
                showingNames = false
                scope.launch { reloadNames() }
            }
        }
        if (showingHide) HideSomething(state.name, notes, { kind, text -> hide(kind, text) }) { showingHide = false }
        if (showingKeepsakes) Keepsakes(notes.keepsakes) { showingKeepsakes = false }
        opened?.let { note -> Opened(note, state.name) { opened = null } }
        if (!calm && !reaction().quiet) HeartLayer(fountain, Modifier.fillMaxSize())
    }
}

/** Whether [point] is on one of the other pets, drawn [height] tall standing at [ground]. */
private fun onPet(point: Offset, ground: Offset, height: Float): Boolean {
    val dx = (point.x - ground.x) / (height * 0.4f)
    val dy = (point.y - (ground.y - height * 0.32f)) / (height * 0.34f)
    return dx * dx + dy * dy <= 1f
}

/** "47 days old, both cared 6 days running". */
private fun aboutHer(state: PetState, zone: ZoneId): String {
    val days = java.time.temporal.ChronoUnit.DAYS.between(java.time.Instant.ofEpochMilli(state.bornAt).atZone(zone).toLocalDate(), java.time.LocalDate.now(zone))
    val age = when (days) {
        0L -> "Born today"
        1L -> "1 day old"
        else -> "$days days old"
    }
    return if (state.streak >= 2) "$age, both cared ${state.streak} days running" else age
}

/** Her mood sets her resting face, how her ears hang and how lively she breathes. */
private fun feel(motion: BunnyMotion, mood: Mood) = motion.feel(BunnyFace.of(mood))

/** The other pets move with the same body as the bunny: this copies its pose into theirs, in place. */
internal fun Pose.follow(p: BunnyPose, species: Species) {
    squashX = p.squashX - p.inhale * 0.013f
    squashY = p.squashY + p.inhale * 0.022f
    tilt = p.tilt + p.flip
    lift = p.lift / 420f
    lookX = p.lookX
    lookY = p.lookY
    blink = p.blink
    blush = 0.45f * p.blush
    arm = p.armRight
    tail = p.tail
    earDroop = ((p.earLeft + p.earRight) / 68f).coerceIn(0f, 1f)
    when (p.face) {
        BunnyFace.HAPPY -> { eyes = Eyes.OPEN; mouth = if (species == Species.CAT) Mouth.CAT else Mouth.SMILE }
        BunnyFace.EXCITED -> { eyes = Eyes.OPEN; mouth = Mouth.OPEN }
        BunnyFace.LOVING -> { eyes = Eyes.HEART; mouth = Mouth.CAT }
        BunnyFace.PLAYFUL -> { eyes = Eyes.HAPPY; mouth = Mouth.OPEN }
        BunnyFace.SHY, BunnyFace.CALM -> { eyes = Eyes.HAPPY; mouth = Mouth.CAT }
        BunnyFace.SLEEPY -> { eyes = Eyes.CLOSED; mouth = Mouth.SMILE }
        BunnyFace.HUNGRY -> { eyes = Eyes.OPEN; mouth = Mouth.O }
        BunnyFace.SAD -> { eyes = Eyes.SAD; mouth = Mouth.FLAT }
        BunnyFace.WORRIED -> { eyes = Eyes.SAD; mouth = Mouth.O }
        BunnyFace.SURPRISED -> { eyes = Eyes.SURPRISED; mouth = Mouth.O }
        BunnyFace.EATING -> { eyes = Eyes.HAPPY; mouth = if ((p.timeMs / 180) % 2 == 0L) Mouth.OPEN else Mouth.CAT }
    }
}

/** What the pet calls you two, and "Forget everything". All of it lives in the vault, on this phone only. */
@Composable
private fun PetNames(petName: String, keepsakes: Int, onForgetKeepsakes: suspend () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var you by remember { mutableStateOf("") }
    var partner by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var askingKeepsakes by remember { mutableStateOf(false) }
    var word by remember { mutableStateOf("") }
    var words by remember { mutableStateOf(emptyList<String>()) }
    var problem by remember { mutableStateOf<String?>(null) }

    fun <T> inVault(work: (PetKeeper) -> T, then: (T) -> Unit) {
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { work(Session.pet(context)) } }
                .onSuccess(then)
                .onFailure { problem = "Couldn't reach the vault. Lock and unlock, then try again." }
        }
    }

    LaunchedEffect(Unit) {
        inVault({ keeper -> keeper.names to keeper.withMemory { it.likes() } }) { (names, known) ->
            words = known
            you = names.you.orEmpty()
            partner = names.partner.orEmpty()
            loaded = true
        }
    }
    Dialog(onDismissRequest = onClose) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.verticalScroll(rememberScrollState()).clip(RoundedCornerShape(28.dp)).background(Palette.PlumHigh).border(1.dp, Palette.Stroke, RoundedCornerShape(28.dp)).padding(24.dp),
        ) {
            Text("What $petName calls you", color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            Text("Optional. Kept in your vault on this phone only.", color = Palette.TextDim, fontSize = 14.sp)
            if (!loaded) repeat(2) { Placeholder(Modifier.fillMaxWidth().height(54.dp), RoundedCornerShape(18.dp)) }
            if (loaded) {
                app.pocketcalc.ui.theme.Field {
                    PrivateTextField(value = you, onValueChange = { you = it.take(PetLogic.MAX_NAME) }, hint = "Your nickname", modifier = Modifier.fillMaxWidth())
                }
                app.pocketcalc.ui.theme.Field {
                    PrivateTextField(value = partner, onValueChange = { partner = it.take(PetLogic.MAX_NAME) }, hint = "Your partner's nickname", modifier = Modifier.fillMaxWidth())
                }
                if (askingKeepsakes) {
                    // Keepsakes aren't something she learned: they go only if you say so, separately.
                    Text(
                        "$petName has forgotten. Your " + (if (keepsakes == 1) "keepsake is" else "$keepsakes keepsakes are") +
                            " still here: the things your partner hid that you found. Delete them too?",
                        color = Palette.Text,
                        fontSize = 15.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        app.pocketcalc.ui.theme.SecondaryButton("Keep", Modifier.weight(1f)) { onClose() }
                        app.pocketcalc.ui.theme.PrimaryButton("Delete", Modifier.weight(1f)) {
                            scope.launch {
                                runCatching { onForgetKeepsakes() }.onFailure { problem = "Couldn't delete them. Try again." }.onSuccess { onClose() }
                            }
                        }
                    }
                } else if (!confirming) {
                    app.pocketcalc.ui.theme.PrimaryButton("Save", Modifier.fillMaxWidth()) { inVault({ it.names = Names(you, partner) }) { onClose() } }
                    Text("Teach $petName a word", color = Palette.Text, fontWeight = FontWeight.Bold)
                    Text("Saved immediately on this phone. The newest 20 words are kept.", color = Palette.TextDim, fontSize = 13.sp)
                    app.pocketcalc.ui.theme.Field {
                        PrivateTextField(value = word, onValueChange = { word = it.take(20) }, hint = "A favorite thing", modifier = Modifier.fillMaxWidth())
                    }
                    app.pocketcalc.ui.theme.SecondaryButton("Teach", Modifier.fillMaxWidth()) {
                        val value = word
                        inVault({ keeper -> keeper.withMemory { if (it.teach(value)) it.likes() else null } }) { saved ->
                            if (saved == null) problem = "Use 2–20 English letters, digits, spaces, hyphens or apostrophes."
                            else {
                                problem = null
                                word = ""
                                words = saved
                            }
                        }
                    }
                    for (known in words.asReversed()) {
                        app.pocketcalc.ui.theme.SecondaryButton("Forget “$known”", Modifier.fillMaxWidth()) {
                            inVault({ keeper -> keeper.withMemory { it.unteach(known); it.likes() } }) { words = it }
                        }
                    }
                    app.pocketcalc.ui.theme.SecondaryButton("Forget all", Modifier.fillMaxWidth(), color = Palette.RoseText) { confirming = true }
                } else {
                    Text(
                        "$petName forgets what she's learned about you two, your talks with her, the words you taught her, your likes and dislikes, and these nicknames. " +
                            "She stays your pet, with her level and everything you've done for her.",
                        color = Palette.Text,
                        fontSize = 15.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        app.pocketcalc.ui.theme.SecondaryButton("Keep", Modifier.weight(1f)) { confirming = false }
                        app.pocketcalc.ui.theme.PrimaryButton("Forget", Modifier.weight(1f)) {
                            inVault({
                                it.forgetEverything()
                                Session.mind(context).run { forget(); memories.clearTalk() }
                            }) { if (keepsakes > 0) askingKeepsakes = true else onClose() }
                        }
                    }
                }
            }
            problem?.let { Text(it, color = Palette.RoseText, fontSize = 14.sp) }
        }
    }
}

/** Hide a note, a kiss, a hug or a flower with the pet for your partner to find. One waiting at a time. */
@Composable
private fun HideSomething(petName: String, notes: PetNotes.State, onHide: suspend (Hidden, String?) -> Boolean, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf(Hidden.NOTE) }
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    Dialog(onDismissRequest = onClose) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.clip(RoundedCornerShape(28.dp)).background(Palette.PlumHigh).border(1.dp, Palette.Stroke, RoundedCornerShape(28.dp)).padding(24.dp),
        ) {
            Text("Hide something with $petName", color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            val mine = notes.mine
            if (mine != null) {
                Text(
                    "Your ${mine.kind.title} ${mine.kind.emoji} is hidden. $petName will hand it over when your partner next visits her.",
                    color = Palette.Text,
                    fontSize = 15.sp,
                )
                Text("One at a time: you can hide another once it's found.", color = Palette.TextDim, fontSize = 14.sp)
                app.pocketcalc.ui.theme.SecondaryButton("OK", Modifier.fillMaxWidth()) { onClose() }
            } else {
                notes.mineFoundAt?.let { Text("Your last one was found ✓ ${dayAndTime(it)}", color = Palette.MintText, fontSize = 14.sp) }
                Text("$petName keeps it behind her back until your partner tickles it out of her.", color = Palette.TextDim, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (h in Hidden.entries) {
                        Text(
                            h.emoji,
                            fontSize = 24.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (h == kind) Palette.Rose.copy(alpha = 0.25f) else Card)
                                .border(1.dp, if (h == kind) Palette.Rose else Palette.Stroke, RoundedCornerShape(14.dp))
                                .press { kind = h }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
                Text(kind.title.replaceFirstChar { it.uppercase() }, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                val chars = text.codePointCount(0, text.length)
                if (kind == Hidden.NOTE) {
                    app.pocketcalc.ui.theme.Field(error = chars > PetNotes.MAX_CHARS) {
                        PrivateTextField(value = text, onValueChange = { text = it.take(PetNotes.MAX_CHARS * 2) }, hint = "A short note", singleLine = false, modifier = Modifier.fillMaxWidth())
                    }
                    Text("$chars / ${PetNotes.MAX_CHARS}", color = if (chars > PetNotes.MAX_CHARS) Palette.RoseText else Palette.TextDim, fontSize = 12.sp)
                }
                val words = if (kind == Hidden.NOTE) PetNotes.clean(text) else null
                val ready = !busy && (kind != Hidden.NOTE || (words != null && chars <= PetNotes.MAX_CHARS))
                app.pocketcalc.ui.theme.PrimaryButton("Hide it", Modifier.fillMaxWidth(), enabled = ready) {
                    busy = true
                    scope.launch {
                        if (onHide(kind, words)) onClose() else problem = "Couldn't hide it. Pair with your partner first."
                        busy = false
                    }
                }
            }
            problem?.let { Text(it, color = Palette.RoseText, fontSize = 14.sp) }
        }
    }
}

/** What your partner hid, opened. */
@Composable
private fun Opened(note: HiddenNote, petName: String, onClose: () -> Unit) {
    val context = LocalContext.current
    var from by remember { mutableStateOf("Your partner") }
    LaunchedEffect(Unit) {
        runCatching { withContext(Dispatchers.IO) { Session.pet(context).names.partner } }.getOrNull()?.let { from = it }
    }
    Dialog(onDismissRequest = onClose) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.clip(RoundedCornerShape(28.dp)).background(Palette.PlumHigh).border(1.dp, Palette.Rose.copy(alpha = 0.6f), RoundedCornerShape(28.dp)).padding(24.dp),
        ) {
            Text(note.kind.emoji, fontSize = 56.sp)
            Text(
                if (note.kind == Hidden.NOTE) "$from left you a note" else "$from left you ${note.kind.title}",
                color = Palette.Text,
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
            )
            note.text?.let { Text(it, color = Palette.Text, fontSize = 18.sp) }
            Text("$petName kept it safe for you. It's in your keepsakes now.", color = Palette.TextDim, fontSize = 13.sp)
            app.pocketcalc.ui.theme.PrimaryButton("Close", Modifier.fillMaxWidth()) { onClose() }
        }
    }
}

/** Everything your partner hid that you found, newest first. In the vault, on this phone only. */
@Composable
private fun Keepsakes(keepsakes: List<Keepsake>, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(28.dp))
                .background(Palette.PlumHigh)
                .border(1.dp, Palette.Stroke, RoundedCornerShape(28.dp))
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
        ) {
            Text("Keepsakes", color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            Text("Things your partner hid that you found. In your vault, on this phone only.", color = Palette.TextDim, fontSize = 14.sp)
            for (k in keepsakes) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(k.note.kind.emoji, fontSize = 26.sp)
                    Column {
                        Text(k.note.text ?: k.note.kind.title.replaceFirstChar { it.uppercase() }, color = Palette.Text, fontSize = 15.sp)
                        Text("Found ${dayAndTime(k.foundAt)}", color = Palette.TextDim, fontSize = 12.sp)
                    }
                }
            }
            app.pocketcalc.ui.theme.SecondaryButton("Close", Modifier.fillMaxWidth()) { onClose() }
        }
    }
}

private fun dayAndTime(ms: Long): String =
    java.time.format.DateTimeFormatter.ofPattern("d MMM, HH:mm").format(java.time.Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

@Composable
private fun Adopt(canAdopt: Boolean, bunny: Bunny?, onSettings: () -> Unit, onAdopt: (Species, String) -> Unit) {
    var chosen by remember { mutableStateOf(Species.BUNNY) }
    var name by remember { mutableStateOf("") }
    var clock by remember { mutableLongStateOf(0L) }
    val bunnyPreview = remember { BunnyPose() }
    val petPreview = remember { Pose(blush = 0.5f) }
    LaunchedEffect(Unit) { while (true) clock = withFrameMillis { it } }
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize().safeDrawingPadding().fadingScroll().padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Adopt a pet together", color = Palette.Bright, fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
            SettingsButton(onClick = onSettings)
        }
        Text("You both feed it, play with it and hug it. Every bit of care earns love points; it levels up and grows with them, and never dies.", color = Palette.TextDim)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cell = (maxWidth - 24.dp) / 3
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (row in Species.entries.chunked(3)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        for (species in row) {
                            val selected = species == chosen
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .width(cell)
                                    .press { chosen = species }
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(if (selected) Palette.PlumHigh else Card)
                                    .border(2.dp, if (selected) Palette.Rose else Palette.Stroke, RoundedCornerShape(18.dp))
                                    .padding(8.dp),
                            ) {
                                Canvas(Modifier.fillMaxWidth().aspectRatio(0.85f)) {
                                    val rig = bunny
                                    if (species == Species.BUNNY && rig != null) {
                                        bunnyPreview.timeMs = clock
                                        bunnyPreview.inhale = sin(clock / 2600.0 * 2 * PI).toFloat()
                                        bunnyPreview.headBob = sin(clock / 2600.0 * 2 * PI - 0.7).toFloat()
                                        rig.draw(this, bunnyPreview, Offset(size.width / 2f, size.height * 0.95f), size.height * 0.95f)
                                    } else {
                                        val unit = size.height / 2.3f
                                        val breathe = sin((clock + species.ordinal * 300) / 2400.0 * 2 * PI).toFloat() * 0.02f
                                        petPreview.squashX = 1f - breathe * 0.6f
                                        petPreview.squashY = 1f + breathe
                                        drawPet(species, petPreview, Offset(size.width / 2f, size.height * 0.9f - unit), unit)
                                    }
                                }
                                Text(species.title, color = Palette.Text, fontSize = 13.sp, fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
        app.pocketcalc.ui.theme.Field {
            PrivateTextField(value = name, onValueChange = { name = it.take(PetLogic.MAX_NAME) }, hint = "Name (you can change it later)", modifier = Modifier.fillMaxWidth())
        }
        app.pocketcalc.ui.theme.PrimaryButton(
            if (canAdopt) "Adopt ${name.trim().ifEmpty { "this ${chosen.title.lowercase()}" }}" else "Pair first",
            Modifier.fillMaxWidth(),
            enabled = canAdopt,
        ) { onAdopt(chosen, name) }
    }
}

/**
 * What she says, as in the design: a hand-drawn cream bubble outlined in the room's ink, its tail curling down at
 * her, the words in brush lettering. A new [line] pops in from the tail, springing past its size. Null [text]: she's
 * thinking of what to say, three ink dots bobbing one after another.
 *
 * Only the first [shown] letters can be seen yet, but all of them have their place from the start, so nothing shifts
 * as they appear; and when a line gets longer (her brain is still writing it) the bubble grows to fit.
 */
@Composable
private fun SpeechBubble(line: Int, text: String?, shown: Int, colors: RoomColors, modifier: Modifier) {
    AnimatedContent(
        line,
        transitionSpec = {
            (scaleIn(tween(260, easing = EaseOut), initialScale = 0.6f, transformOrigin = TransformOrigin(0.47f, 1f)) + fadeIn(tween(120))) togetherWith
                fadeOut(tween(120))
        },
        label = "says",
        modifier = modifier.fillMaxWidth().padding(horizontal = 64.dp),
    ) { shownLine ->
        // A line on its way out keeps its own last words while the next one pops in.
        val held = remember { arrayOf(text) }
        if (shownLine == line) held[0] = text
        val words = held[0]
        val inBubble = Modifier
            .fillMaxWidth()
            .drawWithCache {
                    val tail = 20.dp.toPx()
                    // Always the same number of wobbles, so the outline stretches as the bubble grows instead of
                    // being drawn afresh at every size.
                    val radius = 26.dp.toPx()
                    val round = 2 * (size.width + size.height - tail) - (8 - 2 * Math.PI.toFloat()) * radius
                    val body = wobblyPath(Wobble.closed(size.width, size.height - tail, radius, round / WOBBLES, 1.3.dp.toPx(), seed = 15))
                    // The tail: a curl down and to the left, from just left of the middle.
                    val x = size.width * 0.45f
                    val y = size.height - tail - 1.dp.toPx()
                    val curl = Path().apply {
                        moveTo(x, y)
                        cubicTo(x + 4.dp.toPx(), y + 9.dp.toPx(), x + 2.dp.toPx(), y + 15.dp.toPx(), x - 3.dp.toPx(), y + 21.dp.toPx())
                        cubicTo(x + 8.dp.toPx(), y + 18.dp.toPx(), x + 14.dp.toPx(), y + 10.dp.toPx(), x + 17.dp.toPx(), y)
                    }
                    val edge = Stroke(width = 1.92.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val seam = 5.dp.toPx()
                    onDrawBehind {
                        drawPath(body, Palette.Cream)
                        drawPath(curl, Palette.Cream)
                        drawPath(body, colors.ink, style = edge)
                        // Hide the outline where the tail joins, then ink the tail.
                        drawLine(Palette.Cream, Offset(x + 2.dp.toPx(), y), Offset(x + 15.dp.toPx(), y), seam)
                        drawPath(curl, colors.ink, style = edge)
                    }
                }
                .animateContentSize(tween(240, easing = EaseInOut))
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp)
        if (words == null) {
            ThinkingDots(colors.ink, inBubble)
        } else {
            // Never half an emoji: they're two letters long, or more.
            var end = if (shownLine == line) shown.coerceIn(0, words.length) else words.length
            if (end in 1 until words.length && words[end].isLowSurrogate()) end++
            val letters = remember(words, end) {
                buildAnnotatedString {
                    append(words)
                    if (end < words.length) addStyle(SpanStyle(color = Color.Transparent), end, words.length)
                }
            }
            Text(letters, color = BubbleText, fontSize = 21.sp, lineHeight = 23.sp, fontFamily = Hand, textAlign = TextAlign.Center, modifier = inBubble)
        }
    }
}

/** Three dots in the room's ink, bobbing one after another, one line of her words tall. Still with "Remove animations". */
@Composable
private fun ThinkingDots(ink: Color, modifier: Modifier) {
    val calm = LocalCalm.current
    val time by rememberInfiniteTransition(label = "thinking").animateFloat(
        0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "t",
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.height(23.dp),
    ) {
        repeat(3) { i ->
            Box(
                Modifier
                    .size(8.dp)
                    .graphicsLayer {
                        if (calm) return@graphicsLayer
                        val phase = ((time - i * 0.18f) % 1f + 1f) % 1f
                        translationY = -(1f - kotlin.math.cos(phase * 2 * Math.PI).toFloat()) / 2f * 5.dp.toPx()
                    }
                    .clip(CircleShape)
                    .background(ink),
            )
        }
    }
}

/**
 * A need, as in the design: its name in brush lettering over a hand-drawn bar filled with a zigzag scribble (mint
 * while it's fine, pink when it's low). The scribble glides to a new value on a slow spring instead of jumping.
 */
@Composable
private fun Meter(label: String, value: Int, colors: RoomColors, seed: Int, modifier: Modifier) {
    Column(modifier) {
        Text(label, color = colors.panelText, fontSize = 19.sp, lineHeight = 22.sp, fontFamily = Hand, maxLines = 1)
        ScribbleBar(value / 100f, if (value < 45) colors.full else colors.meter, colors.ink, seed, Modifier.padding(top = 2.dp).fillMaxWidth())
    }
}

/** The meters' bar: [fraction] of it filled with a zigzag scribble, gliding to a new value on a slow spring. */
@Composable
internal fun ScribbleBar(fraction: Float, color: Color, ink: Color, seed: Int, modifier: Modifier) {
    val shown by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(700, easing = EaseInOut), label = "meter")
    Spacer(
        modifier
            .height(15.dp)
            .drawWithCache {
                val inset = 2.dp.toPx()
                val zig = Path().apply {
                    val step = 5.5.dp.toPx()
                    var x = inset
                    var up = false
                    moveTo(x, size.height - inset)
                    while (x < size.width + step) {
                        x += step
                        lineTo(x, if (up) size.height - inset else inset)
                        up = !up
                    }
                }
                val outline = wobblyPath(Wobble.closed(size.width, size.height, size.height / 2f, 8.dp.toPx(), 0.7.dp.toPx(), seed))
                val scribble = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val edge = Stroke(width = 2.2.dp.toPx())
                onDrawBehind {
                    clipRect(right = size.width * shown) { clipPath(outline) { drawPath(zig, color, style = scribble) } }
                    drawPath(outline, ink, style = edge)
                }
            },
    )
}

/** Feed, play or hug: a hand-drawn pill whose outline redraws itself when tapped. */
@Composable
private fun CareButton(text: String, fill: Color, textColor: Color, inkColor: Color, enabled: Boolean, seed: Int, modifier: Modifier, onClick: () -> Unit) {
    val ink = rememberInk()
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(54.dp)
            .press(enabled = enabled, ink = ink, onClick = onClick)
            .alpha(if (enabled) 1f else 0.75f)
            .inkShape(fill, inkColor, ink, 27.dp, seed),
    ) { Text(text, color = textColor, fontSize = 29.sp, lineHeight = 33.sp, fontFamily = Hand, maxLines = 1) }
}

private val BubbleText = Color(0xFF3A1F38)
