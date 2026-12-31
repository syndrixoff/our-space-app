package app.pocketcalc.importing

import app.pocketcalc.ui.theme.fadingScroll
import app.pocketcalc.ui.theme.PlaceholderCards
import app.pocketcalc.ui.theme.PageColumn
import app.pocketcalc.ui.theme.ScreenTitle
import app.pocketcalc.ui.theme.Palette
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.data.Session
import app.pocketcalc.ui.Accent
import java.text.DateFormat
import java.util.Date
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface Step {
    data object Choose : Step
    data object Reading : Step
    class PickChat(val chats: List<ParsedChat>) : Step
    class PickMe(val chat: ParsedChat) : Step
    data object Saving : Step
    class Done(val added: Int, val total: Int) : Step
    class Failed(val message: String) : Step
}

/**
 * Imports chat history exported from WhatsApp or Instagram into the encrypted message store.
 * [beforePicker] runs just before the system file picker opens, so the app doesn't lock meanwhile.
 */
@Composable
fun ImportScreen(beforePicker: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<Step>(Step.Choose) }
    var picked by remember { mutableStateOf<Uri?>(null) }
    var deleted by remember { mutableStateOf<Boolean?>(null) }
    BackHandler(onBack = onDone)

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        picked = uri
        deleted = null
        step = Step.Reading
        scope.launch {
            step = try {
                val chats = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { ChatExport.read(it) } ?: error("unreadable")
                }
                if (chats.size == 1) Step.PickMe(chats[0]) else Step.PickChat(chats)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unreadable: Exception) {
                Step.Failed("That file doesn't look like a WhatsApp or Instagram chat export.")
            }
        }
    }

    fun save(chat: ParsedChat, me: String) {
        step = Step.Saving
        scope.launch {
            step = try {
                withContext(Dispatchers.IO) {
                    val store = Session.store(context)
                    val added = store.import(chat, me)
                    Step.Done(added, store.count())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Step.Failed("Couldn't save the messages. Nothing was changed.")
            }
        }
    }

    PageColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Palette.Night)
            .safeDrawingPadding()
            .fadingScroll()
            .padding(horizontal = 24.dp, vertical = 12.dp),
        gap = 16.dp,
    ) {
        ScreenTitle("Import chat history", onDone, sides = 0.dp)

        when (val current = step) {
            Step.Choose -> {
                Text("Bring your old conversation in. Every message keeps its original date and time.", color = Palette.TextDim)
                Heading("From WhatsApp")
                Text(
                    "Open your chat → ⋮ → More → Export chat → Without media. Save the file to your phone (for example to Files), then choose it here.",
                    color = Palette.TextFaint,
                )
                Heading("From Instagram")
                Text(
                    "Settings → Accounts Center → Your information and permissions → Download your information. " +
                        "Choose Messages, format JSON. Instagram emails you when the download is ready (hours to a few days). " +
                        "Download the .zip to your phone, then choose it here.",
                    color = Palette.TextFaint,
                )
                Button(
                    onClick = {
                        beforePicker()
                        picker.launch(arrayOf("text/plain", "application/zip", "application/json", "application/octet-stream"))
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                ) { Text("Choose export file") }
                Text("Text only for now: photos, videos and voice notes show as \"media not imported\".", color = Palette.TextFaint, fontSize = 13.sp)
            }

            Step.Reading, Step.Saving -> {
                Text(if (current == Step.Reading) "Reading the export…" else "Encrypting and saving…", color = Palette.TextDim)
                PlaceholderCards()
            }

            is Step.PickChat -> {
                Heading("Which conversation?")
                Text("Pick the chat with your partner.", color = Palette.TextFaint)
                for (chat in current.chats) {
                    Choice("${chat.title}", "${chat.messages.size} messages · ${range(chat)}") { step = Step.PickMe(chat) }
                }
            }

            is Step.PickMe -> {
                val chat = current.chat
                Text("${chat.messages.size} messages from ${chat.source.label}, ${range(chat)}.", color = Palette.TextDim)
                Heading("Which one is you?")
                Text("Your messages go on the right, your partner's on the left.", color = Palette.TextFaint)
                for (sender in chat.senders.take(6)) {
                    val count = chat.messages.count { it.sender == sender }
                    Choice(sender, "$count messages") { save(chat, sender) }
                }
            }

            is Step.Done -> {
                Heading("Imported")
                Text(
                    if (current.added == 0) "These messages were already here, so nothing was added."
                    else "Added ${current.added} messages. Your chat now holds ${current.total}.",
                    color = Palette.TextDim,
                )
                Text(
                    "The export file you picked is still on your phone, unencrypted. Delete it so there's no readable copy left.",
                    color = Palette.TextFaint,
                )
                when (deleted) {
                    true -> Text("Export file deleted.", color = Accent)
                    false -> Text("Couldn't delete it from here. Delete it in your Files app.", color = Palette.Danger)
                    null -> OutlinedButton(onClick = {
                        deleted = picked?.let { uri ->
                            runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)
                        } ?: false
                    }) { Text("Delete the export file", color = Palette.Bright) }
                }
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Done") }
            }

            is Step.Failed -> {
                Text(current.message, color = Palette.Danger)
                Button(onClick = { step = Step.Choose }, modifier = Modifier.fillMaxWidth()) { Text("Try again") }
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, color = Palette.Bright, fontSize = 20.sp, modifier = Modifier.padding(top = 16.dp))
}

@Composable
private fun Choice(title: String, detail: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.GlassHigh)
            .clickable(onClick = onClick)
            .padding(16.dp),
    ) {
        Text(title, color = Palette.Bright, fontSize = 17.sp)
        Text(detail, color = Palette.TextFaint, fontSize = 13.sp)
    }
}

private fun range(chat: ParsedChat): String {
    val format = DateFormat.getDateInstance(DateFormat.MEDIUM)
    val first = chat.firstAt?.let { format.format(Date(it)) } ?: return ""
    val last = chat.lastAt?.let { format.format(Date(it)) } ?: return first
    return if (first == last) first else "$first – $last"
}
