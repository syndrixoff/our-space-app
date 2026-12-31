package app.pocketcalc.ui

import app.pocketcalc.ui.theme.PlaceholderCards
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.call.CallPlayer
import app.pocketcalc.data.RecordedCall
import app.pocketcalc.data.Recordings
import app.pocketcalc.mind.Heard
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.RoundIcon
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.press
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The calls you both agreed to record: play them, read them, search them, delete them (on both phones). */
@Composable
fun RecordedCalls(recordings: Recordings?, partner: String) {
    val scope = rememberCoroutineScope()
    var calls by remember { mutableStateOf<List<RecordedCall>?>(null) }
    var search by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    val playing by CallPlayer.playing.collectAsState()
    DisposableEffect(Unit) { onDispose { CallPlayer.stop() } }

    suspend fun reload() {
        calls = withContext(Dispatchers.IO) { runCatching { recordings?.all() }.getOrNull().orEmpty() }
    }
    // The partner's track and the words arrive some time after the call.
    LaunchedEffect(recordings) {
        while (true) {
            reload()
            delay(5_000)
        }
    }
    fun play(call: RecordedCall, ms: Long) {
        val from = recordings ?: return
        scope.launch {
            val tracks = withContext(Dispatchers.IO) { listOf(from.track(call.id, true), from.track(call.id, false)) }
            CallPlayer.play(call.id, tracks, ms)
        }
    }

    val all = calls
    if (all == null) {
        PlaceholderCards()
        return
    }
    if (all.isEmpty()) {
        Text("No recorded calls. During a call you can ask to record it; it only starts if you both say yes.", color = Palette.TextDim, fontSize = 16.sp)
        return
    }
    Field(Modifier.fillMaxWidth()) { PrivateTextField(search, { search = it }, Modifier.fillMaxWidth(), hint = "Search what was said") }
    val found = all.map { it to lines(it, partner) }.filter { (_, said) -> search.isBlank() || said.any { search.trim().lowercase() in it.second.text.lowercase() } }
    if (found.isEmpty()) Text("Nothing found.", color = Palette.TextDim, fontSize = 16.sp)
    for ((call, said) in found) GlassCard(Modifier.fillMaxWidth()) {
        val here = playing?.takeIf { it.id == call.id }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RoundIcon(if (here != null) AppIcons.Pause else AppIcons.Play, if (here != null) "Stop" else "Play") { if (here != null) CallPlayer.stop() else play(call, 0) }
            Column(Modifier.weight(1f).press { open = if (open == call.id) null else call.id }) {
                Text(DAY.format(Instant.ofEpochMilli(call.at).atZone(ZoneId.systemDefault())), color = Palette.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text((if (here != null) "${time(here.ms)} of " else "") + time(call.ms) + if (call.theirsHere) "" else " · waiting for $partner's side", color = Palette.TextDim, fontSize = 14.sp)
            }
            RoundIcon(AppIcons.Trash, "Delete", size = 44.dp, tint = Palette.Danger) { deleting = call.id }
        }
        if (deleting == call.id) {
            Text("Delete the sound, the words and what Mochi remembers of it, on both phones? This can't be undone.", color = Palette.Text, fontSize = 15.sp)
            PrimaryButton("Delete on both", Modifier.fillMaxWidth()) {
                deleting = null
                if (here != null) CallPlayer.stop()
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { recordings?.delete(call.id) } }
                    reload()
                }
            }
            SecondaryButton("Keep", Modifier.fillMaxWidth()) { deleting = null }
        }
        if (open == call.id || search.isNotBlank()) {
            if (call.mine == null || call.theirs == null) Text(
                if (call.mine == null) "Your words aren't written down yet." else "$partner's words haven't arrived yet.", color = Palette.TextDim, fontSize = 14.sp,
            )
            for ((who, line) in said.filter { search.isBlank() || search.trim().lowercase() in it.second.text.lowercase() }) {
                val now = here != null && here.ms in line.fromMs..line.toMs
                Column(
                    Modifier.fillMaxWidth().press { play(call, line.fromMs) }.clip(RoundedCornerShape(12.dp))
                        .background(if (now) Palette.PlumHigh else Palette.Glass).padding(8.dp).widthIn(max = 600.dp),
                ) {
                    Text("$who · ${time(line.fromMs)}", color = Palette.TextDim, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Text(line.text, color = Palette.Text, fontSize = 16.sp)
                }
            }
        }
    }
}

/** Both sides' lines in the order they were said. */
internal fun lines(call: RecordedCall, partner: String): List<Pair<String, Heard>> =
    (call.mine.orEmpty().map { "You" to it } + call.theirs.orEmpty().map { partner to it }).sortedBy { it.second.fromMs }

private fun time(ms: Long) = "%d:%02d".format(ms / 60_000, ms / 1_000 % 60)
private val DAY = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
