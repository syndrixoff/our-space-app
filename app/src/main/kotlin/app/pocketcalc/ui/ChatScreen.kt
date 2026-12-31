package app.pocketcalc.ui

import app.pocketcalc.ui.theme.PAGE_WAIT_MS
import app.pocketcalc.ui.theme.PlaceholderChat
import app.pocketcalc.ui.theme.rise
import androidx.compose.animation.core.EaseOut
import android.app.Activity
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.LineBreak
import app.pocketcalc.ui.theme.SnugText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.background.Alerts
import app.pocketcalc.background.DeliveryService
import app.pocketcalc.chat.Attachment
import app.pocketcalc.chat.Arrival
import app.pocketcalc.chat.ChatStatus
import app.pocketcalc.chat.ChatOptions
import app.pocketcalc.chat.LinkPreview
import app.pocketcalc.chat.Messenger
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import app.pocketcalc.data.Session
import app.pocketcalc.data.StoredMessage
import app.pocketcalc.media.Photos
import app.pocketcalc.media.VoicePlayer
import app.pocketcalc.media.VoiceRecorder
import app.pocketcalc.pet.Care
import app.pocketcalc.pet.PetEvent
import app.pocketcalc.pet.PetLogic
import app.pocketcalc.pet.Species
import app.pocketcalc.together.Kinds
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.DoodleWallpaper
import app.pocketcalc.ui.theme.Fountain
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.HEART
import app.pocketcalc.ui.theme.Hand
import app.pocketcalc.ui.theme.HeartLayer
import app.pocketcalc.ui.theme.InkCream
import app.pocketcalc.ui.theme.InkIcon
import app.pocketcalc.ui.theme.InkIcons
import app.pocketcalc.ui.theme.Key
import app.pocketcalc.ui.theme.LocalCalm
import app.pocketcalc.ui.theme.Looks
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.Spot
import app.pocketcalc.ui.theme.inkCard
import app.pocketcalc.ui.theme.inkHeader
import app.pocketcalc.ui.theme.penBubble
import app.pocketcalc.ui.theme.inkShape
import app.pocketcalc.ui.theme.moved
import app.pocketcalc.ui.theme.press
import app.pocketcalc.pet.SosCalm
import app.pocketcalc.together.WordMagic
import app.pocketcalc.ui.theme.MagicLayer
import app.pocketcalc.ui.theme.MagicState
import app.pocketcalc.ui.theme.rememberFountain
import app.pocketcalc.ui.theme.rememberInk
import app.pocketcalc.ui.theme.rememberJelly
import app.pocketcalc.ui.theme.rememberMoves
import app.pocketcalc.ui.theme.spot
import app.pocketcalc.ui.theme.thump
import app.pocketcalc.ui.theme.tick
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val PAGE = 300
// Bubbles show at most this many lines; laying out huge imported messages froze the chat.
private const val MAX_LINES = 30

/** A row in the conversation: a message, the date above the first one of a day, or something done for the pet. */
private sealed interface ChatRow {
    val key: String
    class Day(val date: LocalDate) : ChatRow { override val key = "day-$date" }
    /** [text] is already cut to [MAX_LINES]; [shortened] says whether anything was left out. */
    class Message(
        val message: StoredMessage,
        val text: String,
        val shortened: Boolean,
        val time: String,
        /** First and last of a run of messages from the same person, sent close together. */
        val first: Boolean,
        val last: Boolean,
    ) : ChatRow {
        override val key = "msg-${message.id}"
    }
    /** Your partner cared for the pet: a sticker in the conversation, at the time they did it (the day's latest). */
    class Pet(val event: PetEvent, val text: String) : ChatRow { override val key = "pet-${event.id}" }
}

/** How a bubble comes in: rising with the others as the chat opens, or popping out of its corner as it arrives. */
private enum class Entrance { NONE, RISE, POP }

/** What your partner did for the pet, as the stickers say it. */
private val CARE_WORDS = mapOf(Care.FEED to "fed", Care.PLAY to "played with", Care.HUG to "hugged", Care.PET to "petted")

/**
 * The main screen of the private space, as in the design: your partner's name on a hand-drawn header, the
 * conversation over a doodled wallpaper, and the hand-drawn row to write in. End-to-end encrypted over Tor, including
 * any history imported from WhatsApp or Instagram, each message at its original time.
 *
 * It moves as the design does, with physics where things are thrown or let go: bubbles rise in as it opens and pop out
 * of their corner as they arrive, ride on springs as the list scrolls (the wallpaper drifting slower behind), wiggle
 * and throw hearts when double-tapped; each button redraws its ink and does its own little move.
 */
@Composable
fun ChatScreen(
    name: String,
    onOpenSettings: () -> Unit,
    onPair: (safetyNumberOnly: Boolean) -> Unit,
    onPartnerVerified: () -> Unit,
    onOpenMap: () -> Unit,
    onOpenPet: () -> Unit,
    onCall: () -> Unit,
    withMicrophone: (() -> Unit) -> Unit,
    beforePicker: () -> Unit,
    afterPicker: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(Session.draft) }
    SideEffect { Session.draft = draft }
    var messenger by remember { mutableStateOf<Messenger?>(null) }
    var status by remember { mutableStateOf<ChatStatus?>(null) }
    var renaming by remember { mutableStateOf(false) }
    var partnerSosAt by remember { mutableStateOf<Long?>(null) }
    var recorder by remember { mutableStateOf<VoiceRecorder?>(null) }
    var viewing by remember { mutableStateOf<String?>(null) }
    // Adding a photo: asking camera or gallery, the app's own camera open, and a sent photo's original in the gallery.
    var choosingPhoto by remember { mutableStateOf(false) }
    var shooting by remember { mutableStateOf(false) }
    // Disappearing mode covers the chat with its own room (VanishScreen); nothing of it is ever part of the chat.
    var vanishing by remember { mutableStateOf(false) }
    var original by remember { mutableStateOf<Uri?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var lastTouch by remember { mutableLongStateOf(0L) }
    var replyingTo by remember { mutableStateOf<StoredMessage?>(null) }
    // Hearts on messages: for each message, whether you and your partner have hearted it.
    var reactions by remember { mutableStateOf(emptyMap<String, Pair<Boolean, Boolean>>()) }
    // What the links in messages lead to, by message; true with one you sent.
    var previews by remember { mutableStateOf(emptyMap<String, Pair<Boolean, LinkPreview>>()) }
    val zone = remember { ZoneId.systemDefault() }
    val fountain = rememberFountain()
    // Leaving the chat (or the app locking) mid-recording throws the recording away.
    DisposableEffect(recorder) {
        val active = recorder
        onDispose { active?.cancel() }
    }
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(3_000)
            notice = null
        }
    }

    // Oldest first. Starts with the newest page; older pages load as the user scrolls up.
    var messages by remember { mutableStateOf<List<StoredMessage>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var importedName by remember { mutableStateOf<String?>(null) }
    var reachedStart by remember { mutableStateOf(false) }
    // Which messages were here when the chat opened, and which came in since and haven't popped in yet.
    val known = remember { HashSet<Long>() }
    val arrived = remember { HashSet<Long>() }
    val magic = remember { MagicState() }
    LaunchedEffect(Unit) {
        val chat = withContext(Dispatchers.IO) { Session.messenger(context) }
        messenger = chat
        DeliveryService.start(context)
        withContext(Dispatchers.IO) { chat.warmUp() }
        var loadedOnce = false
        // Reload the newest page whenever a message arrives, is sent or changes status.
        chat.changes.collect {
            val (all, newest) = withContext(Dispatchers.IO) {
                val store = Session.store(context)
                val newest = store.latest(PAGE)
                importedName = chat.partnerName()
                val first = newest.firstOrNull()
                val older = if (first == null) emptyList() else messages.filter { it.sentAt < first.sentAt || (it.sentAt == first.sentAt && it.id < first.id) }
                if (messages.isEmpty()) reachedStart = newest.size < PAGE
                (older + newest) to newest
            }
            // Words that set off a moment (WordMagic): in messages that just came or went, or that waited here for you
            // (theirs since your last one). They take turns, oldest first.
            val fresh = if (!loadedOnce) {
                loadedOnce = true
                newest.forEach { known += it.id }
                newest.takeWhile { !it.fromMe }
            } else {
                newest.filter { known.add(it.id) }.onEach { arrived += it.id }
            }
            for (m in fresh.asReversed()) {
                if (m.kind == null && !m.media && m.source == null && !SosCalm.active() &&
                    System.currentTimeMillis() - m.sentAt < MAGIC_FRESH_MS && m.uid?.let(magicPlayed::add) == true
                ) {
                    WordMagic.of(m.text)?.let(magic::play)
                }
            }
            messages = all
            loaded = true
        }
    }
    LaunchedEffect(messenger) {
        val chat = messenger ?: return@LaunchedEffect
        chat.shared.collect {
            previews = withContext(Dispatchers.IO) {
                chat.sharedItems(Kinds.PREVIEW).mapNotNull { item -> LinkPreview.from(item.data)?.let { item.data.optString("of") to (item.byMe to it) } }.toMap()
            }
            reactions = withContext(Dispatchers.IO) {
                chat.sharedItems(Kinds.REACTION).groupBy { it.data.optString("of") }.mapValues { (_, items) ->
                    // The newest heart or un-heart from each of you counts.
                    val mine = items.lastOrNull { it.byMe }?.data?.optString("emoji").orEmpty().isNotEmpty()
                    val theirs = items.lastOrNull { !it.byMe }?.data?.optString("emoji").orEmpty().isNotEmpty()
                    mine to theirs
                }.filterValues { it.first || it.second }
            }
        }
    }
    // The pet: her name, and what your partner did for her, a sticker a day.
    var petName by remember { mutableStateOf<String?>(null) }
    var petSpecies by remember { mutableStateOf<Species?>(null) }
    var petCards by remember { mutableStateOf(emptyList<PetEvent>()) }
    LaunchedEffect(messenger) {
        val chat = messenger ?: return@LaunchedEffect
        chat.pet.collect {
            withContext(Dispatchers.IO) {
                val events = runCatching { chat.petEvents() }.getOrDefault(emptyList())
                val state = runCatching { PetLogic.state(events, System.currentTimeMillis(), zone) }.getOrNull()
                petName = state?.name
                petSpecies = state?.species
                petCards = if (state == null) emptyList() else events
                    .filter { !it.byMe && it.care in CARE_WORDS }
                    .groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
                    .map { (_, day) -> day.maxBy { it.at } }
            }
        }
    }
    // Tor progress and the outbox change without database writes, so poll the status gently.
    LaunchedEffect(messenger) {
        val chat = messenger ?: return@LaunchedEffect
        var heard = chat.live.value
        while (true) {
            status = withContext(Dispatchers.IO) { chat.status() }
            partnerSosAt = withContext(Dispatchers.IO) { chat.partnerSosAt() }?.takeIf { System.currentTimeMillis() - it < Messenger.SOS_SHARE_MS }
            // Once a second, or at once when the partner starts or stops typing or comes online.
            withTimeoutOrNull(1000) { chat.live.first { it != heard } }
            heard = chat.live.value
        }
    }
    val canSend = status?.canSend == true
    val verified = status?.partner?.verified == true
    LaunchedEffect(verified) { if (verified) onPartnerVerified() }
    // Online, and no alerts, only while it can really be seen: not behind a picker or a sleeping screen.
    LifecycleStartEffect(messenger) {
        val chat = messenger
        chat?.setActive(true)
        Alerts.chatOnScreen = true
        Alerts.clear(context)
        onStopOrDispose {
            chat?.setActive(false)
            Alerts.chatOnScreen = false
        }
    }

    val partnerCalled = importedName?.takeIf { it.isNotBlank() } ?: "Your partner"
    // Newest first, because the list is laid out bottom-up like every chat app.
    val rows = remember(messages, petCards, petName, partnerCalled) {
        buildList {
            val today = LocalDate.now(zone)
            fun dayOf(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
            // Stickers older than the loaded history wait until it's scrolled back that far.
            val oldest = messages.firstOrNull()?.sentAt ?: Long.MAX_VALUE
            val cards = petCards.filter { it.at >= oldest }.sortedBy { it.at }
            var next = 0
            var day: LocalDate? = null
            fun addCards(upTo: Long) {
                while (next < cards.size && cards[next].at <= upTo) {
                    val card = cards[next++]
                    val date = dayOf(card.at)
                    if (date != day) add(ChatRow.Day(date))
                    day = date
                    val pet = petName ?: "your pet"
                    add(ChatRow.Pet(card, "$partnerCalled ${CARE_WORDS[card.care]} $pet${if (date == today) " today" else ""}"))
                }
            }
            for ((index, message) in messages.withIndex()) {
                addCards(message.sentAt)
                val date = dayOf(message.sentAt)
                if (date != day) add(ChatRow.Day(date))
                day = date
                val first = messages.getOrNull(index - 1)?.let { together(it, message, zone) } != true
                val last = messages.getOrNull(index + 1)?.let { together(message, it, zone) } != true
                val lines = message.text.lineSequence().take(MAX_LINES + 1).toList()
                val tooManyLines = lines.size > MAX_LINES
                val text = if (tooManyLines) lines.take(MAX_LINES).joinToString("\n") else message.text
                val time = Instant.ofEpochMilli(message.sentAt).atZone(zone).toLocalTime().format(timeFormat)
                add(ChatRow.Message(message, text, message.shortened || tooManyLines, time, first, last))
            }
            addCards(Long.MAX_VALUE)
        }.asReversed()
    }

    val listState = rememberLazyListState()
    val jelly = rememberJelly(listState)
    val view = LocalView.current
    val byUid = remember(messages) { messages.filter { it.uid != null }.associateBy { it.uid!! } }

    fun sendMedia(attachment: Attachment, onSent: () -> Unit = {}) {
        val chat = messenger ?: return
        scope.launch {
            val sent = withContext(Dispatchers.IO) { runCatching { chat.sendMedia(attachment) }.isSuccess }
            if (!sent) notice = "Couldn't send that. Try again." else onSent()
            listState.animateScrollToItem(0)
        }
    }

    // Android's own "delete this photo?" prompt, for the original of a photo sent from the gallery.
    val deleteOriginal = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        afterPicker()
        if (result.resultCode == Activity.RESULT_OK) notice = "Original deleted from your gallery."
    }

    // The system photo picker: no storage permission, and only the photo you pick is shared with the app. Once it's
    // sent (and so kept in the vault), you're offered to delete the original from the gallery.
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        afterPicker()
        if (uri != null) scope.launch {
            notice = "Preparing photo…"
            val photo = withContext(Dispatchers.Default) { Photos.prepare(context, uri) }
            notice = null
            if (photo == null) {
                notice = "Couldn't open that photo."
            } else {
                sendMedia(Attachment("photo", photo.jpeg, width = photo.width, height = photo.height)) { original = uri }
            }
        }
    }

    fun startRecording() {
        if (recorder != null) return
        withMicrophone {
            VoicePlayer.stop()
            view.thump()
            recorder = VoiceRecorder().also { it.start() }
        }
    }

    fun finishRecording() {
        val active = recorder ?: return
        active.keep()
        recorder = null
        scope.launch {
            val clip = withContext(Dispatchers.IO) { active.stop() }
            if (clip == null) notice = "Too short. Tap the mic and talk." else {
                view.tick()
                sendMedia(Attachment("voice", clip.data, durationMs = clip.durationMs, wave = clip.wave))
            }
        }
    }

    // Thinking of you: a heartbeat on your partner's phone, hearts thrown up from the button on yours.
    fun sendTouch(from: Offset) {
        // Every tap throws hearts; only one touch every few seconds goes to your partner (it buzzes their phone).
        view.thump()
        fountain.burst(from, count = 6)
        val now = SystemClock.elapsedRealtime()
        if (now - lastTouch <= TOUCH_GAP_MS) return
        lastTouch = now
        messenger?.let { chat -> scope.launch(Dispatchers.IO) { runCatching { chat.share(Kinds.TOUCH, org.json.JSONObject()) } } }
    }

    // As it opens, the bubbles in view rise into place together; later ones (scrolled to) are simply there.
    val openedAt = remember { SystemClock.uptimeMillis() }
    var unseen by remember { mutableIntStateOf(0) }
    // Follow new messages while the newest ones are in view (index 0 is the bottom: the list is reversed).
    val newestId = messages.lastOrNull()?.id
    LaunchedEffect(newestId) {
        if (newestId == null) return@LaunchedEffect
        if (listState.firstVisibleItemIndex <= 3) listState.animateScrollToItem(0)
        else if (messages.lastOrNull()?.fromMe == false) unseen++
    }
    // Seen: the newest message from the partner, once the bottom of the chat is in view.
    val newestFromPartner = remember(messages) { messages.lastOrNull { !it.fromMe && it.uid != null }?.uid }
    val atBottom by remember { derivedStateOf { listState.firstVisibleItemIndex <= 3 } }
    LaunchedEffect(atBottom) { if (atBottom) unseen = 0 }
    LaunchedEffect(newestFromPartner, atBottom, messenger, vanishing) {
        val uid = newestFromPartner
        if (uid != null && atBottom && !vanishing) messenger?.seen(uid)
    }
    // Reversed list: "forward" is towards older messages, so this is true only at the very top.
    val nearTop by remember { derivedStateOf { !listState.canScrollForward } }
    LaunchedEffect(nearTop, messages.size) {
        val oldest = messages.firstOrNull() ?: return@LaunchedEffect
        if (!nearTop || reachedStart) return@LaunchedEffect
        val older = withContext(Dispatchers.IO) { Session.store(context).before(oldest, PAGE) }
        reachedStart = older.size < PAGE
        messages = older + messages
    }

    // Voice messages in a row: when one ends, the very next message plays if it's a voice message from the same person.
    LaunchedEffect(Unit) {
        VoicePlayer.finished.collect { uid ->
            if (!ChatOptions.playsOn || recorder != null) return@collect
            val at = messages.indexOfLast { it.uid == uid }
            val next = messages.getOrNull(at + 1)?.takeIf { at >= 0 && it.kind == "voice" && it.fromMe == messages[at].fromMe }?.uid ?: return@collect
            val clip = withContext(Dispatchers.IO) { runCatching { messenger?.attachment(next) }.getOrNull() } ?: return@collect
            if (VoicePlayer.playing.value == null) VoicePlayer.toggle(next, clip.data, clip.durationMs)
        }
    }

    val typing = status?.partnerTyping == true && status?.online == true

    if (choosingPhoto) {
        ChoosePhoto(
            onDismiss = { choosingPhoto = false },
            onCamera = {
                choosingPhoto = false
                shooting = true
            },
            onGallery = {
                choosingPhoto = false
                beforePicker()
                runCatching { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    .onFailure { afterPicker() }
            },
        )
    }
    if (shooting) {
        InAppCamera(onClose = { shooting = false }) { photo ->
            shooting = false
            sendMedia(Attachment("photo", photo.jpeg, width = photo.width, height = photo.height))
        }
    }
    original?.let { uri ->
        DeleteOriginal(onDismiss = { original = null }) {
            original = null
            val request = Photos.deleteRequest(context, uri)
            if (request == null) {
                notice = "Android won't let the app delete it. You can delete it in your gallery."
            } else {
                beforePicker()
                runCatching { deleteOriginal.launch(IntentSenderRequest.Builder(request).build()) }.onFailure {
                    afterPicker()
                    notice = "Android won't let the app delete it. You can delete it in your gallery."
                }
            }
        }
    }
    if (renaming) {
        RenameContact(importedName.orEmpty(), onDismiss = { renaming = false }) { newName ->
            renaming = false
            scope.launch { withContext(Dispatchers.IO) { messenger?.setContactName(newName) } }
        }
    }
    val secretChat = messenger
    if (vanishing && secretChat != null) {
        VanishScreen(secretChat, importedName ?: "your partner", online = status?.partnerOnline == true) { vanishing = false }
        return
    }
    val hidden by remember(messenger) { messenger?.vanish?.messages ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList()) }.collectAsState()
    Box(Modifier.fillMaxSize().background(Palette.Night)) {
        // The wallpaper drifts at a third of the list's speed, so the bubbles seem to float above it.
        DoodleWallpaper(Palette.Doodle, drift = { jelly.travel * 0.33f })
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
            Header(
                title = importedName ?: name,
                status = status,
                canCall = canSend,
                // Tap the name to change what you call your partner (once you're paired).
                onRename = if (status?.partner != null) ({ renaming = true }) else null,
                onCall = onCall,
                onVanish = { vanishing = true },
                onSettings = onOpenSettings,
            )
            Banner(status, onPair)
            val unread = hidden.count { !it.fromMe && it.goesAt == null }
            if (unread > 0) VanishBanner(unread) { vanishing = true }
            partnerSosAt?.let { SosBanner(onOpenMap) }

            Box(Modifier.fillMaxWidth().weight(1f)) {
                if (messages.isEmpty() && !loaded) {
                    PlaceholderChat()
                } else if (messages.isEmpty()) {
                    EmptyChat(Modifier.fillMaxSize(), paired = status?.partner != null, onPair = { onPair(false) })
                } else {
                    val maxBubble = LocalConfiguration.current.screenWidthDp.dp * 0.72f
                    LazyColumn(
                        state = listState,
                        reverseLayout = true,
                        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 12.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(jelly)
                            // Where the finger is, without taking the touch: the bubbles near it follow it closest.
                            .pointerInput(jelly) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        event.changes.firstOrNull()?.let { jelly.finger = it.position.y }
                                    }
                                }
                            },
                    ) {
                        if (typing) item(key = "typing") { TypingBubble(Modifier.animateItem()) }
                        itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
                            val springy = Modifier.animateItem().graphicsLayer { translationY = jelly.offset(row.key) }
                            when (row) {
                                is ChatRow.Day -> DayHeader(row.date, springy)
                                is ChatRow.Pet -> PetSticker(row.text, petSpecies, springy, onOpenPet)
                                is ChatRow.Message -> {
                                    val entrance = remember {
                                        when {
                                            arrived.remove(row.message.id) -> Entrance.POP
                                            SystemClock.uptimeMillis() - openedAt < 2_000 && index < 14 -> Entrance.RISE
                                            else -> Entrance.NONE
                                        }
                                    }
                                    Bubble(
                                        row, maxBubble,
                                        entrance = entrance,
                                        order = index,
                                        onOpenPhoto = { viewing = it },
                                        hearts = row.message.uid?.let { reactions[it] },
                                        // Only from whoever wrote the message, and only for a link that's in it.
                                        preview = row.message.uid?.let { previews[it] }?.takeIf { (byMe, seen) -> byMe == row.message.fromMe && seen.link in row.message.text }?.second,
                                        quoted = row.message.replyTo?.let { byUid[it] },
                                        fountain = fountain,
                                        onReply = { replyingTo = it },
                                        onCopy = { copySensitive(context, it) },
                                        onQuote = { uid ->
                                            val at = rows.indexOfFirst { r -> r is ChatRow.Message && r.message.uid == uid }
                                            if (at >= 0) scope.launch { listState.animateScrollToItem(at) }
                                        },
                                        onHeart = { uid, on ->
                                            view.tick()
                                            messenger?.let { chat ->
                                                scope.launch(Dispatchers.IO) {
                                                    runCatching { chat.share(Kinds.REACTION, org.json.JSONObject().put("of", uid).put("emoji", if (on) "❤️" else "")) }
                                                }
                                            }
                                        },
                                        modifier = springy,
                                    )
                                }
                            }
                        }
                    }
                }
                // Scrolled up into history: a way back down, with how many new messages are waiting.
                androidx.compose.animation.AnimatedVisibility(
                    visible = !atBottom && messages.isNotEmpty(),
                    enter = scaleIn(tween(260, easing = EaseOut)) + fadeIn(),
                    exit = scaleOut() + fadeOut(),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                ) {
                    Box {
                        InkButton(InkIcons.Down, "Newest messages", flourish = listOf(Key(), Key(y = 6f), Key(y = -3f), Key()), ms = 520, seed = 61) {
                            scope.launch { listState.animateScrollToItem(0) }
                        }
                        if (unseen > 0) {
                            Text(
                                "$unseen",
                                color = Palette.Ink,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp).clip(CircleShape).background(Palette.Rose).padding(horizontal = 8.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
            }

            androidx.compose.animation.AnimatedVisibility(
                visible = notice != null,
                enter = fadeIn() + androidx.compose.animation.expandVertically(),
                exit = fadeOut() + androidx.compose.animation.shrinkVertically(),
            ) {
                Text(
                    notice.orEmpty(),
                    color = Palette.Text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 4.dp)
                        .inkCard(Palette.PlumHigh, InkCream, radius = 14f, seed = 71)
                        .padding(12.dp),
                )
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = replyingTo != null && recorder == null,
                enter = fadeIn() + androidx.compose.animation.expandVertically(),
                exit = fadeOut() + androidx.compose.animation.shrinkVertically(),
            ) {
                replyingTo?.let { quoted -> ReplyBar(quoted, partnerCalled) { replyingTo = null } }
            }
            val recording = recorder
            if (recording != null) {
                RecordingBar(recording, onCancel = {
                    recorder = null
                    view.tick()
                }, onSend = ::finishRecording)
            } else Composer(
                draft = draft,
                enabled = canSend,
                partner = partnerCalled,
                onPhoto = { choosingPhoto = true },
                onMic = ::startRecording,
                onDraft = {
                    draft = it
                    messenger?.let { chat -> if (it.isBlank()) chat.stoppedTyping() else chat.typing() }
                },
                onTouch = ::sendTouch,
                onSend = {
                    val text = draft.trim()
                    draft = ""
                    view.tick()
                    val answering = replyingTo?.uid
                    replyingTo = null
                    messenger?.let { chat ->
                        chat.stoppedTyping()
                        scope.launch {
                            val sent = withContext(Dispatchers.IO) { runCatching { chat.send(text, answering) }.getOrNull() }
                            listState.animateScrollToItem(0)
                            // After the message has gone, so a slow website never holds it up.
                            val link = if (sent != null && ChatOptions.previews) LinkPreview.linkIn(text) else null
                            if (link != null) withContext(Dispatchers.IO) {
                                runCatching { LinkPreview.fetch(link, chat)?.let { chat.share(Kinds.PREVIEW, it.json(of = sent!!)) } }
                            }
                        }
                    }
                },
            )
        }
        HeartLayer(fountain, Modifier.fillMaxSize())
        MagicLayer(magic, Modifier.fillMaxSize())
    }
    viewing?.let { uid -> PhotoViewer(uid, onClose = { viewing = null }) }
}

/** A message's words set off their moment only while it's fairly new, and once: reopening the chat doesn't replay it. */
private const val MAGIC_FRESH_MS = 12 * 60 * 60_000L
private val magicPlayed = HashSet<String>()

/** Messages from the same person, a few minutes apart, on the same day, run together as one group. */
private fun together(earlier: StoredMessage, later: StoredMessage, zone: ZoneId): Boolean =
    earlier.fromMe == later.fromMe && cameLate(earlier) == cameLate(later) && later.sentAt - earlier.sentAt < GROUP_MS &&
        Instant.ofEpochMilli(earlier.sentAt).atZone(zone).toLocalDate() == Instant.ofEpochMilli(later.sentAt).atZone(zone).toLocalDate()

private fun cameLate(message: StoredMessage) = !message.fromMe && Arrival.late(message.sentAt, message.receivedAt)

private fun subtitle(status: ChatStatus?): String {
    val partner = status?.partner
    return when {
        status == null -> "Opening…"
        partner == null -> "Not paired yet"
        partner.identityChanged -> "Their security key changed"
        !partner.verified -> "Confirm your safety number"
        status.online && status.partnerTyping -> TYPING
        status.online && status.partnerOnline && status.pending == 0 -> ONLINE
        // Something has waited a while: say so plainly, and when their phone was last reachable.
        status.online && status.pending > 0 && System.currentTimeMillis() - status.waitingSince > WAITING_MS -> {
            val last = if (status.lastContact == 0L) "not reached yet since you opened the app"
            else "last reached at " + Instant.ofEpochMilli(status.lastContact).atZone(ZoneId.systemDefault()).toLocalTime().format(HOUR_MINUTE)
            "Their phone isn't reachable right now ($last). Messages go the moment it is."
        }
        status.online -> if (status.pending > 0) "End-to-end encrypted · sending…" else "End-to-end encrypted"
        else -> "Connecting securely… ${status.torProgress}%"
    }
}

private const val TYPING = "typing…"
/** Waiting this long, the header says their phone isn't reachable instead of "sending…". */
private const val WAITING_MS = 20_000L
private val HOUR_MINUTE = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
private const val ONLINE = "Online, just the two of you"

/** The plum header with its hand-drawn edge: your partner's name in brush lettering, how they are, call and settings. */
@Composable
private fun Header(title: String, status: ChatStatus?, canCall: Boolean, onRename: (() -> Unit)?, onCall: () -> Unit, onVanish: () -> Unit, onSettings: () -> Unit) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .rise(0)
            .inkHeader(Palette.Hero, seed = 13)
            .statusBarsPadding()
            .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 16.dp),
    ) {
        Column(Modifier.weight(1f).then(if (onRename != null) Modifier.clickable(onClick = onRename) else Modifier)) {
            Text(title, color = Palette.Text, fontSize = 42.sp, lineHeight = 40.sp, fontFamily = Hand, maxLines = 1, overflow = TextOverflow.Ellipsis)
            AnimatedContent(subtitle(status), transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) }, label = "status") { line ->
                Text(
                    line,
                    color = when (line) {
                        TYPING -> Palette.RoseText
                        ONLINE -> Palette.MintText
                        else -> Palette.TextDim
                    },
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (canCall) {
            // The ghost fades out and back.
            InkButton(InkIcons.Ghost, "Disappearing mode", flourish = listOf(Key(), Key(y = -8f, sx = 0.7f), Key(y = 3f, sx = 1.1f), Key()), ms = 620, seed = 15, onClick = onVanish)
            // The phone rings: a quick shake either way.
            InkButton(InkIcons.Phone, "Call", flourish = listOf(Key(), Key(turn = -22f), Key(turn = 22f), Key(turn = -18f), Key(turn = 18f), Key()), ms = 720, seed = 17, onClick = onCall)
        }
        SettingsButton(onClick = onSettings)
    }
}

/**
 * The design's round ink button: a wobbly [fill] a little out of register with its cream outline, an ink icon that
 * redraws itself on a tap and does its own [flourish].
 */
@Composable
private fun InkButton(
    icon: Array<String>,
    description: String,
    flourish: List<Key>,
    ms: Int,
    seed: Int,
    modifier: Modifier = Modifier,
    size: Dp = 46.dp,
    fill: Color = Palette.PlumHigh,
    tint: Color = Palette.Text,
    enabled: Boolean = true,
    edge: Color = InkCream,
    onClick: () -> Unit,
) {
    val ink = rememberInk()
    val moves = rememberMoves()
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .semantics {
                contentDescription = description
                role = Role.Button
            }
            .press(enabled = enabled, ink = ink) {
                moves.play(flourish, ms)
                onClick()
            }
            .inkShape(fill, edge, ink, size / 2, seed),
    ) { InkIcon(icon, tint, ink, Modifier.moved(moves), size = size * 0.56f, width = 2.4f) }
}

/** Settings, in the same place on every tab: 12 dp from the top, 24 dp from the right. The gear turns by a tooth. */
@Composable
internal fun SettingsButton(modifier: Modifier = Modifier, fill: Color = Palette.PlumHigh, tint: Color = Palette.Text, edge: Color = InkCream, onClick: () -> Unit) =
    InkButton(InkIcons.Gear, "Settings", flourish = listOf(Key(), Key(turn = 60f), Key(turn = 45f)), ms = 520, seed = 19, modifier = modifier, fill = fill, tint = tint, edge = edge, onClick = onClick)

/** Something disappearing is waiting: that, and nothing about what it says. */
@Composable
private fun VanishBanner(count: Int, onOpen: () -> Unit) {
    Text(
        if (count == 1) "👻  A disappearing message is waiting" else "👻  $count disappearing messages are waiting",
        color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier
            .padding(start = 24.dp, end = 24.dp, top = 12.dp)
            .press(onClick = onOpen)
            .clip(RoundedCornerShape(16.dp))
            .background(Palette.Violet)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

/** What needs doing before messages can be sent: pair, or confirm (or re-confirm) the safety number. */
@Composable
private fun Banner(status: ChatStatus?, onPair: (safetyNumberOnly: Boolean) -> Unit) {
    if (status == null) return
    val partner = status.partner
    val (text, action, safetyOnly) = when {
        partner == null -> Triple("Pair with your partner, in person, to chat securely.", "Pair", false)
        partner.identityChanged -> Triple("Your partner's security key changed. Compare your safety number again before sending anything.", "Compare", true)
        !partner.verified -> Triple("Compare your safety number with your partner, face to face, to start chatting.", "Compare", true)
        else -> return
    }
    val ink = rememberInk()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .rise(1)
            .padding(start = 24.dp, end = 24.dp, top = 12.dp)
            .inkCard(Palette.PlumHigh, Palette.Rose, radius = 18f, seed = 23)
            .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Icon(AppIcons.Lock, null, tint = Palette.RoseText, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, color = Palette.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .padding(start = 12.dp)
                .height(44.dp)
                .press(ink = ink) { onPair(safetyOnly) }
                .inkShape(Palette.Rose, InkCream, ink, 21.dp, seed = 29)
                .padding(horizontal = 16.dp),
        ) { Text(action, color = Palette.Ink, fontSize = 22.sp, fontFamily = Hand) }
    }
}

/** The partner asked for help: impossible to miss, one tap from the map. */
@Composable
private fun SosBanner(onOpenMap: () -> Unit) {
    val calm = LocalCalm.current
    val pulse by rememberInfiniteTransition(label = "sos").animateFloat(
        0.82f, 1f, infiniteRepeatable(tween(650), androidx.compose.animation.core.RepeatMode.Reverse), label = "pulse",
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, top = 12.dp)
            .graphicsLayer { alpha = if (calm) 1f else pulse }
            .press(onClick = onOpenMap)
            .inkCard(Palette.Sos, InkCream, radius = 24f, seed = 37, width = 2f)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        InkIcon(InkIcons.Pin, Color.White, null, size = 24.dp, width = 2.2f)
        Spacer(Modifier.width(12.dp))
        Text("Your partner sent an SOS", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
        Text("See where", color = Color.White, fontSize = 22.sp, fontFamily = Hand)
    }
}

@Composable
private fun EmptyChat(modifier: Modifier, paired: Boolean, onPair: () -> Unit) {
    val beat by app.pocketcalc.ui.theme.rememberHeartbeat()
    Box(contentAlignment = Alignment.Center, modifier = modifier.padding(32.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            InkIcon(
                InkIcons.Heart, Palette.Rose, null,
                Modifier.graphicsLayer {
                    scaleX = beat
                    scaleY = beat
                },
                size = 84.dp, width = 1.8f,
            )
            Text(if (paired) "Say hi" else "Just the two of you", color = Palette.Text, fontSize = 36.sp, fontFamily = Hand, textAlign = TextAlign.Center)
            Text(
                if (paired) "Everything you send stays between your two phones." else
                    "Pair with your partner, in person, to start chatting. Everything you send stays between your two phones.",
                color = Palette.TextDim,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            if (!paired) PrimaryButton("Pair", onClick = onPair)
        }
    }
}

/** "yesterday", "today", or the date, in the design's brush lettering. */
@Composable
private fun DayHeader(date: LocalDate, modifier: Modifier) {
    val today = LocalDate.now()
    val label = when {
        date == today -> "today"
        date == today.minusDays(1) -> "yesterday"
        date.year == today.year -> date.format(DateTimeFormatter.ofPattern("EEEE, d MMMM")).lowercase()
        else -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)).lowercase()
    }
    Box(contentAlignment = Alignment.Center, modifier = modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp)) {
        Text(label, color = Palette.TextDim, fontSize = 21.sp, lineHeight = 22.sp, fontFamily = Hand)
    }
}

/** Your partner did something for the pet: a butter-yellow sticker with her picture. Tap it to go and see her. */
@Composable
private fun PetSticker(text: String, species: Species?, modifier: Modifier, onOpen: () -> Unit) {
    val moves = rememberMoves()
    Box(modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp), contentAlignment = Alignment.Center) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .height(62.dp)
                .moved(moves)
                .press {
                    moves.play(listOf(Key(), Key(turn = -2f, sx = 1.03f), Key(turn = 1.4f, sx = 1.02f), Key()), 520)
                    onOpen()
                }
                .inkCard(Palette.Butter, InkCream, radius = 2f, seed = 43)
                .padding(start = 12.dp, end = 16.dp),
        ) {
            PetFigure(species, Modifier.size(46.dp, 52.dp))
            Text(text, color = StickerText, fontSize = 21.sp, lineHeight = 22.sp, fontFamily = Hand, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private val StickerText = Color(0xFF3A1F38)
private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

/**
 * A bubble with the design's lopsided corners: each corner its own ellipse, the one nearest the sender pinched in.
 * Radii in dp, (across, down) per corner.
 */
private class BlobShape(private val radii: FloatArray) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val d = density.density
        fun corner(i: Int) = CornerRadius(radii[i * 2] * d, radii[i * 2 + 1] * d)
        return Outline.Rounded(RoundRect(0f, 0f, size.width, size.height, corner(0), corner(1), corner(2), corner(3)))
    }
}

// Top left, top right, bottom right, bottom left: theirs pinched at the bottom left, yours at the bottom right.
private val TheirShape = BlobShape(floatArrayOf(20f, 28f, 27f, 21f, 23f, 27f, 8f, 9f))
private val MyShape = BlobShape(floatArrayOf(26f, 22f, 20f, 28f, 8f, 9f, 24f, 26f))

/**
 * One message: yours pink on the right, theirs plum on the left. Under the last of a run, when it was sent (and for
 * yours, whether it's been seen). Double tap to heart it: it wiggles and throws hearts, and a filled heart pops onto
 * its corner. Long press to reply, copy or heart.
 */
@Composable
private fun Bubble(
    row: ChatRow.Message,
    maxWidth: Dp,
    entrance: Entrance,
    order: Int,
    onOpenPhoto: (String) -> Unit,
    hearts: Pair<Boolean, Boolean>?,
    preview: LinkPreview?,
    onHeart: (String, Boolean) -> Unit,
    quoted: StoredMessage?,
    fountain: Fountain,
    onReply: (StoredMessage) -> Unit,
    onCopy: (String) -> Unit,
    onQuote: (String) -> Unit,
    modifier: Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    val calm = LocalCalm.current
    val mine = row.message.fromMe
    val kind = row.message.kind
    val uid = row.message.uid
    val iHearted = hearts?.first == true
    val heartIn by animateFloatAsState(if (hearts != null) 1f else 0f, tween(260, easing = EaseOut), label = "heart")
    val appear = remember { Animatable(if (entrance == Entrance.NONE || calm) 1f else 0f) }
    LaunchedEffect(Unit) {
        when (entrance) {
            Entrance.RISE -> {
                delay(PAGE_WAIT_MS + (order + 1) * 30L)
                appear.animateTo(1f, tween(200, easing = EaseOut))
            }
            Entrance.POP -> appear.animateTo(1f, tween(300, easing = EaseOut))
            Entrance.NONE -> Unit
        }
    }
    val moves = rememberMoves()
    val spot = remember { Spot() }
    val shape = if (mine) MyShape else TheirShape
    Column(
        horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = if (row.first) 8.dp else 4.dp)
            .graphicsLayer {
                val t = appear.value
                alpha = t.coerceIn(0f, 1f)
                if (entrance == Entrance.POP) {
                    // Out of its corner: from 0.6 and a little turned, to full size.
                    scaleX = 0.6f + 0.4f * t
                    scaleY = scaleX
                    rotationZ = -4f * (1f - t)
                    transformOrigin = TransformOrigin(if (mine) 1f else 0f, 1f)
                } else {
                    translationY = (1f - t) * 34.dp.toPx()
                }
            },
    ) {
        Box(Modifier.padding(bottom = if (hearts != null) 12.dp else 0.dp)) {
            Column(
                horizontalAlignment = Alignment.Start,
                modifier = Modifier
                    .widthIn(max = maxWidth)
                    .spot(spot)
                    .moved(moves)
                    // Double tap: heart it. Long press: reply, copy, heart.
                    .pointerInput(uid, iHearted, kind) {
                        val live = uid != null && row.message.status != null
                        detectTapGestures(
                            onDoubleTap = if (live && kind != "photo") ({
                                moves.play(listOf(Key(), Key(sx = 1.06f, turn = -1.5f), Key()), 420)
                                if (!iHearted) fountain.burst(spot.at)
                                onHeart(uid!!, !iHearted)
                            }) else null,
                            onLongPress = { menu = true },
                        )
                    }
                    .penBubble(shape, if (mine) Palette.Rose else Palette.PlumHigh)
                    .padding(horizontal = if (kind == "photo") 4.dp else 16.dp, vertical = if (kind == "photo") 4.dp else 8.dp),
            ) {
                if (row.message.replyTo != null) Quote(quoted, mine) { row.message.replyTo?.let(onQuote) }
                if (kind == "voice" && uid != null) {
                    VoiceContent(uid, mine)
                } else if (kind == "photo" && uid != null) {
                    PhotoContent(uid, maxWidth) { onOpenPhoto(uid) }
                } else if (row.message.media) {
                    Text("📎 Media not imported", color = if (mine) Palette.Ink else Palette.TextDim, fontStyle = FontStyle.Italic, fontSize = 15.sp)
                } else {
                    SnugText(
                        // *bold*, _italic_, ~strike~ and `mono`, as typed (ChatFormat).
                        ChatFormat.annotated(if (row.shortened) "${row.text}…" else row.text),
                        LocalTextStyle.current.copy(
                            color = if (mine) Palette.Ink else Palette.Text, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold,
                            lineBreak = LineBreak.Simple,
                        ),
                    )
                    if (preview != null) PreviewCard(preview, mine)
                    if (row.shortened) Text("Long message, shortened here", color = (if (mine) Palette.Ink else Palette.Text).copy(alpha = 0.85f), fontStyle = FontStyle.Italic, fontSize = 12.sp)
                }
            }
            if (hearts != null || heartIn > 0f) {
                Hearts(
                    both = hearts?.first == true && hearts.second,
                    modifier = Modifier
                        .align(if (mine) Alignment.BottomStart else Alignment.BottomEnd)
                        .offset(x = if (mine) (-17).dp else 17.dp, y = 3.dp)
                        .graphicsLayer {
                            scaleX = heartIn
                            scaleY = heartIn
                            rotationZ = (1f - heartIn) * -30f
                        },
                )
            }
            DropdownMenu(
                expanded = menu,
                onDismissRequest = { menu = false },
                containerColor = Palette.PlumHigh,
                shape = RoundedCornerShape(18.dp),
            ) {
                val live = uid != null && row.message.status != null
                if (live) {
                    DropdownMenuItem(
                        text = { Text("Reply", color = Palette.Text, fontWeight = FontWeight.Bold) },
                        onClick = {
                            menu = false
                            onReply(row.message)
                        },
                    )
                }
                if (kind == null && !row.message.media) {
                    DropdownMenuItem(
                        text = { Text("Copy", color = Palette.Text, fontWeight = FontWeight.Bold) },
                        onClick = {
                            menu = false
                            onCopy(row.text)
                        },
                    )
                }
                if (live) {
                    DropdownMenuItem(
                        text = { Text(if (iHearted) "Remove heart" else "Heart ❤️", color = Palette.Text, fontWeight = FontWeight.Bold) },
                        onClick = {
                            menu = false
                            if (!iHearted) fountain.burst(spot.at)
                            onHeart(uid!!, !iHearted)
                        },
                    )
                }
            }
        }
        if (row.last) {
            Text(
                stamp(row),
                color = Palette.TextDim,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp),
            )
        }
    }
}

/** What a link leads to, under the message. In words only, and never opened from here: a browser would go around Tor. */
@Composable
private fun PreviewCard(preview: LinkPreview, mine: Boolean) {
    val ink = if (mine) Palette.Ink else Palette.Text
    Row(Modifier.padding(top = 8.dp).height(IntrinsicSize.Min)) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(if (mine) Palette.Ink else Palette.RoseText))
        Column(Modifier.padding(start = 12.dp)) {
            Text(preview.title, color = ink, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (preview.about.isNotEmpty()) Text(preview.about, color = ink, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(preview.site, color = ink.copy(alpha = 0.85f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Under the last of a run: the time, and for yours how far it got ("Seen 21:04"). */
private fun stamp(row: ChatRow.Message): String = if (!row.message.fromMe) {
    if (cameLate(row.message)) "${row.time} · ${Arrival.note(row.message.sentAt, row.message.receivedAt!!, ZoneId.systemDefault(), timeFormat)}" else row.time
} else when (row.message.status) {
    "queued" -> "Waiting to send"
    "sent" -> "Sent ${row.time}"
    "delivered" -> "Delivered ${row.time}"
    "seen" -> "Seen ${row.time}"
    else -> row.time
}

/** A filled heart on a bubble's corner, as in the design; two, overlapping, when you've both hearted it. */
@Composable
private fun Hearts(both: Boolean, modifier: Modifier) {
    val heart = remember { PathParser().parsePathString(HEART).toPath() }
    Canvas(modifier.size(if (both) 46.dp else 34.dp, 34.dp)) {
        val unit = 34.dp.toPx() / 24f
        val edge = Stroke(width = 1.8f, join = StrokeJoin.Round)
        fun one(dx: Float, turn: Float, color: Color) = translate(dx, 0f) {
            rotate(turn, Offset(12f * unit, 12f * unit)) {
                scale(unit, unit, Offset.Zero) {
                    drawPath(heart, color)
                    drawPath(heart, InkCream, style = edge)
                }
            }
        }
        if (both) one(12.dp.toPx(), 12f, Palette.Rose)
        one(0f, if (both) -8f else 0f, Palette.HeartRed)
    }
}

/** Three dots, mint, butter and pink, bobbing one after another while the partner types. */
@Composable
private fun TypingBubble(modifier: Modifier) {
    val calm = LocalCalm.current
    val time by rememberInfiniteTransition(label = "typing").animateFloat(
        0f, 1f, infiniteRepeatable(tween(800, easing = LinearEasing)), label = "t",
    )
    Box(modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .penBubble(TheirShape, Palette.PlumHigh)
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) {
            listOf(Palette.Mint, Palette.Butter, Palette.Rose).forEachIndexed { i, color ->
                Box(
                    Modifier
                        .size(9.dp)
                        .graphicsLayer {
                            if (calm) return@graphicsLayer
                            // The design's bob: up and turned one way, back down turned the other.
                            val phase = ((time - i * 0.175f) % 1f + 1f) % 1f
                            val wave = kotlin.math.sin(phase * 2 * Math.PI).toFloat()
                            translationY = -(1f - kotlin.math.cos(phase * 2 * Math.PI).toFloat()) / 2f * 6.dp.toPx()
                            rotationZ = 0.5f + wave * 2.5f
                        }
                        .clip(CircleShape)
                        .background(color),
                )
            }
        }
    }
}

/**
 * Where you write, as in the design: a round "+" for a photo (it spins), the hand-drawn field, the mic (it pulses),
 * and the pink button that sends what you wrote (the plane flies off) or, with nothing written, a thinking-of-you
 * touch (the heart beats and throws hearts).
 */
@Composable
private fun Composer(
    draft: String,
    enabled: Boolean,
    partner: String,
    onPhoto: () -> Unit,
    onMic: () -> Unit,
    onDraft: (String) -> Unit,
    onTouch: (Offset) -> Unit,
    onSend: () -> Unit,
) {
    val typed = draft.isNotBlank()
    val latestDraft by rememberUpdatedState(draft)
    val spot = remember { Spot() }
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .rise(2)
            .padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 16.dp)
            .alpha(if (enabled) 1f else 0.75f),
    ) {
        InkButton(InkIcons.Plus, "Add a photo", listOf(Key(), Key(turn = 190f), Key(turn = 180f)), ms = 600, seed = 53, size = 48.dp, enabled = enabled, onClick = onPhoto)
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).inkShape(Palette.PlumHigh, InkCream, null, 24.dp, seed = 55),
        ) {
            // Made anew when the setting changes: what Enter does is fixed when a field is made.
            key(ChatOptions.enterSends) { PrivateTextField(
                value = draft,
                onValueChange = onDraft,
                singleLine = ChatOptions.enterSends,
                onEnter = if (ChatOptions.enterSends) ({ if (enabled && latestDraft.isNotBlank()) onSend() }) else null,
                hint = if (enabled) "Say something" else "Pair first",
                enabled = enabled,
                textSizeSp = 17f,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) }
        }
        InkButton(
            InkIcons.Mic, "Record a voice note", listOf(Key(), Key(sx = 1.3f), Key(sx = 0.92f), Key(sx = 1.15f), Key()),
            ms = 800, seed = 57, size = 48.dp, enabled = enabled, onClick = onMic,
        )
        // Same button, two jobs; the icon springs from one to the other.
        AnimatedContent(
            typed,
            transitionSpec = { scaleIn(tween(240, easing = EaseOut)) + fadeIn() togetherWith scaleOut(tween(120)) + fadeOut(tween(120)) },
            label = "send",
            modifier = Modifier.spot(spot),
        ) { send ->
            if (send) {
                InkButton(
                    InkIcons.Send, "Send message",
                    listOf(Key(), Key(x = -4f, y = 4f), Key(x = 34f, y = -34f, sx = 0.6f), Key()),
                    ms = 560, seed = 59, size = 48.dp, fill = Palette.Rose, tint = Palette.Ink, enabled = enabled, onClick = onSend,
                )
            } else {
                InkButton(
                    InkIcons.Heart, "Send $partner a thinking of you touch",
                    listOf(Key(), Key(sx = 1.45f), Key(sx = 0.9f), Key()),
                    ms = 520, seed = 59, size = 48.dp, fill = Palette.Rose, tint = Palette.Ink, enabled = enabled,
                ) { onTouch(spot.at) }
            }
        }
    }
}

/** What a reply quotes: who said it and a line of it. Tap to jump to the original. */
@Composable
private fun Quote(quoted: StoredMessage?, mine: Boolean, onTap: () -> Unit) {
    val ink = if (mine) Palette.Ink else Palette.Text
    Row(
        modifier = Modifier
            .padding(bottom = 8.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (mine) Palette.Ink.copy(alpha = 0.1f) else Palette.Rose.copy(alpha = 0.12f))
            .clickable(onClick = onTap),
    ) {
        Box(Modifier.width(3.dp).height(42.dp).background(if (mine) Palette.Ink else Palette.RoseText))
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Text(
                when {
                    quoted == null -> "Earlier message"
                    quoted.fromMe -> "You"
                    else -> "Your partner"
                },
                color = if (mine) Palette.Ink else Palette.RoseText,
                fontSize = 12.sp,
                fontWeight = FontWeight.ExtraBold,
            )
            Text(quoted?.let(::preview).orEmpty(), color = ink.copy(alpha = 0.85f), fontSize = 13.sp, maxLines = 1)
        }
    }
}

/** Above the composer while replying: what you're answering, and an X to stop. */
@Composable
private fun ReplyBar(quoted: StoredMessage, partner: String, onCancel: () -> Unit) {
    val ink = rememberInk()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 4.dp)
            .inkCard(Palette.PlumHigh, InkCream, radius = 16f, seed = 63)
            .padding(start = 16.dp),
    ) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(if (quoted.fromMe) "Replying to yourself" else "Replying to $partner", color = Palette.RoseText, fontSize = 20.sp, lineHeight = 22.sp, fontFamily = Hand)
            Text(preview(quoted), color = Palette.TextDim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(44.dp).press(ink = ink, onClick = onCancel)) {
            InkIcon(InkIcons.Close, Palette.TextDim, ink, size = 20.dp, width = 2.4f, first = 0)
        }
    }
}

private fun preview(message: StoredMessage): String = when (message.kind) {
    "voice" -> "🎤 Voice message"
    "photo" -> "📷 Photo"
    else -> message.text.lineSequence().firstOrNull().orEmpty().take(80)
}

/**
 * Copies a message, flagged sensitive so Android 13+ hides it from the clipboard preview, and
 * clears it again after a minute so it doesn't linger for other apps or the keyboard to see.
 */
private fun copySensitive(context: android.content.Context, text: String) {
    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java) ?: return
    val clip = android.content.ClipData.newPlainText("", text)
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    clipboard.setPrimaryClip(clip)
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
        runCatching {
            val now = clipboard.primaryClip
            if (now != null && now.itemCount > 0 && now.getItemAt(0).text?.toString() == text) {
                if (android.os.Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
            }
        }
    }, 60_000)
}

private const val GROUP_MS = 3 * 60_000L
private const val TOUCH_GAP_MS = 2_500L

/** What you call your partner on this phone. Kept in the vault; they never see it. */
/** Adding a photo: the app's own camera (it never reaches the gallery), or one from the gallery. */
@Composable
private fun ChoosePhoto(onDismiss: () -> Unit, onCamera: () -> Unit, onGallery: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        GlassCard(Modifier.fillMaxWidth(), padding = 22.dp) {
            Text("Add a photo", color = Palette.Text, fontSize = 30.sp, fontFamily = Hand)
            Text("Take it here and it's only ever in this app, never in your gallery.", color = Palette.TextDim, fontSize = 15.sp)
            PrimaryButton("Camera", Modifier.fillMaxWidth(), onClick = onCamera)
            app.pocketcalc.ui.theme.SecondaryButton("Gallery", Modifier.fillMaxWidth(), onClick = onGallery)
        }
    }
}

/** After a gallery photo is sent: it's in the vault now, so the original can go. Android asks once more before it does. */
@Composable
private fun DeleteOriginal(onDismiss: () -> Unit, onDelete: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        GlassCard(Modifier.fillMaxWidth(), padding = 22.dp) {
            Text("Delete the original?", color = Palette.Text, fontSize = 30.sp, fontFamily = Hand)
            Text("The photo is kept in this app now. Delete the one in your gallery so it's only here?", color = Palette.TextDim, fontSize = 15.sp)
            PrimaryButton("Delete", Modifier.fillMaxWidth(), onClick = onDelete)
            app.pocketcalc.ui.theme.SecondaryButton("Keep", Modifier.fillMaxWidth(), onClick = onDismiss)
        }
    }
}

@Composable
private fun RenameContact(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        GlassCard(Modifier.fillMaxWidth(), padding = 22.dp) {
            Text("Contact name", color = Palette.Text, fontSize = 30.sp, fontFamily = Hand)
            Text("What you call your partner on this phone. Only you see it.", color = Palette.TextDim, fontSize = 15.sp)
            app.pocketcalc.ui.theme.Field {
                PrivateTextField(value = name, onValueChange = { name = it.take(60) }, hint = "Their name", modifier = Modifier.fillMaxWidth())
            }
            PrimaryButton("Save", Modifier.fillMaxWidth(), enabled = name.isNotBlank()) { onSave(name) }
            app.pocketcalc.ui.theme.SecondaryButton("Cancel", Modifier.fillMaxWidth(), onClick = onDismiss)
        }
    }
}
