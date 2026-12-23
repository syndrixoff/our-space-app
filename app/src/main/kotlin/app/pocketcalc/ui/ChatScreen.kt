package app.pocketcalc.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.height
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import app.pocketcalc.ui.theme.HeartBurst
import app.pocketcalc.together.Kinds
import app.pocketcalc.ui.theme.thump
import app.pocketcalc.media.VoiceRecorder
import app.pocketcalc.media.VoicePlayer
import app.pocketcalc.media.Photos
import app.pocketcalc.chat.Attachment
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import app.pocketcalc.ui.theme.tick
import app.pocketcalc.ui.theme.press
import app.pocketcalc.ui.theme.RoundIcon
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.LoveGradient
import app.pocketcalc.ui.theme.GlowBackground
import app.pocketcalc.ui.theme.AppIcons
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.scale
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.border
import androidx.compose.animation.togetherWith
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import app.pocketcalc.background.DeliveryService
import app.pocketcalc.background.Alerts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.chat.ChatStatus
import app.pocketcalc.chat.Messenger
import app.pocketcalc.data.Session
import app.pocketcalc.data.StoredMessage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SETTINGS_TAPS = 5
private const val TAP_WINDOW_MILLIS = 1_500L
private const val PAGE = 300
// Bubbles show at most this many lines; laying out huge imported messages froze the chat.
private const val MAX_LINES = 30

/** A row in the conversation: a message, or the date header above the first message of a day. */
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
}

/**
 * The main screen of the private space: the conversation with your partner, end-to-end encrypted
 * over Tor, including any history imported from WhatsApp or Instagram, each message at its
 * original time. Tapping the logo [SETTINGS_TAPS] times in quick succession opens the hidden settings.
 */
@Composable
fun ChatScreen(
    name: String,
    onOpenSettings: () -> Unit,
    onPair: (safetyNumberOnly: Boolean) -> Unit,
    onPartnerVerified: () -> Unit,
    onOpenMap: () -> Unit,
    onCall: () -> Unit,
    withMicrophone: (() -> Unit) -> Unit,
    beforePicker: () -> Unit,
    afterPicker: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var taps by remember { mutableIntStateOf(0) }
    var lastTap by remember { mutableLongStateOf(0L) }
    var draft by remember { mutableStateOf("") }
    var messenger by remember { mutableStateOf<Messenger?>(null) }
    var status by remember { mutableStateOf<ChatStatus?>(null) }
    var partnerSosAt by remember { mutableStateOf<Long?>(null) }
    var recorder by remember { mutableStateOf<VoiceRecorder?>(null) }
    var viewing by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var lastTouch by remember { mutableLongStateOf(0L) }
    var replyingTo by remember { mutableStateOf<StoredMessage?>(null) }
    // Hearts on messages: for each message, whether you and your partner have hearted it.
    var reactions by remember { mutableStateOf(emptyMap<String, Pair<Boolean, Boolean>>()) }
    var touchSentAt by remember { mutableLongStateOf(0L) }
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
    var importedName by remember { mutableStateOf<String?>(null) }
    var reachedStart by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val chat = withContext(Dispatchers.IO) { Session.messenger(context) }
        messenger = chat
        DeliveryService.start(context)
        withContext(Dispatchers.IO) { chat.warmUp() }
        // Reload the newest page whenever a message arrives, is sent or changes status.
        chat.changes.collect {
            withContext(Dispatchers.IO) {
                val store = Session.store(context)
                val newest = store.latest(PAGE)
                importedName = store.partnerName()
                val first = newest.firstOrNull()
                val older = if (first == null) emptyList() else messages.filter { it.sentAt < first.sentAt || (it.sentAt == first.sentAt && it.id < first.id) }
                if (messages.isEmpty()) reachedStart = newest.size < PAGE
                messages = older + newest
            }
        }
    }
    LaunchedEffect(messenger) {
        val chat = messenger ?: return@LaunchedEffect
        chat.shared.collect {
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
    DisposableEffect(messenger) {
        val chat = messenger
        chat?.setActive(true)
        onDispose { chat?.setActive(false) }
    }
    // Leaving the app locks it, which removes this screen: so while it exists, the chat is on screen.
    DisposableEffect(Unit) {
        Alerts.chatOnScreen = true
        Alerts.clear(context)
        onDispose { Alerts.chatOnScreen = false }
    }

    val zone = remember { ZoneId.systemDefault() }
    // Newest first, because the list is laid out bottom-up like every chat app.
    val rows = remember(messages) {
        buildList {
            var day: LocalDate? = null
            for ((index, message) in messages.withIndex()) {
                val date = Instant.ofEpochMilli(message.sentAt).atZone(zone).toLocalDate()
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
        }.asReversed()
    }

    val listState = rememberLazyListState()
    val view = LocalView.current
    val byUid = remember(messages) { messages.filter { it.uid != null }.associateBy { it.uid!! } }

    fun sendMedia(attachment: Attachment) {
        val chat = messenger ?: return
        scope.launch {
            val sent = withContext(Dispatchers.IO) { runCatching { chat.sendMedia(attachment) }.isSuccess }
            if (!sent) notice = "Couldn't send that. Try again."
            listState.animateScrollToItem(0)
        }
    }

    // The system photo picker: no storage permission, and only the photo you pick is shared with the app.
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        afterPicker()
        if (uri != null) scope.launch {
            notice = "Preparing photo…"
            val photo = withContext(Dispatchers.Default) { Photos.prepare(context, uri) }
            notice = null
            if (photo == null) notice = "Couldn't open that photo." else sendMedia(Attachment("photo", photo.jpeg, width = photo.width, height = photo.height))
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
    // Only messages that arrive while the chat is open float in; history appears as it is.
    val openedAt = remember { System.currentTimeMillis() }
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
    LaunchedEffect(newestFromPartner, atBottom, messenger) {
        val uid = newestFromPartner
        if (uid != null && atBottom) messenger?.seen(uid)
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

    val typing = status?.partnerTyping == true && status?.online == true
    val online = status?.partnerOnline == true && status?.online == true

    GlowBackground(calm = true) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 6.dp),
            ) {
                // Five quick taps on the heart open the hidden settings.
                Avatar(online = online, typing = typing) {
                    val now = SystemClock.elapsedRealtime()
                    taps = if (now - lastTap <= TAP_WINDOW_MILLIS) taps + 1 else 1
                    lastTap = now
                    if (taps >= SETTINGS_TAPS) {
                        taps = 0
                        onOpenSettings()
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(importedName ?: name, color = Palette.Text, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                    AnimatedContent(subtitle(status), transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) }, label = "status") { line ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (line == "online") {
                                Box(Modifier.size(7.dp).clip(CircleShape).background(Palette.Mint))
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(
                                line,
                                color = when (line) {
                                    "typing…" -> Palette.Rose
                                    "online" -> Palette.Mint
                                    else -> Palette.TextDim
                                },
                                fontSize = 13.sp,
                                fontWeight = if (line == "typing…" || line == "online") FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (canSend) {
                    // Thinking of you: a heartbeat on your partner's phone, hearts on yours.
                    RoundIcon(AppIcons.Heart, "Send a touch", size = 46.dp, tint = Palette.Rose) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastTouch > TOUCH_GAP_MS) {
                            lastTouch = now
                            touchSentAt = System.currentTimeMillis()
                            view.thump()
                            messenger?.let { chat -> scope.launch(Dispatchers.IO) { runCatching { chat.share(Kinds.TOUCH, org.json.JSONObject()) } } }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    RoundIcon(AppIcons.Phone, "Call", size = 46.dp, background = LoveGradient, tint = Color.White, onClick = onCall)
                }
            }
            Banner(status, onPair)
            partnerSosAt?.let { SosBanner(onOpenMap) }

            Box(Modifier.fillMaxWidth().weight(1f)) {
                if (messages.isEmpty()) {
                    EmptyChat(Modifier.fillMaxSize(), paired = status?.partner != null, onPair = { onPair(false) })
                } else {
                    val maxBubble = LocalConfiguration.current.screenWidthDp.dp * 0.76f
                    LazyColumn(
                        state = listState,
                        reverseLayout = true,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (typing) item(key = "typing") { TypingBubble(Modifier.animateItem()) }
                        items(rows, key = { it.key }) { row ->
                            when (row) {
                                is ChatRow.Day -> DayHeader(row.date, Modifier.animateItem())
                                is ChatRow.Message -> Bubble(
                                    row, maxBubble,
                                    fresh = row.message.sentAt >= openedAt - 1_500,
                                    onOpenPhoto = { viewing = it },
                                    hearts = row.message.uid?.let { reactions[it] },
                                    quoted = row.message.replyTo?.let { byUid[it] },
                                    onReply = { replyingTo = it },
                                    onCopy = { copySensitive(context, it) },
                                    onQuote = { uid ->
                                        val index = rows.indexOfFirst { r -> r is ChatRow.Message && r.message.uid == uid }
                                        if (index >= 0) scope.launch { listState.animateScrollToItem(index) }
                                    },
                                    onHeart = { uid, on ->
                                        view.tick()
                                        messenger?.let { chat ->
                                            scope.launch(Dispatchers.IO) {
                                                runCatching { chat.share(Kinds.REACTION, org.json.JSONObject().put("of", uid).put("emoji", if (on) "\u2764\uFE0F" else "")) }
                                            }
                                        }
                                    },
                                    modifier = Modifier.animateItem(),
                                )
                            }
                        }
                    }
                }
                // Scrolled up into history: a way back down, with how many new messages are waiting.
                androidx.compose.animation.AnimatedVisibility(
                    visible = !atBottom && messages.isNotEmpty(),
                    enter = scaleIn(spring(dampingRatio = 0.6f)) + fadeIn(),
                    exit = scaleOut() + fadeOut(),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                ) {
                    Box {
                        RoundIcon(AppIcons.Down, "Newest messages", size = 46.dp, background = SolidColor(Palette.GlassHigh)) {
                            scope.launch { listState.animateScrollToItem(0) }
                        }
                        if (unseen > 0) {
                            Text(
                                "$unseen",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.align(Alignment.TopEnd).clip(CircleShape).background(Palette.Rose).padding(horizontal = 6.dp, vertical = 1.dp),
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
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Palette.GlassHigh)
                        .padding(10.dp),
                )
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = replyingTo != null && recorder == null,
                enter = fadeIn() + androidx.compose.animation.expandVertically(),
                exit = fadeOut() + androidx.compose.animation.shrinkVertically(),
            ) {
                replyingTo?.let { quoted -> ReplyBar(quoted) { replyingTo = null } }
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
                onPhoto = {
                    beforePicker()
                    runCatching { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                        .onFailure { afterPicker() }
                },
                onMic = ::startRecording,
                onDraft = {
                    draft = it
                    messenger?.let { chat -> if (it.isBlank()) chat.stoppedTyping() else chat.typing() }
                },
                onSend = {
                    val text = draft.trim()
                    draft = ""
                    view.tick()
                    val answering = replyingTo?.uid
                    replyingTo = null
                    messenger?.let { chat ->
                        chat.stoppedTyping()
                        scope.launch {
                            withContext(Dispatchers.IO) { runCatching { chat.send(text, answering) } }
                            listState.animateScrollToItem(0)
                        }
                    }
                },
            )
        }
    }
    HeartBurst(touchSentAt, Modifier.fillMaxSize(), origin = androidx.compose.ui.geometry.Offset(0.8f, 0.35f), count = 14)
    viewing?.let { uid -> PhotoViewer(uid, onClose = { viewing = null }) }
}

/** Messages from the same person, a few minutes apart, on the same day, run together as one group. */
private fun together(earlier: StoredMessage, later: StoredMessage, zone: ZoneId): Boolean =
    earlier.fromMe == later.fromMe && later.sentAt - earlier.sentAt < GROUP_MS &&
        Instant.ofEpochMilli(earlier.sentAt).atZone(zone).toLocalDate() == Instant.ofEpochMilli(later.sentAt).atZone(zone).toLocalDate()

private fun subtitle(status: ChatStatus?): String {
    val partner = status?.partner
    return when {
        status == null -> "Opening…"
        partner == null -> "Not paired yet"
        partner.identityChanged -> "Their security key changed"
        !partner.verified -> "Confirm your safety number"
        status.online && status.partnerTyping -> "typing…"
        status.online && status.partnerOnline -> "online"
        status.online -> if (status.pending > 0) "End-to-end encrypted · sending…" else "End-to-end encrypted"
        else -> "Connecting securely… ${status.torProgress}%"
    }
}

/** The partner's heart, with a ring of light that turns while they're online and quickens while they type. */
@Composable
private fun Avatar(online: Boolean, typing: Boolean, onTap: () -> Unit) {
    val glow by animateFloatAsState(if (online) 1f else 0f, tween(500), label = "glow")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(52.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onTap),
    ) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val stroke = 3.dp.toPx()
            drawCircle(Palette.Stroke, radius = size.minDimension / 2 - stroke, style = Stroke(stroke))
        }
        // The turning ring exists only while it's visible, so an offline partner costs no frames at all.
        if (online || glow > 0f) Ring(typing) { glow }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(40.dp).clip(CircleShape).background(Palette.PlumHigh),
        ) { Logo(Modifier.size(24.dp)) }
    }
}

@Composable
private fun Ring(typing: Boolean, glow: () -> Float) {
    val spin by rememberInfiniteTransition(label = "ring").animateFloat(
        0f, 360f, infiniteRepeatable(tween(if (typing) 1_400 else 4_000, easing = LinearEasing)), label = "spin",
    )
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
        val stroke = 3.dp.toPx()
        rotate(spin) {
            drawCircle(
                Brush.sweepGradient(listOf(Palette.Rose, Palette.Violet, Palette.Peach, Palette.Rose)),
                radius = size.minDimension / 2 - stroke,
                style = Stroke(stroke),
                alpha = glow(),
            )
        }
    }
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
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Palette.Glass)
            .border(1.dp, Palette.Rose.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
            .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
    ) {
        Icon(AppIcons.Lock, null, tint = Palette.Rose, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, color = Palette.Text, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(
            action,
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .padding(start = 10.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(LoveGradient)
                .press { onPair(safetyOnly) }
                .padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

/** The partner asked for help: impossible to miss, one tap from the map. */
@Composable
private fun SosBanner(onOpenMap: () -> Unit) {
    val pulse by rememberInfiniteTransition(label = "sos").animateFloat(
        0.75f, 1f, infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "pulse",
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .graphicsLayer { alpha = pulse }
            .clip(RoundedCornerShape(20.dp))
            .background(Brush.horizontalGradient(listOf(Color(0xFFE53935), Color(0xFFFF5C7A))))
            .press(onClick = onOpenMap)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Icon(AppIcons.Pin, null, tint = Color.White, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text("Your partner sent an SOS", color = Color.White, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
        Text("See where", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}

@Composable
private fun EmptyChat(modifier: Modifier, paired: Boolean, onPair: () -> Unit) {
    val beat by app.pocketcalc.ui.theme.rememberHeartbeat()
    Box(contentAlignment = Alignment.Center, modifier = modifier.padding(32.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(96.dp)
                    .graphicsLayer {
                        scaleX = beat
                        scaleY = beat
                    }
                    .clip(CircleShape)
                    .background(Palette.Glass),
            ) { Logo(Modifier.size(52.dp)) }
            Text(if (paired) "Say hi" else "Just the two of you", color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                if (paired) "Everything you send stays between your two phones." else
                    "Pair with your partner, in person, to start chatting. Everything you send stays between your two phones.",
                color = Palette.TextDim,
                textAlign = TextAlign.Center,
            )
            if (!paired) PrimaryButton("Pair with your partner", onClick = onPair)
        }
    }
}

@Composable
private fun DayHeader(date: LocalDate, modifier: Modifier) {
    val today = LocalDate.now()
    val label = when {
        date == today -> "Today"
        date == today.minusDays(1) -> "Yesterday"
        date.year == today.year -> date.format(DateTimeFormatter.ofPattern("EEE, d MMM"))
        else -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    }
    Box(contentAlignment = Alignment.Center, modifier = modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text(
            label,
            color = Palette.TextDim,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(Palette.Glass)
                .border(1.dp, Palette.Stroke, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 5.dp),
        )
    }
}

private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

/**
 * One message. Yours glow rose to violet on the right; theirs are frosted glass on the left.
 * Messages in a run share a group: tight spacing, softened inner corners, a small tail on the last.
 * A message that arrives while you're looking floats up into place.
 */
@Composable
private fun Bubble(
    row: ChatRow.Message,
    maxWidth: Dp,
    fresh: Boolean,
    onOpenPhoto: (String) -> Unit,
    hearts: Pair<Boolean, Boolean>?,
    onHeart: (String, Boolean) -> Unit,
    quoted: StoredMessage?,
    onReply: (StoredMessage) -> Unit,
    onCopy: (String) -> Unit,
    onQuote: (String) -> Unit,
    modifier: Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    val mine = row.message.fromMe
    val kind = row.message.kind
    val uid = row.message.uid
    val iHearted = hearts?.first == true
    // A double tap hearts it (or takes the heart back); the heart pops in with a spring.
    val heartScale by animateFloatAsState(if (hearts != null) 1f else 0f, spring(dampingRatio = 0.45f, stiffness = 500f), label = "heart")
    val appear = remember { Animatable(if (fresh) 0f else 1f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, spring(dampingRatio = 0.68f, stiffness = 380f)) }
    val big = 20.dp
    val small = 6.dp
    val shape = if (mine) {
        RoundedCornerShape(topStart = big, topEnd = if (row.first) big else small, bottomEnd = if (row.last) 4.dp else small, bottomStart = big)
    } else {
        RoundedCornerShape(topStart = if (row.first) big else small, topEnd = big, bottomEnd = big, bottomStart = if (row.last) 4.dp else small)
    }
    Box(
        contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = if (row.first) 8.dp else 2.dp)
            .graphicsLayer {
                val t = appear.value
                alpha = t.coerceIn(0f, 1f)
                translationY = (1f - t) * 36.dp.toPx()
                scaleX = 0.88f + 0.12f * t
                scaleY = 0.88f + 0.12f * t
                transformOrigin = TransformOrigin(if (mine) 1f else 0f, 1f)
            },
    ) {
        Column(
            horizontalAlignment = Alignment.End,
            modifier = Modifier
                .widthIn(max = maxWidth)
                .padding(bottom = if (hearts != null) 10.dp else 0.dp)
                // Double tap: heart it. Long press: reply, copy, heart.
                .pointerInput(uid, iHearted, kind) {
                    val live = uid != null && row.message.status != null
                    detectTapGestures(
                        onDoubleTap = if (live && kind != "photo") ({ onHeart(uid!!, !iHearted) }) else null,
                        onLongPress = { menu = true },
                    )
                }
                .clip(shape)
                .background(if (mine) LoveGradient else SolidColor(Palette.GlassHigh))
                .then(if (mine) Modifier else Modifier.border(1.dp, Palette.Stroke, shape))
                .padding(horizontal = if (kind == "photo") 4.dp else 14.dp, vertical = if (kind == "photo") 4.dp else 9.dp),
        ) {
            if (row.message.replyTo != null) Quote(quoted, mine) { row.message.replyTo?.let(onQuote) }
            if (kind == "voice" && uid != null) {
                VoiceContent(uid, mine)
            } else if (kind == "photo" && uid != null) {
                PhotoContent(uid, maxWidth) { onOpenPhoto(uid) }
            } else if (row.message.media) {
                Text("📎 Media not imported", color = Palette.TextDim, fontStyle = FontStyle.Italic, fontSize = 15.sp)
            } else {
                Text(if (row.shortened) "${row.text}…" else row.text, color = if (mine) Color.White else Palette.Text, fontSize = 16.sp)
                if (row.shortened) Text("Long message, shortened here", color = Color.White.copy(alpha = 0.6f), fontStyle = FontStyle.Italic, fontSize = 12.sp)
            }
            if (row.last) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp, end = if (kind == "photo") 8.dp else 0.dp, bottom = if (kind == "photo") 2.dp else 0.dp)) {
                    Text(row.time, color = (if (mine) Color.White else Palette.TextDim).copy(alpha = 0.7f), fontSize = 11.sp)
                    if (mine) {
                        val (tick, color) = when (row.message.status) {
                            "queued" -> "  ◌" to Color.White.copy(alpha = 0.6f)
                            "sent" -> "  ✓" to Color.White.copy(alpha = 0.7f)
                            // Seen ticks light up mint.
                            "seen" -> "  ✓✓" to Palette.Mint
                            "delivered" -> "  ✓✓" to Color.White.copy(alpha = 0.75f)
                            else -> "" to Color.Unspecified
                        }
                        Text(tick, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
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
                    text = { Text(if (iHearted) "Remove heart" else "Heart \u2764\uFE0F", color = Palette.Text, fontWeight = FontWeight.Bold) },
                    onClick = {
                        menu = false
                        onHeart(uid!!, !iHearted)
                    },
                )
            }
        }
        if (hearts != null || heartScale > 0f) {
            Text(
                if (hearts?.first == true && hearts.second) "\u2764\uFE0F 2" else "\u2764\uFE0F",
                fontSize = 12.sp,
                color = Palette.Text,
                modifier = Modifier
                    .align(if (mine) Alignment.BottomEnd else Alignment.BottomStart)
                    .padding(horizontal = 10.dp)
                    .graphicsLayer {
                        scaleX = heartScale
                        scaleY = heartScale
                    }
                    .clip(RoundedCornerShape(12.dp))
                    .background(Palette.PlumHigh)
                    .border(1.dp, Palette.Stroke, RoundedCornerShape(12.dp))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
    }
}

/** Three dots that bounce one after another while the partner types. */
@Composable
private fun TypingBubble(modifier: Modifier) {
    val time by rememberInfiniteTransition(label = "typing").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1_100, easing = LinearEasing)), label = "t",
    )
    Box(modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 4.dp))
                .background(Palette.GlassHigh)
                .border(1.dp, Palette.Stroke, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 4.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            repeat(3) { i ->
                val phase = ((time - i * 0.18f) % 1f + 1f) % 1f
                val lift = if (phase < 0.4f) kotlin.math.sin(phase / 0.4f * Math.PI).toFloat() else 0f
                Box(
                    Modifier
                        .size(8.dp)
                        .graphicsLayer { translationY = -lift * 6.dp.toPx() }
                        .clip(CircleShape)
                        .background(Palette.TextDim.copy(alpha = 0.5f + 0.5f * lift)),
                )
            }
        }
    }
}

/**
 * Where you type. A photo button sits inside the field; on the right, the mic while the field is
 * empty and the send button (springing into colour) as soon as there's something to send.
 */
@Composable
private fun Composer(draft: String, enabled: Boolean, onPhoto: () -> Unit, onMic: () -> Unit, onDraft: (String) -> Unit, onSend: () -> Unit) {
    val typed = draft.isNotBlank()
    val pop by animateFloatAsState(
        if (enabled) 1f else 0.86f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "send",
    )
    Row(
        verticalAlignment = Alignment.Bottom,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .alpha(if (enabled) 1f else 0.5f),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(26.dp))
                .background(Palette.GlassHigh)
                .border(1.dp, Palette.Stroke, RoundedCornerShape(26.dp))
                .padding(start = 18.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        ) {
            PrivateTextField(
                value = draft,
                onValueChange = onDraft,
                hint = if (enabled) "Message" else "Pair first",
                enabled = enabled,
                modifier = Modifier.weight(1f).padding(vertical = 2.dp),
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(40.dp).clip(CircleShape).press(enabled = enabled, onClick = onPhoto),
            ) { Icon(AppIcons.Photo, "Send a photo", tint = Palette.TextDim, modifier = Modifier.size(22.dp)) }
        }
        Spacer(Modifier.width(8.dp))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(52.dp)
                .graphicsLayer {
                    scaleX = pop
                    scaleY = pop
                }
                .clip(CircleShape)
                .background(if (enabled) LoveGradient else SolidColor(Palette.GlassHigh))
                .press(enabled = enabled, scale = 0.88f, onClick = if (typed) onSend else onMic),
        ) {
            AnimatedContent(typed, transitionSpec = { (scaleIn(spring(dampingRatio = 0.5f)) + fadeIn()) togetherWith (scaleOut() + fadeOut()) }, label = "action") { send ->
                if (send) {
                    Icon(AppIcons.Send, "Send", tint = Color.White, modifier = Modifier.size(22.dp).offset(x = 2.dp))
                } else {
                    Icon(AppIcons.Mic, "Record a voice message", tint = if (enabled) Color.White else Palette.TextFaint, modifier = Modifier.size(24.dp))
                }
            }
        }
    }
}

/** What a reply quotes: who said it and a line of it. Tap to jump to the original. */
@Composable
private fun Quote(quoted: StoredMessage?, mine: Boolean, onTap: () -> Unit) {
    Row(
        modifier = Modifier
            .padding(bottom = 6.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (mine) Color.White.copy(alpha = 0.16f) else Palette.Rose.copy(alpha = 0.12f))
            .clickable(onClick = onTap),
    ) {
        Box(Modifier.width(3.dp).height(42.dp).background(if (mine) Color.White else Palette.Rose))
        Column(Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
            Text(
                when {
                    quoted == null -> "Earlier message"
                    quoted.fromMe -> "You"
                    else -> "Your partner"
                },
                color = if (mine) Color.White else Palette.Rose,
                fontSize = 12.sp,
                fontWeight = FontWeight.ExtraBold,
            )
            Text(quoted?.let(::preview).orEmpty(), color = (if (mine) Color.White else Palette.Text).copy(alpha = 0.85f), fontSize = 13.sp, maxLines = 1)
        }
    }
}

/** Above the composer while replying: what you're answering, and an X to stop. */
@Composable
private fun ReplyBar(quoted: StoredMessage, onCancel: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Palette.GlassHigh)
            .border(1.dp, Palette.Stroke, RoundedCornerShape(16.dp)),
    ) {
        Box(Modifier.width(4.dp).height(48.dp).background(LoveGradient))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(if (quoted.fromMe) "Replying to yourself" else "Replying to your partner", color = Palette.Rose, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
            Text(preview(quoted), color = Palette.TextDim, fontSize = 13.sp, maxLines = 1)
        }
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(40.dp).clip(CircleShape).press(onClick = onCancel)) {
            Icon(AppIcons.Close, "Cancel reply", tint = Palette.TextDim, modifier = Modifier.size(18.dp))
        }
    }
}

private fun preview(message: StoredMessage): String = when (message.kind) {
    "voice" -> "\uD83C\uDFA4 Voice message"
    "photo" -> "\uD83D\uDCF7 Photo"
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
