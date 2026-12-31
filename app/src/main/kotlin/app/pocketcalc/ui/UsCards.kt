package app.pocketcalc.ui

import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.chat.PhotoRef
import app.pocketcalc.together.Insights
import app.pocketcalc.together.SharedItem
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.Looks
import app.pocketcalc.ui.theme.LoveGradient
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.SectionLabel
import app.pocketcalc.ui.theme.press
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** Today's two choices. Your pick stays hidden from your partner's screen until they pick too; then: did you match? */
@Composable
internal fun ThisOrThatCard(options: Pair<String, String>, mine: Int?, theirs: Int?, canShare: Boolean, onPick: (Int) -> Unit) {
    GlassCard(Modifier.fillMaxWidth()) {
        SectionLabel("This or that", above = 0.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Choice(options.first, picked = mine == 0, partner = mine != null && theirs == 0, enabled = canShare && mine == null, Modifier.weight(1f)) { onPick(0) }
            Text("or", color = Palette.TextFaint, fontWeight = FontWeight.Bold)
            Choice(options.second, picked = mine == 1, partner = mine != null && theirs == 1, enabled = canShare && mine == null, Modifier.weight(1f)) { onPick(1) }
        }
        Text(
            when {
                mine == null && theirs != null -> "Your partner picked. Your turn!"
                mine == null -> "Pick one: you'll see your partner's once you both have."
                theirs == null -> "Waiting for your partner to pick…"
                mine == theirs -> "You matched! 💞"
                else -> "Opposites attract 😄"
            },
            color = if (mine != null && mine == theirs) Palette.RoseText else Palette.TextDim,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun Choice(text: String, picked: Boolean, partner: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val lift by animateFloatAsState(if (picked) 1.04f else 1f, tween(220, easing = EaseInOut), label = "choice")
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .graphicsLayer {
                scaleX = lift
                scaleY = lift
            }
            .height(72.dp)
            .press(enabled = enabled, onClick = onClick)
            .clip(RoundedCornerShape(20.dp))
            .background(if (picked) LoveGradient else SolidColor(Palette.PlumHigh))
            .border(2.dp, if (partner) Palette.Mint else Palette.Stroke, RoundedCornerShape(20.dp))
            .padding(8.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, color = if (picked && Looks.now.id != 0) Palette.Ink else Palette.Text, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, textAlign = TextAlign.Center)
            // Under the option, never over it: which one your partner chose.
            if (partner) {
                Text(
                    "partner's pick",
                    color = if (Palette.light) Palette.TealInk else Palette.Night,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(8.dp)).background(Palette.Mint).padding(horizontal = 8.dp, vertical = 1.dp),
                )
            }
        }
    }
}

/** Every photo you've sent each other, newest first, three to a row. */
@Composable
internal fun PhotosCard(photos: List<PhotoRef>, onOpen: (String) -> Unit) {
    var all by remember { mutableStateOf(false) }
    GlassCard(Modifier.fillMaxWidth().animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Our photos", Modifier.weight(1f), above = 0.dp)
            if (photos.isNotEmpty()) Text("${photos.size}", color = Palette.TextFaint, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        if (photos.isEmpty()) {
            Text("Photos you send each other in the chat gather here: your private album.", color = Palette.TextDim, fontSize = 14.sp)
        } else {
            val shown = if (all) photos else photos.take(9)
            for (row in shown.chunked(3)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (photo in row) {
                        Box(Modifier.weight(1f).aspectRatio(1f).press { onOpen(photo.uid) }.clip(RoundedCornerShape(12.dp)).background(Palette.PlumHigh)) {
                            rememberPhoto(photo.uid, 360)?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (photos.size > 9) SecondaryButton(if (all) "Show fewer" else "See all ${photos.size}", Modifier.fillMaxWidth()) { all = !all }
        }
    }
}

/** Things to do together. Either of you can add, tick off or remove. */
@Composable
internal fun BucketCard(
    items: List<SharedItem>,
    done: Set<String>,
    sending: Set<String>,
    canShare: Boolean,
    partner: String,
    onAdd: (String) -> Unit,
    onToggle: (SharedItem, Boolean) -> Unit,
    onRemove: (SharedItem) -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    GlassCard(Modifier.fillMaxWidth().animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Our bucket list", Modifier.weight(1f), above = 0.dp)
            if (items.isNotEmpty()) Text("${items.count { it.id in done }}/${items.size} done", color = Palette.TextFaint, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        if (items.isEmpty()) Text("Trips, food to try, little adventures: dream them up together.", color = Palette.TextDim, fontSize = 14.sp)
        for (item in items.sortedBy { it.id in done }) {
            val ticked = item.id in done
            val check by animateFloatAsState(if (ticked) 1f else 0f, tween(300), label = "tick")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(28.dp)
                        .press(enabled = canShare) { onToggle(item, !ticked) }
                        .clip(CircleShape)
                        .background(Palette.Mint.copy(alpha = check))
                        .border(2.dp, if (ticked) Palette.Mint else Palette.TextFaint, CircleShape),
                ) { if (ticked) Icon(AppIcons.Check, "Done", tint = if (Palette.light) Palette.TealInk else Palette.Night, modifier = Modifier.size(18.dp)) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        item.data.optString("text"),
                        color = if (ticked) Palette.TextFaint else Palette.Text,
                        fontSize = 16.sp,
                        textDecoration = if (ticked) TextDecoration.LineThrough else null,
                    )
                    // Until their phone has it, their list doesn't show this change yet: say so, instead of looking out of step.
                    if (item.id in sending) Text("Sending to $partner…", color = Palette.TextFaint, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(44.dp).press(enabled = canShare) { onRemove(item) }.clip(CircleShape)) {
                    Icon(AppIcons.Close, "Remove", tint = Palette.TextFaint, modifier = Modifier.size(18.dp))
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(Modifier.weight(1f)) {
                PrivateTextField(value = draft, onValueChange = { draft = it.take(120) }, hint = "Add something to do together", enabled = canShare, modifier = Modifier.fillMaxWidth())
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .press(enabled = canShare && draft.isNotBlank()) {
                        onAdd(draft.trim())
                        draft = ""
                    }
                    .clip(CircleShape)
                    .background(if (canShare && draft.isNotBlank()) LoveGradient else SolidColor(Palette.GlassHigh)),
            ) { Icon(AppIcons.Plus, "Add", tint = if (canShare && draft.isNotBlank()) Palette.OnRose else Palette.Bright, modifier = Modifier.size(24.dp)) }
        }
    }
}

/**
 * Mood insights: a week of how your messages have felt, yours and your partner's, as two gentle
 * lines. Shown only while both of you have it switched on.
 */
@Composable
internal fun InsightsCard(
    mineOn: Boolean,
    theirsOn: Boolean,
    canShare: Boolean,
    days: List<LocalDate>,
    mine: Map<LocalDate, Insights.Day>,
    theirs: Map<LocalDate, Insights.Day>,
    onSwitch: (Boolean) -> Unit,
) {
    GlassCard(Modifier.fillMaxWidth().animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Mood insights", Modifier.weight(1f), above = 0.dp)
            if (mineOn) Text("Turn off", color = Palette.TextFaint, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(8.dp)).press { onSwitch(false) }.padding(8.dp))
        }
        when {
            !mineOn -> {
                Text(
                    "See how you've both been feeling this week, from the words you each send. Your phone reads only your own messages, " +
                        "right here; only a one-line daily summary is shared, and only while you both have this on. No scores, no judging.",
                    color = Palette.TextDim,
                    fontSize = 14.sp,
                )
                if (theirsOn) Text("Your partner has it on.", color = Palette.TextDim, fontSize = 14.sp)
                PrimaryButton("Turn on", Modifier.fillMaxWidth(), enabled = canShare) { onSwitch(true) }
            }
            !theirsOn -> Text("You're in. Waiting for your partner to turn it on too. Until then, nothing is shared.", color = Palette.TextDim, fontSize = 14.sp)
            else -> {
                Chart(days, mine, theirs)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Legend("You", Palette.Rose, mostly(mine.values))
                    Legend("Partner", Palette.Violet, mostly(theirs.values))
                }
                Text("A weather report, not a judge: words don't always say how someone feels. Ask each other.", color = Palette.TextFaint, fontSize = 12.sp)
            }
        }
    }
}

private fun mostly(days: Collection<Insights.Day>): Insights.Feeling? =
    days.mapNotNull { it.top }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key

@Composable
private fun Legend(who: String, color: Color, feeling: Insights.Feeling?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Text(
            "  $who: ${feeling?.let { "${it.emoji} mostly ${it.label}" } ?: "not enough yet"}",
            color = Palette.Text,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** Two smooth lines over seven days, bright at the top, heavy at the bottom, with the days underneath. */
@Composable
private fun Chart(days: List<LocalDate>, mine: Map<LocalDate, Insights.Day>, theirs: Map<LocalDate, Insights.Day>) {
    Column {
        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
            // Each day sits in the middle of its column, over its label.
            val step = size.width / days.size.coerceAtLeast(1)
            fun y(valence: Int) = size.height * (0.5f - valence / 200f * 0.9f)
            drawLine(Palette.Stroke, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx())
            for ((series, color) in listOf(theirs to Palette.Violet, mine to Palette.Rose)) {
                val points = days.mapIndexedNotNull { i, day -> series[day]?.let { Offset((i + 0.5f) * step, y(it.valence)) } }
                if (points.size >= 2) {
                    val path = Path().apply {
                        moveTo(points[0].x, points[0].y)
                        for (i in 1 until points.size) {
                            val a = points[i - 1]
                            val b = points[i]
                            val mid = (a.x + b.x) / 2
                            cubicTo(mid, a.y, mid, b.y, b.x, b.y)
                        }
                    }
                    drawPath(path, Brush.horizontalGradient(listOf(color.copy(alpha = 0.6f), color)), style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
                }
                for (p in points) {
                    drawCircle(Palette.Night, 5.dp.toPx(), p)
                    drawCircle(color, 3.5.dp.toPx(), p)
                }
            }
        }
        Row {
            for (day in days) {
                Text(
                    day.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.getDefault()),
                    color = Palette.TextFaint,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
