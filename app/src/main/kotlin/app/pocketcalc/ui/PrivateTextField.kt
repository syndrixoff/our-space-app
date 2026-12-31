package app.pocketcalc.ui

import android.graphics.Color
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import app.pocketcalc.ui.theme.Looks
import app.pocketcalc.ui.theme.Palette
import android.content.Context
import android.view.autofill.AutofillValue

/**
 * A text field that asks the keyboard not to learn from what is typed (Gboard's incognito mode),
 * so private words never resurface as suggestions in other apps.
 *
 * Compose's own TextField has no way to set IME_FLAG_NO_PERSONALIZED_LEARNING, hence the EditText.
 */
@Composable
fun PrivateTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "",
    numericSecret: Boolean = false,
    textSecret: Boolean = false,
    singleLine: Boolean = true,
    textSizeSp: Float = 18f,
    enabled: Boolean = true,
    // Null for the look's own: what's typed must show on light paper too.
    textColor: Int? = null,
    hintColor: Int? = null,
    /** Enter does this, on the keyboard or a real one, and the text wraps as it grows. For good: fixed when the field is made. */
    onEnter: (() -> Unit)? = null,
) {
    val latestOnEnter by rememberUpdatedState(onEnter)
    val ink = textColor ?: Palette.Text.toArgb()
    val hintInk = hintColor ?: Palette.TextFaint.toArgb()
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    AndroidView(
        modifier = modifier,
        factory = { context ->
            UnfillableEditText(context).apply {
                imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                // No password manager may offer to save the passphrase, or read what's typed.
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                // Never persist typed text (codes included) into saved instance state.
                isSaveEnabled = false
                // Before inputType: set after it, it would undo the dots that hide a code or passphrase.
                isSingleLine = singleLine
                inputType = when {
                    numericSecret -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                    textSecret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    singleLine -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                }
                if (onEnter != null) {
                    // One line to the keyboard, so its Enter key is Send; several to the eye.
                    setHorizontallyScrolling(false)
                    maxLines = MAX_LINES
                    imeOptions = imeOptions or EditorInfo.IME_ACTION_SEND
                    setOnEditorActionListener { _, action, event ->
                        val enter = event?.keyCode == android.view.KeyEvent.KEYCODE_ENTER
                        if (action != EditorInfo.IME_ACTION_SEND && !enter) return@setOnEditorActionListener false
                        // A real key reports going down and coming up: once is enough.
                        if (event == null || event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) latestOnEnter?.invoke()
                        true
                    }
                } else if (!singleLine) maxLines = MAX_LINES
                setHint(hint)
                textSize = textSizeSp
                runCatching { typeface = androidx.core.content.res.ResourcesCompat.getFont(context, app.pocketcalc.R.font.nunito) }
                background = null
                setText(value)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: Editable?) = latestOnValueChange(s?.toString().orEmpty())
                })
            }
        },
        update = { field ->
            if (field.text.toString() != value) field.setText(value)
            field.hint = hint
            field.isEnabled = enabled
            // Here rather than once at the start, so a new look repaints a field that's already open.
            field.setTextColor(ink)
            field.setHintTextColor(hintInk)
        },
    )
}

private const val MAX_LINES = 5

/** The covers' own colours, whatever the look. */
internal const val PLAIN_TEXT = Color.WHITE
internal const val PLAIN_HINT = 0xFF9A8FA8.toInt()

/**
 * A field no password manager is ever asked about. "Not important for autofill" is only advice (Android 14 and later may
 * ask about such a field all the same); a field of no autofill type at all has nothing to ask about, or to save.
 */
private class UnfillableEditText(context: Context) : EditText(context) {
    override fun getAutofillType(): Int = View.AUTOFILL_TYPE_NONE
    override fun getAutofillValue(): AutofillValue? = null
}
