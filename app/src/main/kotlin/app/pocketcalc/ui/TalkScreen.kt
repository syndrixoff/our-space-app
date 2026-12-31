package app.pocketcalc.ui

import app.pocketcalc.ui.theme.rise
import app.pocketcalc.ui.theme.PlaceholderChat
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.data.Session
import app.pocketcalc.media.Photos
import app.pocketcalc.media.VoiceClip
import app.pocketcalc.media.VoicePlayer
import app.pocketcalc.media.VoiceRecorder
import app.pocketcalc.mind.Alarm
import app.pocketcalc.mind.Company
import app.pocketcalc.mind.Ears
import app.pocketcalc.mind.Finder
import app.pocketcalc.mind.Mind
import app.pocketcalc.mind.Media
import app.pocketcalc.mind.Shown
import app.pocketcalc.mind.Speech
import app.pocketcalc.mind.TalkRow
import app.pocketcalc.pet.PetLogic
import app.pocketcalc.pet.PetModelHost
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.InkCream
import app.pocketcalc.ui.theme.InkIcon
import app.pocketcalc.ui.theme.InkIcons
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.RoundIcon
import app.pocketcalc.ui.theme.ScreenTitle
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.inkShape
import app.pocketcalc.ui.theme.press
import app.pocketcalc.ui.theme.rememberInk
import app.pocketcalc.ui.theme.tick
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Talking with Mochi: type, talk, or show her a photo or a video. It all stays on this phone; your partner never sees it. */
@Composable
fun TalkScreen(withMicrophone: (() -> Unit) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val gate = LocalAppGate.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf(emptyList<TalkRow>()) }
    var company by remember { mutableStateOf<Company?>(null) }
    var draft by remember { mutableStateOf("") }
    // Said and still waiting for its answer, and the answer as far as it is written.
    var asked by remember { mutableStateOf<String?>(null) }
    var answer by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf<Shown?>(null) }
    var preparing by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var recorder by remember { mutableStateOf<VoiceRecorder?>(null) }
    var awake by remember { mutableStateOf(PetModelHost.talks) }
    var waited by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var agreeing by remember { mutableStateOf(false) }
    val hears = remember { Ears.can(context) }
    val speaks = remember { Speech.can(context) }
    val list = rememberLazyListState()

    suspend fun reload() {
        val (talk, who) = withContext(Dispatchers.IO) {
            runCatching {
                val chat = Session.messenger(context)
                val keeper = Session.pet(context)
                val pet = PetLogic.state(chat.petEvents(), System.currentTimeMillis(), ZoneId.systemDefault())
                val names = keeper.names
                Session.mind(context).memories.talk(200) to Company(
                    pet?.name ?: "Mochi", pet?.species?.name?.lowercase() ?: "bunny", names.you?.takeIf { it.isNotBlank() } ?: "your human",
                    names.partner?.takeIf { it.isNotBlank() } ?: chat.partnerName()?.takeIf { it.isNotBlank() } ?: "their partner", keeper.readsChat,
                )
            }.getOrDefault(emptyList<TalkRow>() to null)
        }
        rows = talk
        loaded = true
        company = who
    }

    fun leave() {
        PetModelHost.cancel()
        onBack()
    }
    BackHandler(onBack = ::leave)
    DisposableEffect(Unit) {
        PetModelHost.open(context)
        Mind.talking = true
        Speech.load(context)
        onDispose {
            Mind.talking = false
            recorder?.cancel()
            Speech.close(context)
            PetModelHost.close()
            Thread { Finder.close(); Ears.close() }.start()
        }
    }
    LaunchedEffect(Unit) {
        reload()
        launch(Dispatchers.IO) { if (Finder.hears(context)) Alarm.wake(context) else if (company?.reads == true) Finder.wake(context) }
        val began = System.currentTimeMillis()
        while (isActive) {
            awake = PetModelHost.talks
            waited = !awake && !PetModelHost.busy && System.currentTimeMillis() - began > 3_000
            delay(500)
        }
    }
    LaunchedEffect(rows.size, answer, asked) { if (rows.isNotEmpty() || asked != null) list.animateScrollToItem(0) }

    /** [aloud]: a recording she answers from its sound, instead of [words]. */
    fun send(words: String, spoken: Boolean = false, aloud: VoiceClip? = null) {
        val who = company ?: return
        val showing = shown
        if (asked != null || words.isBlank() && showing == null && aloud == null) return
        Speech.stop()
        asked = if (aloud == null) words else ALOUD
        answer = ""
        notice = null
        scope.launch {
            val said = withContext(Dispatchers.IO) {
                val show = { soFar: String -> scope.launch { if (asked != null) answer = soFar }; Unit }
                runCatching {
                    val mind = Session.mind(context)
                    if (aloud == null) mind.answer(words, showing, spoken, who, show) else mind.answer(aloud, who, show)
                }.getOrNull()
            }
            if (said == null) {
                // Kept, so it needn't be typed again.
                if (draft.isBlank()) draft = words
                notice = "${who.pet} couldn't answer just now. Try again in a moment."
            } else {
                shown = null
                // Spoken to, she speaks; typed to, she writes.
                if (spoken) Speech.answer(context, said)
            }
            reload()
            asked = null
            answer = ""
        }
    }

    fun finishRecording() {
        val active = recorder ?: return
        active.keep()
        recorder = null
        scope.launch {
            preparing = "Listening to what you said…"
            val clip = withContext(Dispatchers.IO) { active.stop() }
            if (clip != null && Session.isUnlocked && Session.mind(context).hears(clip)) {
                preparing = null
                send("", spoken = true, aloud = clip)
                return@launch
            }
            val heard = withContext(Dispatchers.IO) { clip?.let { Media.voice(it.data) }?.let { Ears.hear(context, it) } }
            preparing = null
            val words = heard?.joinToString(" ") { it.text }.orEmpty()
            if (words.isBlank()) notice = if (heard == null) "That didn't work. Try again, or type it." else "I couldn't make out any words."
            else send(words, spoken = true)
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        gate?.afterPicker()
        if (uri != null) scope.launch {
            val video = context.contentResolver.getType(uri)?.startsWith("video/") == true
            preparing = if (video) "Getting the video ready…" else "Getting the photo ready…"
            shown = withContext(Dispatchers.IO) {
                if (video) Media.video(context, uri)?.let { Shown("video", it.frames, it.sound) }
                else Photos.prepare(context, uri)?.let { Shown("photo", listOf(it.jpeg)) }
            }
            preparing = null
            if (shown == null) notice = "Couldn't open that."
        }
    }

    val name = company?.pet ?: "Mochi"
    Column(Modifier.fillMaxSize().background(Palette.Night).statusBarsPadding().imePadding()) {
        ScreenTitle("Talk to $name", ::leave) {
            Box {
                RoundIcon(AppIcons.More, "Menu", size = 44.dp) { menu = true }
                DropdownMenu(menu, { menu = false }, containerColor = Palette.PlumHigh, shape = RoundedCornerShape(18.dp)) {
                    DropdownMenuItem({ Text(if (company?.reads == true) "Stop reading chat" else "Read our chat", color = Palette.Text, fontWeight = FontWeight.Bold) }, onClick = {
                        menu = false
                        if (company?.reads == true) scope.launch {
                            withContext(Dispatchers.IO) { runCatching { Session.pet(context).readsChat = false; Session.mind(context).forget() } }
                            notice = "$name no longer reads your chat, and forgot what was in it."
                            reload()
                        } else agreeing = true
                    })
                    if (speaks) DropdownMenuItem({ Text(if (Speech.aloud) "Voice off" else "Voice on", color = Palette.Text, fontWeight = FontWeight.Bold) }, onClick = {
                        menu = false
                        Speech.setAloud(context, !Speech.aloud)
                    })
                    DropdownMenuItem({ Text("Clear talk", color = Palette.Text, fontWeight = FontWeight.Bold) }, enabled = asked == null, onClick = {
                        menu = false
                        scope.launch {
                            withContext(Dispatchers.IO) { runCatching { Session.mind(context).memories.clearTalk() } }
                            reload()
                        }
                    })
                }
            }
        }
        if (!loaded && asked == null) PlaceholderChat(Modifier.weight(1f)) else LazyColumn(
            state = list, reverseLayout = true, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
            modifier = Modifier.weight(1f).fillMaxWidth().rise(1).padding(horizontal = 24.dp),
        ) {
            if (asked != null) {
                item(key = "answer") { Line(false, answer.ifEmpty { "…" }, null, null) }
                item(key = "asked") { Line(true, asked.orEmpty(), shown?.kind, shown?.pictures?.firstOrNull()) }
            }
            items(rows.asReversed(), key = { it.id }) { row ->
                Line(row.mine, if (row.unwritten) ALOUD else row.text, row.kind, row.picture, if (speaks && !row.mine) ({ Speech.say(context, row.text) }) else null)
            }
            if (rows.isEmpty() && asked == null) item(key = "hello") {
                Text(
                    "Tell $name about your day, or show her something. She thinks on this phone, and nothing you say here reaches your partner or anyone else.",
                    color = Palette.TextDim, fontSize = 16.sp, modifier = Modifier.padding(vertical = 20.dp),
                )
            }
        }
        if (agreeing) {
            GlassCard(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                Text("Let $name read your chat?", color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(
                    "She'll know your messages, listen to voice messages and look at photos you two sent, so she can remember things. It all happens on this phone. " +
                        "Your partner isn't told by the app, so ask first. She never reads disappearing messages.",
                    color = Palette.TextDim, fontSize = 15.sp,
                )
                PrimaryButton("We agree", Modifier.fillMaxWidth()) {
                    agreeing = false
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { Session.pet(context).readsChat = true } }
                        reload()
                    }
                }
                SecondaryButton("No", Modifier.fillMaxWidth()) { agreeing = false }
            }
        }
        val status = preparing ?: notice ?: when {
            awake -> null
            waited -> "$name's bigger brain isn't awake on this phone, so she can't talk right now."
            else -> "$name is waking up…"
        }
        if (status != null) Text(status, color = Palette.TextDim, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        shown?.takeIf { asked == null }?.let { showing ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                Picture(showing.pictures.first(), Modifier.size(64.dp))
                Text(if (showing.kind == "video") "A video for $name" else "A photo for $name", color = Palette.Text, modifier = Modifier.weight(1f))
                RoundIcon(AppIcons.Trash, "Remove", size = 44.dp) { shown = null }
            }
        }
        val recording = recorder
        if (recording != null) RecordingBar(recording, onCancel = {
            recording.cancel()
            recorder = null
        }, onSend = ::finishRecording)
        else Row(
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().rise(2).padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 16.dp),
        ) {
            val ready = asked == null && preparing == null
            Tap(InkIcons.Plus, "Show a photo or a video", 63, ready) {
                gate?.beforePicker()
                pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }
            Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.weight(1f).height(48.dp).inkShape(Palette.PlumHigh, InkCream, null, 24.dp, seed = 65)) {
                PrivateTextField(draft, { draft = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), hint = "Say something to $name", textSizeSp = 17f)
            }
            if (hears && draft.isBlank() && shown == null) Tap(InkIcons.Mic, "Talk to $name", 67, ready && awake) {
                withMicrophone {
                    VoicePlayer.stop()
                    Speech.stop()
                    recorder = VoiceRecorder().also { it.start() }
                    // Both load while they are still speaking, and only for someone who speaks.
                    scope.launch(Dispatchers.IO) { Ears.wake(context) }
                    if (speaks) Speech.wake(context)
                }
            } else Tap(InkIcons.Send, "Send", 69, ready && awake && (draft.isNotBlank() || shown != null), main = true) {
                view.tick()
                val words = draft.trim()
                draft = ""
                send(words)
            }
        }
    }
}

@Composable
private fun Tap(icon: Array<String>, what: String, seed: Int, enabled: Boolean, main: Boolean = false, onClick: () -> Unit) {
    val ink = rememberInk()
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(48.dp).press(enabled, ink = ink, onClick = onClick)
            .inkShape(if (main) Palette.Rose else Palette.PlumHigh, InkCream, ink, 24.dp, seed)
            .semantics { contentDescription = what },
    ) { InkIcon(icon, (if (main) Palette.Ink else Palette.Text).copy(alpha = if (enabled) 1f else 0.45f), ink) }
}

/** Shown until something said aloud is written down. */
private const val ALOUD = "Voice message"

/** One thing said: yours on the right, hers on the left, with a button to hear it ([onHear]). */
@Composable
private fun Line(mine: Boolean, text: String, kind: String?, picture: ByteArray?, onHear: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp, if (mine) Alignment.End else Alignment.Start),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f, fill = false).widthIn(max = 300.dp).clip(RoundedCornerShape(20.dp)).background(if (mine) Palette.Rose else Palette.PlumHigh).padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            if (picture != null) Picture(picture, Modifier.fillMaxWidth().height(180.dp))
            val note = when (kind) { "voice" -> "You said"; "video" -> "A video"; else -> null }
            if (note != null) Text(note, color = Palette.Ink.copy(alpha = 0.85f), fontSize = 13.sp, fontWeight = FontWeight.Bold)
            if (text.isNotBlank()) Text(text, color = if (mine) Palette.Ink else Palette.Text, fontSize = 17.sp, lineHeight = 23.sp)
        }
        if (onHear != null) RoundIcon(AppIcons.Speaker, "Hear it", size = 44.dp, onClick = onHear)
    }
}

@Composable
private fun Picture(jpeg: ByteArray, modifier: Modifier) {
    val image = remember(jpeg) { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = 2 })?.asImageBitmap() }
    if (image != null) Image(image, null, contentScale = ContentScale.Crop, modifier = modifier.clip(RoundedCornerShape(14.dp)))
}
