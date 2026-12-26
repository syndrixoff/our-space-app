package app.pocketcalc.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import app.pocketcalc.ui.theme.SecurePage
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.FormMessage
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.AppIcons
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.data.Session
import app.pocketcalc.disguise.SecretCode
import app.pocketcalc.intro.WelcomeVideoScreen

/**
 * Shown once, right after install, before the app takes on its disguise:
 * the secret code, then the vault passphrase, then the user's own welcome video.
 */
@Composable
fun SetupScreen(beforePicker: () -> Unit, onFinished: (code: String) -> Unit) {
    // Plain remember, not rememberSaveable: the code must never be written into saved instance state.
    var chosenCode by remember { mutableStateOf<String?>(null) }
    var vaultReady by remember { mutableStateOf(Session.isUnlocked) }
    val code = chosenCode
    if (code == null) {
        CodeStep(onCodeChosen = { chosenCode = it })
    } else if (!vaultReady) {
        CreatePassphraseScreen(migrating = false, onCreated = { vaultReady = true })
    } else {
        WelcomeVideoScreen(
            skipLabel = "Skip — use the default eyes",
            onSkip = { onFinished(code) },
            onSaved = { onFinished(code) },
            beforePicker = beforePicker,
        )
    }
}

@Composable
private fun CodeStep(onCodeChosen: (String) -> Unit) {
    var code by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    val error = when {
        code.isNotEmpty() && !SecretCode.isValid(code) -> "Use ${SecretCode.MIN_LENGTH}–${SecretCode.MAX_LENGTH} digits."
        confirm.isNotEmpty() && confirm != code -> "The codes don't match."
        else -> null
    }

    SecurePage(
        "Choose your secret code",
        "After this, the app looks and works like a calculator. To open your private space, type this code and press =.",
        icon = AppIcons.Heart,
    ) {
        Field(error = code.isNotEmpty() && !SecretCode.isValid(code)) {
            PrivateTextField(value = code, onValueChange = { code = it }, hint = "Secret code", numericSecret = true, modifier = Modifier.fillMaxWidth())
        }
        Field(error = confirm.isNotEmpty() && confirm != code) {
            PrivateTextField(value = confirm, onValueChange = { confirm = it }, hint = "Repeat code", numericSecret = true, modifier = Modifier.fillMaxWidth())
        }
        FormMessage(error)
        Text("Avoid birthdays and anniversaries: they're the first things someone would try.", color = Palette.TextFaint, fontSize = 13.sp)
        PrimaryButton("Set code", Modifier.fillMaxWidth(), enabled = SecretCode.isValid(code) && code == confirm) { onCodeChosen(code) }
    }
}
