package app.pocketcalc.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.text.TextStyle
import app.pocketcalc.ui.theme.FlowText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.pocketcalc.together.SharedItem
import app.pocketcalc.together.countdown
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.LoveGradient
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.SectionLabel
import app.pocketcalc.ui.theme.press
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Longest letter: well inside one shared item, even in Tamil script. */
internal const val LETTER_MAX = 1_500

/**
 * "Open when" letters: write something now that your partner can only open on a day you choose,
 * an anniversary, a birthday, a hard exam day. Sealed letters show only their date until then.
 */
@Composable
internal fun LettersCard(
    letters: List<SharedItem>,
    opened: Set<String>,
    canShare: Boolean,
    today: LocalDate,
    onPickDate: ((LocalDate) -> Unit) -> Unit,
    onSeal: (text: String, opens: LocalDate) -> Unit,
    onOpen: (SharedItem) -> Unit,
) {
    var writing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var opens by remember { mutableStateOf<LocalDate?>(null) }
    var reading by remember { mutableStateOf<SharedItem?>(null) }
    GlassCard(Modifier.fillMaxWidth().animateContentSize()) {
        SectionLabel("Letters", above = 0.dp)
        val forMe = letters.filter { !it.byMe }
        val fromMe = letters.filter { it.byMe }
        if (letters.isEmpty() && !writing) {
            Text("Write a letter your partner can only open on a day you choose.", color = Palette.TextDim, fontSize = 14.sp)
        }
        for (letter in forMe.sortedBy { it.data.optString("opens") }) {
            val day = runCatching { LocalDate.parse(letter.data.optString("opens")) }.getOrNull() ?: continue
            val ready = !day.isAfter(today)
            Envelope(
                title = if (ready) "A letter for you" else "Sealed until ${day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}",
                detail = if (ready) (if (letter.id in opened) "Read again" else "Tap to open") else countdown(day, false, today),
                sealed = !ready,
                fresh = ready && letter.id !in opened,
            ) {
                if (ready) {
                    reading = letter
                    if (letter.id !in opened) onOpen(letter)
                }
            }
        }
        for (letter in fromMe.sortedBy { it.data.optString("opens") }) {
            val day = runCatching { LocalDate.parse(letter.data.optString("opens")) }.getOrNull() ?: continue
            Envelope(
                title = "Your letter · opens ${day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}",
                detail = if (letter.id in opened) "Opened ✓" else if (day.isAfter(today)) countdown(day, false, today) else "Ready for your partner",
                sealed = false,
                fresh = false,
            ) { reading = letter }
        }
        if (writing) {
            Field {
                PrivateTextField(
                    value = draft,
                    onValueChange = { draft = it.take(LETTER_MAX) },
                    hint = "Dear you…",
                    singleLine = false,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SecondaryButton(
                    opens?.let { "Opens ${it.format(DateTimeFormatter.ofPattern("d MMM"))}" } ?: "Pick a day",
                    Modifier.weight(1f),
                ) { onPickDate { picked -> opens = picked } }
                PrimaryButton("Seal it", Modifier.weight(1f), enabled = canShare && draft.isNotBlank() && opens != null) {
                    onSeal(draft.trim(), opens!!)
                    draft = ""
                    opens = null
                    writing = false
                }
            }
            SecondaryButton("Cancel", Modifier.fillMaxWidth(), color = Palette.TextDim) { writing = false }
        } else {
            SecondaryButton("✉️  Write", Modifier.fillMaxWidth(), enabled = canShare, color = Palette.RoseText) { writing = true }
        }
    }
    reading?.let { LetterDialog(it) { reading = null } }
}

@Composable
private fun Envelope(title: String, detail: String, sealed: Boolean, fresh: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .press(enabled = !sealed, onClick = onClick)
            .clip(RoundedCornerShape(18.dp))
            .background(if (fresh) Palette.Rose.copy(alpha = 0.14f) else Palette.PlumHigh)
            .border(1.dp, if (fresh) Palette.Rose.copy(alpha = 0.6f) else Palette.Stroke, RoundedCornerShape(18.dp))
            .padding(16.dp),
    ) {
        Text(if (sealed) "🔒" else if (fresh) "💌" else "✉️", fontSize = 26.sp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Palette.Text, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(detail, color = if (fresh) Palette.RoseText else Palette.TextDim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** The letter itself, unfolding onto a soft card. A dialog window inherits the no-screenshot flag. */
@Composable
private fun LetterDialog(letter: SharedItem, onClose: () -> Unit) {
    val unfold = remember { Animatable(0.85f) }
    LaunchedEffect(Unit) { unfold.animateTo(1f, tween(320, easing = EaseOut)) }
    Dialog(onDismissRequest = onClose) {
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .graphicsLayer {
                    scaleX = unfold.value
                    scaleY = unfold.value
                    alpha = ((unfold.value - 0.85f) / 0.15f).coerceIn(0f, 1f)
                }
                .clip(RoundedCornerShape(28.dp))
                .background(Color(0xFFFFF6F0))
                .padding(24.dp),
        ) {
            Box(Modifier.size(width = 48.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(LoveGradient))
            Text(
                if (letter.byMe) "Your letter" else "From your partner",
                color = Color(0xFFB0476B),
                fontWeight = FontWeight.ExtraBold,
                fontSize = 14.sp,
            )
            Text("Move the heart, and the words make room.", color = Color(0xFF7A5566), fontSize = 13.sp)
            Box(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                FlowText(
                    letter.data.optString("text"),
                    TextStyle(color = Color(0xFF3A2433), fontSize = 18.sp, lineHeight = 27.sp),
                    size = 56.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) { Logo(Modifier.fillMaxSize()) }
            }
            PrimaryButton("Close", Modifier.fillMaxWidth(), onClick = onClose)
        }
    }
}
