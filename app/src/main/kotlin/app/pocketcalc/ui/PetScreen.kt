package app.pocketcalc.ui

import app.pocketcalc.ui.theme.press
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.LoveGradient
import app.pocketcalc.pet.DailyGoals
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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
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

private val Room = Brush.verticalGradient(listOf(Color(0xFF2A1F3D), Color(0xFF1A1426), Color(0xFF120E1A)))
private val Floor = Color(0xFF241B33)
private val Card = Palette.Glass
private const val DOUBLE_TAP_MS = 320L
private const val HUG_MS = 450L

/** A floating emoji (heart, Zzz, food…) in pet-area pixels, measured once when it's made. */
private class Floater(val text: TextLayoutResult, val from: Offset, val to: Offset, val born: Long, val life: Long)

/**
 * The pet you raise together. Everything it does is drawn live, so it can react the instant you
 * touch it: eyes follow your finger, a poke squishes it, a double tap makes it jump, holding hugs it
 * and stroking it pets it. Feeding, playing, hugging and petting are shared with your partner, whose
 * pet reacts too, live if you're both looking.
 */
@Composable
fun PetScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }
    val brain: PetVoice = remember { RuleBrain() }
    val bunny = remember { runCatching { Bunny.load(context) }.getOrNull() }
    var messenger by remember { mutableStateOf<Messenger?>(null) }
    var pet by remember { mutableStateOf<PetState?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var canCare by remember { mutableStateOf(false) }

    // Her body: planned moves plus springs. The other pets borrow its pose too, through one reused Pose.
    val motion = remember { BunnyMotion() }
    // Her unpredictability: idle activities, rare moments, when she talks.
    val whims = remember { PetWhims() }
    // Kinds of care either of you has ever given her: the first of each always gets a word.
    val careSeen = remember { HashSet<Care>() }
    val petPose = remember { Pose() }
    // Her clock, bumped once a frame so only the pet redraws.
    var clock by remember { mutableLongStateOf(0L) }
    val floaters = remember { ArrayList<Floater>() }
    var bubble by remember { mutableStateOf<String?>(null) }
    val recent = remember { ArrayDeque<String>() }
    var area by remember { mutableStateOf(IntSize.Zero) }
    var stroked by remember { mutableStateOf(0f) }
    var lastPetSent by remember { mutableLongStateOf(0L) }
    var lastTapAt by remember { mutableLongStateOf(0L) }
    var bubbleJob by remember { mutableStateOf<Job?>(null) }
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

    fun float(emoji: String, count: Int = 1, rise: Float = 0.5f, life: Long = 1400) {
        val w = area.width.toFloat()
        val h = area.height.toFloat()
        repeat(count) {
            val start = Offset(w / 2 + (Random.nextFloat() - 0.5f) * w * 0.3f, h * 0.45f)
            val text = textMeasurer.measure(emoji, TextStyle(fontSize = (26f + Random.nextFloat() * 10f).sp))
            floaters += Floater(text, start, start + Offset((Random.nextFloat() - 0.5f) * w * 0.3f, -h * rise), clock + it * 120L, life)
        }
    }

    fun react(anim: Anim) {
        motion.play(anim)
        when (anim) {
            Anim.NUZZLE, Anim.HEART_EYES, Anim.BLUSH -> float("💕", count = 5)
            Anim.YAWN, Anim.SLEEP -> float("💤", count = 2, rise = 0.35f, life = 1800)
            else -> Unit
        }
    }

    // The bubble clears itself, so the screen doesn't have to check the time every frame.
    fun showBubble(text: String, millis: Long) {
        bubble = text
        bubbleJob?.cancel()
        bubbleJob = scope.launch {
            delay(millis)
            bubble = null
        }
    }

    fun speak(cue: PetCue, by: By) {
        val state = pet ?: return
        scope.launch {
            val reply = withContext(Dispatchers.Default) { brain.react(state, cue, by, LocalTime.now().hour, recent.toList()) }
            showBubble(if (reply.emote.isEmpty()) reply.say else "${reply.say} ${reply.emote}", 3_500)
            recent.addLast(reply.say)
            while (recent.size > 3) recent.removeFirst()
            // A rare moment is worth seeing through: her reply doesn't cut it short.
            if (!motion.inRareMoment) react(reply.anim)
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
        val rare = whims.rareMoment()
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
            var last = -1L
            var lastZ = 0L
            var moodCheckedAt = -10_000L
            var sleepy = false
            var nextIdleAt = 0L
            while (true) {
                val nanos = withFrameNanos { it }
                if (last >= 0) motion.advance((nanos - last) / 1_000_000_000f)
                last = nanos
                val now = motion.pose.timeMs
                clock = now
                var i = floaters.size - 1
                while (i >= 0) {
                    if (now > floaters[i].born + floaters[i].life) floaters.removeAt(i)
                    i--
                }
                if (now - moodCheckedAt > 2_000) {
                    moodCheckedAt = now
                    pet?.mood(LocalTime.now().hour)?.let { mood ->
                        sleepy = mood == Mood.SLEEPY
                        feel(motion, mood)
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
                    motion.startIdle(whims.idle(hour, state.energy, state.mood(hour)))
                    nextIdleAt = now + whims.idleMillis()
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        val chat = withContext(Dispatchers.IO) { Session.messenger(context) }
        messenger = chat
        reload()
        speak(PetCue.OPENED_APP, By.YOU)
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
            reload()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Room)
            // Watch every touch on the screen without taking it, so the eyes can follow the finger.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val point = event.changes.firstOrNull()?.position ?: continue
                        val cx = size.width / 2f
                        val cy = size.height * 0.32f
                        motion.lookAt((point.x - cx) / (size.width / 2f), (point.y - cy) / (size.height / 2f))
                    }
                }
            },
    ) {
        if (!loaded) return@Box
        val state = pet
        if (state == null) {
            Adopt(canCare, bunny, onBack) { species, name ->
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

        val hour = LocalTime.now().hour
        val mood = state.mood(hour)
        // The thing she's hiding, measured once.
        val peek = remember(notes.forMe?.kind, revealing) {
            notes.forMe?.takeIf { !revealing }?.let { textMeasurer.measure(it.kind.emoji, TextStyle(fontSize = 40.sp)) }
        }

        // Where she stands and how tall she is, in pet-area pixels.
        fun ground(width: Float, height: Float) = Offset(width / 2f, height * 0.88f)
        fun bunnyHeight(width: Float, height: Float) = minOf(height * 0.95f, width * 1.1f) * state.stage.scale

        /** Which side of her a finger is on: -1 (our left) .. 1. */
        fun side(x: Float, ground: Offset, height: Float) = ((x - ground.x) / (260f * height / 900f)).coerceIn(-1f, 1f)

        fun showFace(face: BunnyFace, millis: Long) = motion.showFace(face, millis.toInt())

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

        fun tapped(part: BunnyPart) {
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

        fun strokeEnded() {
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

        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    Chip("Nicknames") { showingNames = true }
                    Chip("Hide something") { showingHide = true }
                    if (notes.keepsakes.isNotEmpty()) Chip("Keepsakes") { showingKeepsakes = true }
                }
                if (state.streak > 0) Chip("\uD83D\uDD25 ${state.streak}") {}
            }
            Text(state.name, color = Palette.Text, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.align(Alignment.CenterHorizontally))
            Text(
                "${state.stage.id.replaceFirstChar { it.uppercase() }} ${state.species.title.lowercase()} · feeling ${mood.id}",
                color = Palette.TextDim,
                fontSize = 14.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            LevelBar(state, Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp))

            // The pet's corner of the room. One handler for every touch, so the pet reacts the moment a finger lands.
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .onSizeChanged { area = it }
                    .pointerInput(state.species, state.stage) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val ground = ground(size.width.toFloat(), size.height.toFloat())
                            val height = bunnyHeight(size.width.toFloat(), size.height.toFloat())
                            val rig = bunny?.takeIf { state.species == Species.BUNNY }
                            // The other pets react to a touch anywhere on them the way the bunny's belly does.
                            val part = rig?.hit(down.position, ground, height) ?: BunnyPart.BELLY
                            if (part != BunnyPart.NONE) {
                                buzz(HapticFeedbackConstants.KEYBOARD_TAP)
                                // The instant a finger lands she's pushed in, away from it (an ear flicks).
                                motion.poke(part, side(down.position.x, ground, height))
                            }
                            var travelled = 0f
                            var hugged = false
                            var released = false
                            var stroking = false
                            var lastMove = down.uptimeMillis
                            while (!released) {
                                val event = withTimeoutOrNull(16L) { awaitPointerEvent() }
                                if (event != null) {
                                    val change = event.changes.firstOrNull { it.id == down.id }
                                    if (change == null || !change.pressed) {
                                        released = true
                                    } else {
                                        val delta = change.position - change.previousPosition
                                        travelled += abs(delta.x) + abs(delta.y)
                                        if (travelled > viewConfiguration.touchSlop && !hugged) {
                                            change.consume()
                                            stroking = true
                                            motion.hold(0f)
                                            stroke(delta, change.position, change.uptimeMillis - lastMove, ground, height)
                                            lastMove = change.uptimeMillis
                                        }
                                    }
                                }
                                // Holding builds up: a slow squeeze and a blush, then the hug.
                                if (!released && !hugged && !stroking && part != BunnyPart.NONE) {
                                    val held = SystemClock.uptimeMillis() - down.uptimeMillis
                                    motion.hold((held / HUG_MS.toFloat()).coerceAtMost(1f))
                                    if (held >= HUG_MS) {
                                        hugged = true
                                        motion.hold(0f)
                                        hug()
                                    }
                                }
                            }
                            // Let go: the squeeze springs back like jelly.
                            motion.hold(0f)
                            when {
                                stroking -> strokeEnded()
                                !hugged && part != BunnyPart.NONE -> tapped(part)
                            }
                        }
                    },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val now = clock
                    drawOval(Floor, Offset(size.width * 0.1f, size.height * 0.78f), androidx.compose.ui.geometry.Size(size.width * 0.8f, size.height * 0.16f))
                    peek?.let { item ->
                        val h = bunnyHeight(size.width, size.height)
                        val g = ground(size.width, size.height)
                        drawText(item, topLeft = Offset(g.x + h * 0.11f, g.y - h * 0.33f + sin(now / 420.0).toFloat() * h * 0.01f))
                    }
                    val rig = bunny
                    if (state.species == Species.BUNNY && rig != null) {
                        rig.draw(this, motion.pose, ground(size.width, size.height), bunnyHeight(size.width, size.height))
                    } else {
                        val unit = minOf(size.width / 1.9f, size.height / 2.3f) * state.stage.scale
                        petPose.follow(motion.pose, state.species)
                        drawPet(state.species, petPose, Offset(size.width / 2f, size.height * 0.86f - unit), unit)
                    }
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
                bubble?.let { text ->
                    Text(
                        text,
                        color = Color(0xFF2A1F3D),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 32.dp, vertical = 8.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(24.dp)).background(Card).padding(16.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Meter("🍓", "Full", 100 - state.hunger, Color(0xFFFF8A65), Modifier.weight(1f))
                    Meter("💛", "Happy", state.happiness, Color(0xFFFFD54F), Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Meter("⚡", "Energy", state.energy, Color(0xFF81D4FA), Modifier.weight(1f))
                    Meter("💕", "Bond", state.bond, Accent, Modifier.weight(1f))
                }
                Goals(state.goals)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Action("🍓", "Feed", canCare, Modifier.weight(1f)) {
                        float("🍓", rise = 0.15f, life = 700)
                        val why = touchReason(Care.FEED)
                        move(Anim.EAT)
                        care(Care.FEED)
                        say(PetCue.FED, By.YOU, why)
                    }
                    Action("🎾", "Play", canCare, Modifier.weight(1f)) {
                        float("🎾", rise = 0.6f, life = 900)
                        val why = touchReason(Care.PLAY)
                        move(Anim.JUMP)
                        care(Care.PLAY)
                        say(PetCue.PLAYED, By.YOU, why)
                    }
                    Action("🤗", "Hug", canCare, Modifier.weight(1f)) {
                        val why = touchReason(Care.HUG)
                        move(Anim.HEART_EYES)
                        care(Care.HUG)
                        say(PetCue.HUGGED, By.YOU, why)
                    }
                }
                Text("Tap, double-tap, hold or stroke me!", color = Color.Gray, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
        }
        if (showingNames) PetNames(state.name, notes.keepsakes.size, { forgetKeepsakes() }) { showingNames = false }
        if (showingHide) HideSomething(state.name, notes, { kind, text -> hide(kind, text) }) { showingHide = false }
        if (showingKeepsakes) Keepsakes(notes.keepsakes) { showingKeepsakes = false }
        opened?.let { note -> Opened(note, state.name) { opened = null } }
    }
}

/** Her mood sets her resting face, how her ears hang and how lively she breathes. */
private fun feel(motion: BunnyMotion, mood: Mood) {
    motion.mood = BunnyFace.of(mood)
    motion.droop = when (mood) {
        Mood.SAD -> 1f
        Mood.SLEEPY -> 0.65f
        Mood.HUNGRY, Mood.WORRIED -> 0.3f
        else -> 0f
    }
    motion.energy = when (mood) {
        Mood.EXCITED, Mood.PLAYFUL -> 1.5f
        Mood.SLEEPY -> 0.55f
        Mood.SAD -> 0.7f
        else -> 1f
    }
}

/** The other pets move with the same body as the bunny: this copies its pose into theirs, in place. */
private fun Pose.follow(p: BunnyPose, species: Species) {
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
    var problem by remember { mutableStateOf<String?>(null) }

    fun <T> inVault(work: (PetKeeper) -> T, then: (T) -> Unit) {
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { work(Session.pet(context)) } }
                .onSuccess(then)
                .onFailure { problem = "Couldn't reach the vault. Lock and unlock, then try again." }
        }
    }

    LaunchedEffect(Unit) {
        inVault({ it.names }) { names ->
            you = names.you.orEmpty()
            partner = names.partner.orEmpty()
            loaded = true
        }
    }
    Dialog(onDismissRequest = onClose) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.clip(RoundedCornerShape(28.dp)).background(Palette.PlumHigh).border(1.dp, Palette.Stroke, RoundedCornerShape(28.dp)).padding(22.dp),
        ) {
            Text("What $petName calls you", color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            Text("Optional. Kept in your vault on this phone only.", color = Palette.TextDim, fontSize = 14.sp)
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
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        app.pocketcalc.ui.theme.SecondaryButton("Keep them", Modifier.weight(1f)) { onClose() }
                        app.pocketcalc.ui.theme.PrimaryButton("Delete them", Modifier.weight(1f)) {
                            scope.launch {
                                runCatching { onForgetKeepsakes() }.onFailure { problem = "Couldn't delete them. Try again." }.onSuccess { onClose() }
                            }
                        }
                    }
                } else if (!confirming) {
                    app.pocketcalc.ui.theme.PrimaryButton("Save", Modifier.fillMaxWidth()) { inVault({ it.names = Names(you, partner) }) { onClose() } }
                    app.pocketcalc.ui.theme.SecondaryButton("Forget everything", Modifier.fillMaxWidth(), color = Palette.Rose) { confirming = true }
                } else {
                    Text(
                        "$petName forgets what she's learned about you two, the words you taught her, your likes and dislikes, and these nicknames. " +
                            "She stays your pet, with her level and everything you've done for her.",
                        color = Palette.Text,
                        fontSize = 15.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        app.pocketcalc.ui.theme.SecondaryButton("Keep it", Modifier.weight(1f)) { confirming = false }
                        app.pocketcalc.ui.theme.PrimaryButton("Forget", Modifier.weight(1f)) {
                            inVault({ it.forgetEverything() }) { if (keepsakes > 0) askingKeepsakes = true else onClose() }
                        }
                    }
                }
            }
            problem?.let { Text(it, color = Palette.Rose, fontSize = 14.sp) }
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
            modifier = Modifier.clip(RoundedCornerShape(28.dp)).background(Palette.PlumHigh).border(1.dp, Palette.Stroke, RoundedCornerShape(28.dp)).padding(22.dp),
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
                notes.mineFoundAt?.let { Text("Your last one was found ✓ ${dayAndTime(it)}", color = Palette.Mint, fontSize = 14.sp) }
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
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
                Text(kind.title.replaceFirstChar { it.uppercase() }, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                val chars = text.codePointCount(0, text.length)
                if (kind == Hidden.NOTE) {
                    app.pocketcalc.ui.theme.Field(error = chars > PetNotes.MAX_CHARS) {
                        PrivateTextField(value = text, onValueChange = { text = it.take(PetNotes.MAX_CHARS * 2) }, hint = "A short note", singleLine = false, modifier = Modifier.fillMaxWidth())
                    }
                    Text("$chars / ${PetNotes.MAX_CHARS}", color = if (chars > PetNotes.MAX_CHARS) Palette.Rose else Palette.TextDim, fontSize = 12.sp)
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
            problem?.let { Text(it, color = Palette.Rose, fontSize = 14.sp) }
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
                .padding(22.dp),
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
private fun Adopt(canAdopt: Boolean, bunny: Bunny?, onBack: () -> Unit, onAdopt: (Species, String) -> Unit) {
    var chosen by remember { mutableStateOf(Species.BUNNY) }
    var name by remember { mutableStateOf("") }
    var clock by remember { mutableLongStateOf(0L) }
    val bunnyPreview = remember { BunnyPose() }
    val petPreview = remember { Pose(blush = 0.5f) }
    LaunchedEffect(Unit) { while (true) clock = withFrameMillis { it } }
    Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
    ) {
        Text("Adopt a pet together", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(top = 8.dp))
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
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(if (selected) Palette.PlumHigh else Card)
                                    .border(2.dp, if (selected) Palette.Rose else Palette.Stroke, RoundedCornerShape(18.dp))
                                    .press(scale = 0.95f) { chosen = species }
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
            if (canAdopt) "Adopt ${name.trim().ifEmpty { "this ${chosen.title.lowercase()}" }}" else "Pair with your partner first",
            Modifier.fillMaxWidth(),
            enabled = canAdopt,
        ) { onAdopt(chosen, name) }
    }
}

@Composable
private fun Chip(text: String, onClick: () -> Unit) {
    Text(
        text,
        color = Palette.Text,
        fontSize = 15.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(Card).border(1.dp, Palette.Stroke, RoundedCornerShape(20.dp)).press(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

@Composable
private fun Meter(icon: String, label: String, value: Int, color: Color, modifier: Modifier) {
    // Bars glide to their new value instead of jumping.
    val shown by animateFloatAsState(value.coerceIn(0, 100) / 100f, tween(700), label = "meter")
    Column(modifier) {
        Row {
            Text("$icon $label", color = Palette.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text("$value", color = Palette.TextFaint, fontSize = 12.sp)
        }
        Box(Modifier.padding(top = 3.dp).fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Palette.Stroke)) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(shown)
                    .clip(RoundedCornerShape(4.dp))
                    .background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(color.copy(alpha = 0.7f), color))),
            )
        }
    }
}

/** The level, and a bar of love points towards the next one. */
@Composable
private fun LevelBar(state: PetState, modifier: Modifier) {
    val (into, need) = state.levelProgress
    val shown by animateFloatAsState(into.toFloat() / need.coerceAtLeast(1), tween(900), label = "xp")
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Text(
            "Lv ${state.level}",
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.ExtraBold,
            modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(LoveGradient).padding(horizontal = 10.dp, vertical = 3.dp),
        )
        Box(Modifier.padding(horizontal = 10.dp).width(150.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Palette.Stroke)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(shown).clip(RoundedCornerShape(4.dp)).background(LoveGradient))
        }
        Text("$into / $need", color = Palette.TextDim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Today's three shared goals; finishing all of them gives a bonus. */
@Composable
private fun Goals(goals: DailyGoals) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Today", color = Palette.TextDim, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Goal("\uD83C\uDF53 Fed", goals.fed)
        Goal("\uD83C\uDFBE Played", goals.played)
        Goal("\uD83D\uDC9E Both", goals.both)
        Spacer(Modifier.weight(1f))
        Text(
            if (goals.all) "+${PetLogic.GOALS_BONUS} \u2713" else "${goals.done}/3",
            color = if (goals.all) Palette.Mint else Palette.TextFaint,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun Goal(label: String, done: Boolean) {
    val lit by animateFloatAsState(if (done) 1f else 0f, tween(400), label = "goal")
    Text(
        label,
        color = Palette.Text.copy(alpha = 0.55f + 0.45f * lit),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Palette.Mint.copy(alpha = 0.22f * lit))
            .border(1.dp, if (done) Palette.Mint.copy(alpha = 0.6f) else Palette.Stroke, RoundedCornerShape(10.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    )
}

@Composable
private fun Action(icon: String, label: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .clip(RoundedCornerShape(18.dp))
            .background(Palette.PlumHigh)
            .border(1.dp, Palette.Stroke, RoundedCornerShape(18.dp))
            .press(enabled = enabled, scale = 0.9f, onClick = onClick)
            .padding(vertical = 10.dp),
    ) {
        Text(icon, fontSize = 24.sp)
        Text(label, color = Palette.Text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}
