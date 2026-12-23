package app.pocketcalc.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.pocketcalc.disguise.SecretCode
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.FormMessage
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.SecurePage
import app.pocketcalc.ui.theme.shake

private const val MAX_WRONG = 5

/**
 * Changes the code typed into the cover. The current code is required first, so someone holding an
 * unlocked phone can't quietly change it; [MAX_WRONG] wrong tries lock the app.
 */
@Composable
fun ChangeCodeScreen(secretCode: SecretCode, onChanged: () -> Unit, onTooManyTries: () -> Unit, onBack: () -> Unit) {
    // Plain remember, never saveable: codes must not reach saved instance state.
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var wrong by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }

    val problem = when {
        next.isNotEmpty() && !SecretCode.isValid(next) -> "Use ${SecretCode.MIN_LENGTH}–${SecretCode.MAX_LENGTH} digits."
        next.isNotEmpty() && next == current -> "That's the code you already have."
        confirm.isNotEmpty() && confirm != next -> "The new codes don't match."
        else -> null
    }

    SecurePage("Change secret code", "What you type on the calculator, then =. Avoid birthdays and anniversaries.", onBack = onBack) {
        Field(Modifier.shake(wrong), error = message != null) {
            PrivateTextField(value = current, onValueChange = { current = it }, hint = "Current code", numericSecret = true, modifier = Modifier.fillMaxWidth())
        }
        Field(error = problem != null && next.isNotEmpty()) {
            PrivateTextField(value = next, onValueChange = { next = it }, hint = "New code", numericSecret = true, modifier = Modifier.fillMaxWidth())
        }
        Field(error = confirm.isNotEmpty() && confirm != next) {
            PrivateTextField(value = confirm, onValueChange = { confirm = it }, hint = "Repeat new code", numericSecret = true, modifier = Modifier.fillMaxWidth())
        }
        FormMessage(problem ?: message)
        PrimaryButton("Change code", Modifier.fillMaxWidth(), enabled = problem == null && current.isNotEmpty() && SecretCode.isValid(next) && confirm == next) {
            if (secretCode.matches(current)) {
                secretCode.set(next)
                onChanged()
            } else {
                wrong++
                current = ""
                if (wrong >= MAX_WRONG) onTooManyTries() else message = "Current code is wrong (${MAX_WRONG - wrong} tries left)."
            }
        }
    }
}
