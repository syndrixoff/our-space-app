package app.pocketcalc.disguise.notes

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.disguise.SecretCode
import app.pocketcalc.ui.PLAIN_HINT
import app.pocketcalc.ui.PLAIN_TEXT
import app.pocketcalc.ui.PrivateTextField
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

private data class Note(val title: String, val body: String)

/** Decoy notes live in plain app storage: whatever the owner writes here is meant to be seen. */
private class NoteStore(context: Context) {
    private val prefs = context.getSharedPreferences("notes", Context.MODE_PRIVATE)

    fun load(): List<Note> {
        val array = JSONArray(prefs.getString("all", "[]"))
        return List(array.length()) { i -> array.getJSONObject(i).let { Note(it.getString("t"), it.getString("b")) } }
    }

    fun save(notes: List<Note>) {
        val array = JSONArray()
        for (note in notes) array.put(JSONObject().put("t", note.title).put("b", note.body))
        prefs.edit().putString("all", array.toString()).apply()
    }
}

/** The notes cover. Saving a note whose title is the secret code opens the private space instead. */
@Composable
fun NotesScreen(isSecretCode: suspend (String) -> Boolean, onSecretCode: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { NoteStore(context) }
    var notes by remember { mutableStateOf(store.load()) }
    // null = list view; -1 = new note; otherwise the index being edited.
    var editing by remember { mutableStateOf<Int?>(null) }

    val current = editing
    if (current == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .safeDrawingPadding(),
        ) {
            Column(Modifier.fillMaxSize()) {
                Text("Notes", color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(20.dp))
                if (notes.isEmpty()) {
                    Text("No notes", color = Color.Gray, modifier = Modifier.padding(horizontal = 20.dp))
                }
                LazyColumn {
                    itemsIndexed(notes) { index, note ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clickable { editing = index }
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                        ) {
                            Text(note.title.ifEmpty { "Untitled" }, color = Color.White, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(note.body, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        HorizontalDivider(color = Color(0xFF222222))
                    }
                }
            }
            FloatingActionButton(
                onClick = { editing = -1 },
                containerColor = Color(0xFFF9A825),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(24.dp),
            ) {
                Text("+", fontSize = 28.sp, color = Color.Black)
            }
        }
    } else {
        val original = notes.getOrNull(current)
        fun keep(edited: Note) {
                when {
                    edited.title.isBlank() && edited.body.isBlank() -> {
                        if (original != null) notes = notes.filterIndexed { i, _ -> i != current }.also(store::save)
                        editing = null
                    }
                    else -> {
                        notes = (if (original == null) notes + edited else notes.mapIndexed { i, n -> if (i == current) edited else n }).also(store::save)
                        editing = null
                    }
                }
        }
        NoteEditor(
            initial = original ?: Note("", ""),
            onDone = { edited ->
                val code = edited.title.trim()
                // The phone's security chip checks the code, off the main thread: it can be slow.
                if (SecretCode.isValid(code)) {
                    scope.launch {
                        if (isSecretCode(code)) {
                            editing = null
                            onSecretCode()
                        } else {
                            keep(edited)
                        }
                    }
                } else {
                    keep(edited)
                }
            },
        )
    }
}

@Composable
private fun NoteEditor(initial: Note, onDone: (Note) -> Unit) {
    var title by remember { mutableStateOf(initial.title) }
    var body by remember { mutableStateOf(initial.body) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.Top,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { onDone(Note(title, body)) }) { Text("Done", color = Color(0xFFF9A825), fontSize = 18.sp) }
        }
        // The cover never takes the private space's look.
        PrivateTextField(
            value = title, onValueChange = { title = it }, hint = "Title", textSizeSp = 24f,
            textColor = PLAIN_TEXT, hintColor = PLAIN_HINT, modifier = Modifier.fillMaxWidth(),
        )
        PrivateTextField(
            value = body,
            onValueChange = { body = it },
            hint = "Note",
            singleLine = false,
            textColor = PLAIN_TEXT,
            hintColor = PLAIN_HINT,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )
    }
}
