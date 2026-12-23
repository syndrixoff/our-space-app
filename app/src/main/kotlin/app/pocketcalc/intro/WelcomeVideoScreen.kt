package app.pocketcalc.intro

import androidx.compose.ui.text.font.FontWeight
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.GlowBackground
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lets the user pick their own video for the welcome page, previews it as characters, and saves it.
 * [beforePicker] runs just before the system picker opens, so the app doesn't lock while it's showing.
 */
@Composable
fun WelcomeVideoScreen(skipLabel: String, onSkip: () -> Unit, onSaved: () -> Unit, beforePicker: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf<Uri?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var frames by remember { mutableStateOf<List<GrayFrame>?>(null) }
    var quarterTurns by remember { mutableIntStateOf(0) }
    var clip by remember { mutableStateOf<AsciiClip?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { picked ->
        if (picked != null) {
            source = picked
            frames = null
            clip = null
            error = null
            quarterTurns = 0
        }
    }
    fun pick() {
        beforePicker()
        picker.launch(PickVisualMediaRequest(PickVisualMedia.VideoOnly))
    }

    LaunchedEffect(source) {
        val uri = source ?: return@LaunchedEffect
        progress = 0f
        try {
            frames = withContext(Dispatchers.Default) { VideoFrames.extract(context, uri) { progress = it } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unreadable: Exception) {
            error = "Couldn't read that video. Try another one."
        }
    }
    LaunchedEffect(frames, quarterTurns) {
        val decoded = frames ?: return@LaunchedEffect
        // Built for this phone's full screen; the preview below shows it scaled down.
        val (width, height) = screenSizePx(context)
        clip = withContext(Dispatchers.Default) {
            ClipBuilder.fullScreen(decoded.map { it.rotated(quarterTurns) }, ClipBuilder.SCREEN_COLS, ClipBuilder.rowsFor(width, height))
        }
    }

    GlowBackground { Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Your welcome video", color = Palette.Text, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
        Text(
            "Pick a short video — your eyes, or a moment you share. When you open your space it plays as " +
                "moving characters. Only the first ${VideoFrames.MAX_SECONDS} seconds are used.",
            color = Palette.TextDim,
        )
        Text(
            "Only the characters are kept, encrypted on this phone. The video itself isn't copied: it stays " +
                "in your gallery, so delete it there if you want no trace.",
            color = Palette.TextFaint,
            fontSize = 13.sp,
        )

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            val ready = clip
            when {
                ready != null -> WelcomePlayer(ready, Modifier.fillMaxSize())
                error != null -> Text(error.orEmpty(), color = Palette.Danger)
                source != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Turning your video into characters…", color = Palette.TextDim)
                    LinearProgressIndicator(progress = { progress }, color = Palette.Rose, trackColor = Palette.Stroke, modifier = Modifier.padding(top = 12.dp))
                }
            }
        }

        val ready = clip
        if (ready != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SecondaryButton("Rotate", Modifier.weight(1f)) { quarterTurns++ }
                PrimaryButton(
                    "Use this",
                    Modifier.weight(1f),
                    enabled = !saving,
                    onClick = {
                        saving = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { WelcomeClip.save(context, ready) }
                                onSaved()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failed: Exception) {
                                error = "Couldn't save it. Try again."
                                clip = null
                            } finally {
                                saving = false
                            }
                        }
                    },
                )
            }
            SecondaryButton("Choose another video", Modifier.fillMaxWidth(), onClick = ::pick)
        } else {
            PrimaryButton("Choose video", Modifier.fillMaxWidth(), enabled = source == null || error != null, onClick = ::pick)
        }
        SecondaryButton(skipLabel, Modifier.fillMaxWidth(), color = Palette.TextDim, onClick = onSkip)
    } }
}
