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
import app.pocketcalc.pet.PetVoice
import app.pocketcalc.pet.PetCue
import app.pocketcalc.pet.PetLogic
import app.pocketcalc.pet.PetState
import app.pocketcalc.pet.Pose
import app.pocketcalc.pet.RuleBrain
import app.pocketcalc.pet.Species
import app.pocketcalc.pet.Bunny
import app.pocketcalc.pet.BunnyFace
import app.pocketcalc.pet.BunnyInput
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

/** A floating emoji (heart, Zzz, food…) in pet-area pixels. */
private class Floater(val emoji: String, val from: Offset, val to: Offset, val born: Long, val life: Long, val size: Float)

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

    // Animation state.
    val squash = remember { Animatable(1f) }
    val lift = remember { Animatable(0f) }
    val tilt = remember { Animatable(0f) }
    val arm = remember { Animatable(0f) }
    var clock by remember { mutableLongStateOf(0L) }
    var face by remember { mutableStateOf<Pair<Eyes, Mouth>?>(null) }
    var faceUntil by remember { mutableLongStateOf(0L) }
    var blush by remember { mutableStateOf(0.45f) }
    var lookTarget by remember { mutableStateOf(Offset.Zero) }
    var look by remember { mutableStateOf(Offset.Zero) }
    var lastTouch by remember { mutableLongStateOf(0L) }
    var nextBlink by remember { mutableLongStateOf(2_000L) }
    var chewing by remember { mutableLongStateOf(0L) }
    val floaters = remember { mutableStateListOf<Floater>() }
    var bubble by remember { mutableStateOf<String?>(null) }
    val recent = remember { ArrayDeque<String>() }
    var area by remember { mutableStateOf(IntSize.Zero) }
    var stroked by remember { mutableStateOf(0f) }
    var lastPetSent by remember { mutableLongStateOf(0L) }
    // Touch: how far a held press has squeezed the pet, how far a stroke leans it, and a face the touch asked for.
    var holdSquash by remember { mutableFloatStateOf(0f) }
    var pressing by remember { mutableStateOf(false) }
    var stroking by remember { mutableStateOf(false) }
    var lean by remember { mutableFloatStateOf(0f) }
    var touchFace by remember { mutableStateOf<BunnyFace?>(null) }
    var touchFaceUntil by remember { mutableLongStateOf(0L) }
    var lastTapAt by remember { mutableLongStateOf(0L) }
    var bubbleJob by remember { mutableStateOf<Job?>(null) }
    var showingNames by remember { mutableStateOf(false) }
    val textMeasurer = rememberTextMeasurer()
    val view = LocalView.current

    fun express(eyes: Eyes, mouth: Mouth, millis: Long) {
        face = eyes to mouth
        faceUntil = clock + millis
    }

    fun float(emoji: String, count: Int = 1, rise: Float = 0.5f, life: Long = 1400) {
        val w = area.width.toFloat()
        val h = area.height.toFloat()
        repeat(count) {
            val start = Offset(w / 2 + (Random.nextFloat() - 0.5f) * w * 0.3f, h * 0.45f)
            floaters += Floater(emoji, start, start + Offset((Random.nextFloat() - 0.5f) * w * 0.3f, -h * rise), clock + it * 120L, life, 26f + Random.nextFloat() * 10f)
        }
    }

    fun react(anim: Anim) {
        scope.launch {
            when (anim) {
                Anim.JUMP, Anim.BOUNCE -> {
                    lift.animateTo(if (anim == Anim.JUMP) 0.35f else 0.15f, tween(200, easing = FastOutSlowInEasing))
                    lift.animateTo(0f, tween(220))
                    squash.snapTo(0.86f)
                    squash.animateTo(1f, spring(dampingRatio = 0.3f, stiffness = 420f))
                }
                Anim.SPIN, Anim.DANCE -> {
                    repeat(if (anim == Anim.DANCE) 3 else 1) {
                        tilt.animateTo(14f, tween(140))
                        tilt.animateTo(-14f, tween(180))
                    }
                    tilt.animateTo(0f, spring(dampingRatio = 0.35f, stiffness = 300f))
                }
                Anim.WIGGLE -> {
                    squash.snapTo(0.82f)
                    squash.animateTo(1f, spring(dampingRatio = 0.25f, stiffness = 500f))
                }
                Anim.NUZZLE, Anim.HEART_EYES, Anim.BLUSH -> {
                    blush = 1f
                    express(if (anim == Anim.HEART_EYES) Eyes.HEART else Eyes.HAPPY, Mouth.CAT, 1600)
                    float("💕", count = 5)
                    tilt.animateTo(10f, tween(160))
                    tilt.animateTo(0f, spring(dampingRatio = 0.3f, stiffness = 250f))
                    delay(1400)
                    blush = 0.45f
                }
                Anim.WAVE -> {
                    repeat(2) {
                        arm.animateTo(70f, tween(180))
                        arm.animateTo(20f, tween(180))
                    }
                    arm.animateTo(0f, tween(200))
                }
                Anim.EAT -> {
                    chewing = clock + 1400
                    express(Eyes.HAPPY, Mouth.OPEN, 1400)
                }
                Anim.YAWN, Anim.SLEEP -> {
                    express(Eyes.CLOSED, Mouth.O, 1500)
                    float("💤", count = 2, rise = 0.35f, life = 1800)
                }
                Anim.CRY -> express(Eyes.SAD, Mouth.FLAT, 1600)
                Anim.HIDE -> {
                    squash.animateTo(0.8f, tween(200))
                    delay(500)
                    squash.animateTo(1f, spring(dampingRatio = 0.4f, stiffness = 300f))
                }
                Anim.LOOK_AROUND -> {
                    lookTarget = Offset(-1f, 0f)
                    delay(500)
                    lookTarget = Offset(1f, 0f)
                    delay(500)
                    lookTarget = Offset.Zero
                }
            }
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
            react(reply.anim)
        }
    }

    suspend fun reload() {
        val chat = messenger ?: return
        val events = withContext(Dispatchers.IO) { chat.petEvents() }
        val before = pet
        pet = PetLogic.state(events, System.currentTimeMillis(), zone)
        canCare = withContext(Dispatchers.IO) { chat.status().canSend }
        val now = pet
        if (before != null && now != null && now.level > before.level) {
            // Level up: a shower of stars, and the pet says so.
            float("\u2B50", count = 5, rise = 0.8f, life = 1_600)
            float("\u2728", count = 4, rise = 0.6f, life = 1_400)
            react(Anim.DANCE)
            speak(PetCue.LEVEL_UP, By.NONE)
        }
        if (before != null && now != null && now.streak > before.streak && now.streak in listOf(3, 7, 14, 30, 50, 100, 365)) {
            speak(PetCue.STREAK_MILESTONE, By.NONE)
        }
        loaded = true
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

    // Every frame: eyes ease toward where they look (the finger, or a wander), blinks, floaters fade, Zzz while sleepy.
    LaunchedEffect(Unit) {
        var lastWander = 0L
        var lastZ = 0L
        var sleepy = false
        var moodCheckedAt = 0L
        while (true) {
            clock = withFrameMillis { it }
            if (clock - lastTouch > 3_000 && clock - lastWander > 4_000) {
                lastWander = clock
                lookTarget = Offset(Random.nextFloat() * 1.4f - 0.7f, Random.nextFloat() * 0.6f - 0.3f)
            }
            // Eyes lock onto a finger quickly, and drift lazily when left alone.
            val follow = if (clock - lastTouch < 800) 0.4f else 0.12f
            look = Offset(look.x + (lookTarget.x - look.x) * follow, look.y + (lookTarget.y - look.y) * follow)
            if (!stroking) lean = if (abs(lean) < 0.05f) 0f else lean * 0.86f
            if (!pressing && clock > faceUntil) blush += (0.45f - blush) * 0.05f
            if (clock > nextBlink + 140) nextBlink = clock + 2_200 + Random.nextLong(3_000)
            floaters.removeAll { clock > it.born + it.life }
            if (clock - moodCheckedAt > 2_000) {
                moodCheckedAt = clock
                sleepy = pet?.mood(LocalTime.now().hour) == Mood.SLEEPY
            }
            if (sleepy && clock - lastZ > 2_500) {
                lastZ = clock
                float("💤", rise = 0.3f, life = 2000)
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
        launch {
            chat.partnerPet.collect { event ->
                when (event.care) {
                    Care.FEED -> speak(PetCue.FED, By.PARTNER)
                    Care.PLAY -> speak(PetCue.PLAYED, By.PARTNER)
                    Care.HUG -> speak(PetCue.HUGGED, By.PARTNER)
                    Care.PET -> speak(PetCue.PETTED, By.PARTNER)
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
                        lookTarget = Offset(((point.x - cx) / (size.width / 2f)).coerceIn(-1f, 1f), ((point.y - cy) / (size.height / 2f)).coerceIn(-1f, 1f))
                        lastTouch = clock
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

        // Everything that changes every frame is worked out while drawing, so only the pet redraws, not the screen.
        fun frame(now: Long): Pair<Pose, BunnyInput> {
            val breathe = sin(now / 2400.0 * 2 * PI).toFloat() * 0.022f
            val blink = if (now in nextBlink..nextBlink + 140) 1f else 0f
            val (eyes, mouth) = face?.takeIf { now < faceUntil } ?: when (mood) {
                Mood.SLEEPY -> Eyes.CLOSED to Mouth.SMILE
                Mood.SAD -> Eyes.SAD to Mouth.FLAT
                Mood.HUNGRY -> Eyes.OPEN to Mouth.O
                Mood.LOVING -> Eyes.HAPPY to Mouth.CAT
                else -> Eyes.OPEN to if (state.species == Species.CAT) Mouth.CAT else Mouth.SMILE
            }
            val chewMouth = if (now < chewing) (if ((now / 180) % 2 == 0L) Mouth.OPEN else Mouth.CAT) else mouth
            val squashY = squash.value * (1f - holdSquash)
            val pose = Pose(
                squashX = 2f - squashY - breathe * 0.6f,
                squashY = squashY + breathe,
                tilt = tilt.value + lean,
                lift = lift.value,
                lookX = look.x,
                lookY = look.y,
                blink = blink,
                eyes = eyes,
                mouth = chewMouth,
                blush = blush,
                arm = arm.value,
                tail = sin(now / 500.0).toFloat() * 10f,
                earDroop = if (mood == Mood.SAD || mood == Mood.SLEEPY) 0.6f else 0f,
            )
            // The bunny has a face for each feeling; what's happening this moment wins over the mood.
            val touched = touchFace?.takeIf { now < touchFaceUntil }
            val bunnyFace = when {
                now < chewing -> BunnyFace.EATING
                touched != null -> touched
                face != null && now < faceUntil -> when (eyes) {
                    Eyes.HEART -> BunnyFace.LOVING
                    Eyes.SURPRISED -> BunnyFace.SURPRISED
                    Eyes.CLOSED -> BunnyFace.SLEEPY
                    Eyes.SAD -> BunnyFace.SAD
                    Eyes.HAPPY -> if (mouth == Mouth.OPEN) BunnyFace.EATING else BunnyFace.CALM
                    Eyes.OPEN -> BunnyFace.of(mood)
                }
                else -> BunnyFace.of(mood)
            }
            val input = BunnyInput(
                squashX = 2f - squashY,
                squashY = squashY,
                lift = lift.value * 420f,
                tilt = tilt.value + lean,
                lookX = look.x,
                lookY = look.y,
                blink = blink,
                face = bunnyFace,
                blush = blush / 0.45f,
                wave = arm.value,
                droop = when (mood) {
                    Mood.SAD -> 1f
                    Mood.SLEEPY -> 0.65f
                    Mood.HUNGRY, Mood.WORRIED -> 0.3f
                    else -> 0f
                },
                energy = when (mood) {
                    Mood.EXCITED, Mood.PLAYFUL -> 1.5f
                    Mood.SLEEPY -> 0.55f
                    Mood.SAD -> 0.7f
                    else -> 1f
                },
            )
            return pose to input
        }

        fun bunnyPlace(width: Float, height: Float): Pair<Offset, Float> =
            Offset(width / 2f, height * 0.88f) to minOf(height * 0.95f, width * 1.1f) * state.stage.scale

        fun showFace(face: BunnyFace, millis: Long) {
            touchFace = face
            touchFaceUntil = clock + millis
        }

        fun buzz(kind: Int) {
            view.performHapticFeedback(kind)
        }

        fun hug() {
            buzz(HapticFeedbackConstants.LONG_PRESS)
            react(Anim.HEART_EYES)
            care(Care.HUG)
            speak(PetCue.HUGGED, By.YOU)
        }

        // A tap reacts at once; a second tap right after turns it into a jump, without making the first one wait.
        fun tapped(part: BunnyPart) {
            if (clock - lastTapAt < DOUBLE_TAP_MS) {
                lastTapAt = 0L
                buzz(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
                showFace(BunnyFace.EXCITED, 900)
                react(Anim.JUMP)
                return
            }
            lastTapAt = clock
            when (part) {
                BunnyPart.EAR_LEFT, BunnyPart.EAR_RIGHT -> {
                    showFace(BunnyFace.SURPRISED, 600)
                    express(Eyes.SURPRISED, Mouth.O, 600)
                    if (Random.nextInt(2) == 0) speak(PetCue.POKED, By.YOU)
                }
                BunnyPart.HEAD -> {
                    // A pat: eyes close happily and the head leans into the hand. Pats count as petting, now and then.
                    showFace(BunnyFace.CALM, 1_100)
                    express(Eyes.HAPPY, Mouth.CAT, 1_100)
                    blush = 0.9f
                    scope.launch {
                        tilt.animateTo(7f, tween(140))
                        tilt.animateTo(0f, spring(dampingRatio = 0.35f, stiffness = 260f))
                    }
                    if (clock - lastPetSent > 30_000) {
                        lastPetSent = clock
                        care(Care.PET)
                        speak(PetCue.PETTED, By.YOU)
                    }
                }
                BunnyPart.BELLY -> {
                    showFace(BunnyFace.PLAYFUL, 900)
                    express(Eyes.SURPRISED, Mouth.O, 500)
                    react(Anim.WIGGLE)
                    if (Random.nextInt(2) == 0) speak(PetCue.TICKLED, By.YOU)
                }
                BunnyPart.FEET -> {
                    showFace(BunnyFace.EXCITED, 700)
                    react(Anim.BOUNCE)
                }
                BunnyPart.NONE -> Unit
            }
        }

        fun stroke(delta: Offset) {
            stroked += abs(delta.x) + abs(delta.y)
            lean = (lean + delta.x * 0.06f).coerceIn(-12f, 12f)
            bunny?.swish(delta.x * 0.5f)
            showFace(BunnyFace.CALM, 400)
            express(Eyes.HAPPY, Mouth.CAT, 400)
            blush = 0.9f
        }

        fun strokeEnded() {
            // A proper stroke counts as petting: shared, at most twice a minute.
            if (stroked > 400f && clock - lastPetSent > 30_000) {
                lastPetSent = clock
                care(Care.PET)
                speak(PetCue.PETTED, By.YOU)
            }
            stroked = 0f
        }

        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Chip("Nicknames") { showingNames = true }
                Spacer(Modifier.weight(1f))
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
                            val (ground, height) = bunnyPlace(size.width.toFloat(), size.height.toFloat())
                            val rig = bunny?.takeIf { state.species == Species.BUNNY }
                            // The other pets react to a touch anywhere on them the way the bunny's belly does.
                            val part = rig?.hit(down.position, ground, height) ?: BunnyPart.BELLY
                            if (part != BunnyPart.NONE) {
                                buzz(HapticFeedbackConstants.KEYBOARD_TAP)
                                pressing = true
                                holdSquash = 0.03f
                                rig?.flick(part)
                            }
                            var travelled = 0f
                            var hugged = false
                            var released = false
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
                                            holdSquash = 0f
                                            stroke(delta)
                                        }
                                    }
                                }
                                // Holding builds up: a slow squeeze and a blush, then the hug.
                                if (!released && !hugged && !stroking && part != BunnyPart.NONE) {
                                    val held = SystemClock.uptimeMillis() - down.uptimeMillis
                                    val progress = (held / HUG_MS.toFloat()).coerceAtMost(1f)
                                    holdSquash = 0.03f + 0.05f * progress
                                    blush = 0.45f + 0.5f * progress
                                    if (held >= HUG_MS) {
                                        hugged = true
                                        holdSquash = 0f
                                        hug()
                                    }
                                }
                            }
                            pressing = false
                            // Let go: the squeeze springs back like jelly.
                            val squeezed = holdSquash
                            holdSquash = 0f
                            if (squeezed > 0f) {
                                scope.launch {
                                    squash.snapTo(squash.value * (1f - squeezed))
                                    squash.animateTo(1f, spring(dampingRatio = 0.3f, stiffness = 600f))
                                }
                            }
                            when {
                                stroking -> {
                                    stroking = false
                                    strokeEnded()
                                }
                                !hugged && part != BunnyPart.NONE -> tapped(part)
                            }
                        }
                    },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val now = clock
                    val (pose, bunnyInput) = frame(now)
                    drawOval(Floor, Offset(size.width * 0.1f, size.height * 0.78f), androidx.compose.ui.geometry.Size(size.width * 0.8f, size.height * 0.16f))
                    val rig = bunny
                    if (state.species == Species.BUNNY && rig != null) {
                        val (ground, height) = bunnyPlace(size.width, size.height)
                        rig.draw(this, now, bunnyInput, ground, height)
                    } else {
                        val unit = minOf(size.width / 1.9f, size.height / 2.3f) * state.stage.scale
                        drawPet(state.species, pose, Offset(size.width / 2f, size.height * 0.86f - unit), unit)
                    }
                    // Floating hearts, Zzz and food, drawn here too so they cost no screen updates.
                    for (f in floaters) {
                        if (now < f.born) continue
                        val t = ((now - f.born).toFloat() / f.life).coerceIn(0f, 1f)
                        val text = textMeasurer.measure(f.emoji, TextStyle(fontSize = f.size.sp))
                        val at = Offset(
                            f.from.x + (f.to.x - f.from.x) * t - text.size.width / 2f,
                            f.from.y + (f.to.y - f.from.y) * t - text.size.height / 2f,
                        )
                        drawText(text, topLeft = at, alpha = 1f - t * t)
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
                        react(Anim.EAT)
                        care(Care.FEED)
                        speak(PetCue.FED, By.YOU)
                    }
                    Action("🎾", "Play", canCare, Modifier.weight(1f)) {
                        float("🎾", rise = 0.6f, life = 900)
                        react(Anim.JUMP)
                        care(Care.PLAY)
                        speak(PetCue.PLAYED, By.YOU)
                    }
                    Action("🤗", "Hug", canCare, Modifier.weight(1f)) {
                        react(Anim.HEART_EYES)
                        care(Care.HUG)
                        speak(PetCue.HUGGED, By.YOU)
                    }
                }
                Text("Tap, double-tap, hold or stroke me!", color = Color.Gray, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
        }
        if (showingNames) PetNames(state.name) { showingNames = false }
    }
}

/** What the pet calls you two, and "Forget everything". All of it lives in the vault, on this phone only. */
@Composable
private fun PetNames(petName: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var you by remember { mutableStateOf("") }
    var partner by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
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
                if (!confirming) {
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
                        app.pocketcalc.ui.theme.PrimaryButton("Forget", Modifier.weight(1f)) { inVault({ it.forgetEverything() }) { onClose() } }
                    }
                }
            }
            problem?.let { Text(it, color = Palette.Rose, fontSize = 14.sp) }
        }
    }
}

@Composable
private fun Adopt(canAdopt: Boolean, bunny: Bunny?, onBack: () -> Unit, onAdopt: (Species, String) -> Unit) {
    var chosen by remember { mutableStateOf(Species.BUNNY) }
    var name by remember { mutableStateOf("") }
    var clock by remember { mutableLongStateOf(0L) }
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
                                        rig.draw(this, clock, BunnyInput(), Offset(size.width / 2f, size.height * 0.95f), size.height * 0.95f)
                                    } else {
                                        val unit = size.height / 2.3f
                                        val breathe = sin((clock + species.ordinal * 300) / 2400.0 * 2 * PI).toFloat() * 0.02f
                                        drawPet(species, Pose(squashX = 1f - breathe * 0.6f, squashY = 1f + breathe, blush = 0.5f), Offset(size.width / 2f, size.height * 0.9f - unit), unit)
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
