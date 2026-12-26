package app.pocketcalc.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.activation.Activation
import app.pocketcalc.data.Session
import app.pocketcalc.ui.theme.FormMessage
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.SecurePage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shown once, inside the unlocked space (never on the cover, which must stay a plain calculator): checks this
 * download's code with the website, over Tor. See [Activation].
 */
@Composable
fun ActivationScreen(onDone: () -> Unit, onLock: () -> Unit) {
    val context = LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    var working by remember { mutableStateOf(true) }
    var torProgress by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(attempt) {
        working = true
        problem = null
        val progress = launch {
            while (true) {
                torProgress = withContext(Dispatchers.IO) { runCatching { Session.messenger(context).status().torProgress }.getOrDefault(0) }
                delay(1000)
            }
        }
        try {
            when (withContext(Dispatchers.IO) { Session.messenger(context).activate() }) {
                Activation.Result.DONE -> onDone()
                Activation.Result.USED -> problem = "This copy is already used on another phone. Download your own from syndrix.tech and install it over this one. Nothing you set up here is lost."
                Activation.Result.NO_CODE -> problem = "This file has no download code. Download the app from syndrix.tech and install it over this one. Nothing you set up here is lost."
            }
        } catch (left: CancellationException) {
            throw left
        } catch (failed: Exception) {
            problem = "Couldn't finish. Check that this phone is online, then try again."
        } finally {
            progress.cancel()
        }
        working = false
    }

    SecurePage(
        title = if (working) "Checking your copy" else "Not activated yet",
        subtitle = "This happens once. It goes through Tor and sends only this download's code and a key made on this phone.",
        onBack = onLock,
    ) {
        if (working) {
            CircularProgressIndicator(color = Palette.Rose, strokeWidth = 3.dp, modifier = Modifier.size(36.dp))
            Text(
                if (torProgress < 100) "Connecting to Tor… $torProgress%" else "Asking syndrix.tech…",
                color = Palette.TextDim, fontSize = 14.sp,
            )
            Text("It can take a few minutes the first time. Keep this screen open.", color = Palette.TextFaint, fontSize = 13.sp)
        } else {
            FormMessage(problem)
            PrimaryButton("Try again", Modifier.fillMaxWidth()) { attempt++ }
        }
        SecondaryButton("Lock", Modifier.fillMaxWidth(), onClick = onLock)
    }
}
