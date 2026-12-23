package app.pocketcalc.ui

import androidx.activity.compose.BackHandler
import app.pocketcalc.together.ThisOrThat
import app.pocketcalc.together.Insights
import app.pocketcalc.chat.PhotoRef
import app.pocketcalc.ui.theme.Field
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.aspectRatio
import app.pocketcalc.ui.theme.press
import app.pocketcalc.ui.theme.SectionLabel
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.LoveGradient
import app.pocketcalc.ui.theme.GlowBackground
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.together.togetherFor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.scale
import androidx.compose.material3.Icon
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.RepeatMode
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.chat.Messenger
import app.pocketcalc.data.Session
import app.pocketcalc.together.DailyQuestion
import app.pocketcalc.together.Kinds
import app.pocketcalc.together.MOODS
import app.pocketcalc.together.SharedItem
import app.pocketcalc.together.countdown
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val Panel = Color(0xFF1C1726)

/**
 * "Us": a question a day (answers hidden until you've both answered), how you're each feeling this
 * week, and the dates that matter to you two. Everything here is shared end-to-end encrypted.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val today = remember { LocalDate.now() }
    var messenger by remember { mutableStateOf<Messenger?>(null) }
    var answers by remember { mutableStateOf(emptyList<SharedItem>()) }
    var moods by remember { mutableStateOf(emptyList<SharedItem>()) }
    var dates by remember { mutableStateOf(emptyList<SharedItem>()) }
    var canShare by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var since by remember { mutableStateOf<LocalDate?>(null) }
    var pickingSince by remember { mutableStateOf(false) }
    var picks by remember { mutableStateOf(emptyList<SharedItem>()) }
    var photos by remember { mutableStateOf(emptyList<PhotoRef>()) }
    var viewing by remember { mutableStateOf<String?>(null) }
    var bucket by remember { mutableStateOf(emptyList<SharedItem>()) }
    var letters by remember { mutableStateOf(emptyList<SharedItem>()) }
    var lettersOpened by remember { mutableStateOf(emptySet<String>()) }
    // A date picker shared by everything here that needs one; the callback gets the day picked.
    var pickingFor by remember { mutableStateOf<((LocalDate) -> Unit)?>(null) }
    var bucketDone by remember { mutableStateOf(emptySet<String>()) }
    var insightsMine by remember { mutableStateOf(false) }
    var insightsTheirs by remember { mutableStateOf(false) }
    var myInsights by remember { mutableStateOf(emptyMap<LocalDate, Insights.Day>()) }
    var theirInsights by remember { mutableStateOf(emptyMap<LocalDate, Insights.Day>()) }
    val week = remember(today) { (6 downTo 0).map { today.minusDays(it.toLong()) } }

    LaunchedEffect(Unit) {
        val chat = withContext(Dispatchers.IO) { Session.messenger(context) }
        messenger = chat
        chat.shared.collect {
            withContext(Dispatchers.IO) {
                answers = chat.sharedItems(Kinds.ANSWER)
                moods = chat.sharedItems(Kinds.MOOD)
                val removed = chat.sharedItems(Kinds.DATE_REMOVED).map { it.data.optString("of") }.toSet()
                dates = chat.sharedItems(Kinds.DATE).filter { it.id !in removed }
                since = chat.sharedItems(Kinds.SINCE).lastOrNull()?.data?.optString("date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                canShare = chat.status().canSend
                picks = chat.sharedItems(Kinds.THIS_OR_THAT)
                letters = chat.sharedItems(Kinds.LETTER)
                lettersOpened = chat.sharedItems(Kinds.LETTER_OPENED).map { it.data.optString("of") }.toSet()
                photos = chat.photos()
                val gone = chat.sharedItems(Kinds.BUCKET_GONE).map { it.data.optString("of") }.toSet()
                bucket = chat.sharedItems(Kinds.BUCKET).filter { it.id !in gone }
                // The newest tick or un-tick of each item wins.
                bucketDone = chat.sharedItems(Kinds.BUCKET_DONE).groupBy { it.data.optString("of") }
                    .filterValues { it.last().data.optBoolean("done") }.keys
                val switches = chat.sharedItems(Kinds.INSIGHTS_ON)
                insightsMine = switches.lastOrNull { it.byMe }?.data?.optBoolean("on") == true
                insightsTheirs = switches.lastOrNull { !it.byMe }?.data?.optBoolean("on") == true
                if (insightsMine) {
                    val zone = java.time.ZoneId.systemDefault()
                    myInsights = week.mapNotNull { day ->
                        val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
                        val to = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                        Insights.summarize(chat.myTexts(from, to))?.let { day to it }
                    }.toMap()
                }
                theirInsights = chat.sharedItems(Kinds.INSIGHT).filter { !it.byMe }
                    .mapNotNull { item ->
                        val day = runCatching { LocalDate.parse(item.data.optString("day")) }.getOrNull() ?: return@mapNotNull null
                        day to Insights.Day(item.data.optInt("v").coerceIn(-100, 100), Insights.Feeling.of(item.data.optString("top")), item.data.optInt("n"))
                    }.toMap()
                // While you both have insights on, share today's and yesterday's summaries when they've changed.
                if (insightsMine && insightsTheirs && canShare) {
                    val sent = chat.sharedItems(Kinds.INSIGHT).filter { it.byMe }.associateBy { it.data.optString("day") }
                    for (day in listOf(today.minusDays(1), today)) {
                        val summary = myInsights[day] ?: continue
                        val last = sent[day.toString()]?.data
                        if (last == null || last.optInt("v") != summary.valence || last.optString("top") != (summary.top?.id ?: "") || last.optInt("n") != summary.messages) {
                            runCatching {
                                chat.share(
                                    Kinds.INSIGHT,
                                    JSONObject().put("day", day.toString()).put("v", summary.valence).put("top", summary.top?.id ?: "").put("n", summary.messages),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    fun share(kind: String, data: JSONObject) {
        val chat = messenger ?: return
        scope.launch { withContext(Dispatchers.IO) { runCatching { chat.share(kind, data) } } }
    }

    val (questionIndex, question) = remember(today) { DailyQuestion.forDay(today) }
    val todayKey = today.toString()
    val mine = answers.lastOrNull { it.byMe && it.data.optString("day") == todayKey }
    val theirs = answers.lastOrNull { !it.byMe && it.data.optString("day") == todayKey }

    GlowBackground(calm = true) {
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text("Us", color = Palette.Text, fontSize = 32.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(top = 8.dp))
            if (!canShare) Text("Pair with your partner to share these.", color = Palette.TextDim)

            TogetherCard(since, canShare) { pickingSince = true }

            val (totIndex, totOptions) = remember(today) { ThisOrThat.forDay(today) }
            val myPick = picks.lastOrNull { it.byMe && it.data.optString("day") == todayKey }?.data?.optInt("pick")
            val theirPick = picks.lastOrNull { !it.byMe && it.data.optString("day") == todayKey }?.data?.optInt("pick")

            Card("Today's question") {
                Text(question, color = Color.White, fontSize = 18.sp)
                when {
                    mine == null -> {
                        if (theirs != null) Text("Your partner answered! Answer to see theirs.", color = Accent, fontSize = 14.sp)
                        Field {
                            PrivateTextField(value = draft, onValueChange = { draft = it.take(500) }, hint = "Your answer", singleLine = false, modifier = Modifier.fillMaxWidth())
                        }
                        PrimaryButton("Share my answer", Modifier.fillMaxWidth(), enabled = canShare && draft.isNotBlank()) {
                            share(Kinds.ANSWER, JSONObject().put("day", todayKey).put("q", questionIndex).put("text", draft.trim()))
                            draft = ""
                        }
                    }
                    theirs == null -> {
                        Answer("You", mine.data.optString("text"))
                        Text("Waiting for your partner's answer 💭", color = Color.Gray, fontSize = 14.sp)
                    }
                    else -> {
                        Answer("You", mine.data.optString("text"))
                        Answer("Your partner", theirs.data.optString("text"))
                    }
                }
            }

            Card("How are you feeling?") {
                val myToday = moods.lastOrNull { it.byMe && it.data.optString("day") == todayKey }?.data?.optString("mood")
                Row(modifier = Modifier.fillMaxWidth()) {
                    for (mood in MOODS) {
                        val chosen = mood == myToday
                        val pop by animateFloatAsState(
                            if (chosen) 1.25f else 1f,
                            spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
                            label = "mood",
                        )
                        // Every face gets an equal share of the row, so all of them fit on any screen.
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.weight(1f).aspectRatio(1f)) {
                            Text(
                                mood,
                                fontSize = 24.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .graphicsLayer {
                                        scaleX = pop
                                        scaleY = pop
                                    }
                                    .clip(CircleShape)
                                    .background(if (chosen) Palette.PlumHigh else Color.Transparent)
                                    .border(2.dp, if (chosen) Palette.Rose else Color.Transparent, CircleShape)
                                    .press(enabled = canShare, scale = 0.85f) { share(Kinds.MOOD, JSONObject().put("day", todayKey).put("mood", mood)) }
                                    .padding(5.dp),
                            )
                        }
                    }
                }
                moods.lastOrNull { !it.byMe }?.let { latest ->
                    Text("Your partner: ${latest.data.optString("mood")} · ${ago(latest.at)}", color = Palette.Text, fontSize = 15.sp)
                }
                // This week, one face per day for each of you.
                val days = (6 downTo 0).map { today.minusDays(it.toLong()) }
                for ((label, byMe) in listOf("You" to true, "Partner" to false)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, color = Color.Gray, fontSize = 13.sp, modifier = Modifier.width(64.dp))
                        for (day in days) {
                            val mood = moods.lastOrNull { it.byMe == byMe && it.data.optString("day") == day.toString() }?.data?.optString("mood")
                            Text(mood ?: "·", color = Color.Gray, fontSize = 20.sp, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            ThisOrThatCard(totOptions, myPick, theirPick, canShare) { pick ->
                share(Kinds.THIS_OR_THAT, JSONObject().put("day", todayKey).put("q", totIndex).put("pick", pick))
            }

            PhotosCard(photos) { viewing = it }

            BucketCard(
                bucket, bucketDone, canShare,
                onAdd = { share(Kinds.BUCKET, JSONObject().put("text", it)) },
                onToggle = { item, done -> share(Kinds.BUCKET_DONE, JSONObject().put("of", item.id).put("done", done)) },
                onRemove = { share(Kinds.BUCKET_GONE, JSONObject().put("of", it.id)) },
            )

            LettersCard(
                letters, lettersOpened, canShare, today,
                onPickDate = { callback -> pickingFor = callback },
                onSeal = { text, opens -> share(Kinds.LETTER, JSONObject().put("text", text).put("opens", opens.toString())) },
                onOpen = { share(Kinds.LETTER_OPENED, JSONObject().put("of", it.id)) },
            )

            InsightsCard(insightsMine, insightsTheirs, canShare, week, myInsights, theirInsights) { on ->
                share(Kinds.INSIGHTS_ON, JSONObject().put("on", on))
            }

            Card("Our dates") {
                if (dates.isEmpty()) Text("Anniversaries, birthdays, trips… add the days that matter to you two.", color = Color.Gray, fontSize = 14.sp)
                for (item in dates.sortedBy { nextOf(it, today) }) {
                    val date = runCatching { LocalDate.parse(item.data.optString("date")) }.getOrNull() ?: continue
                    val yearly = item.data.optBoolean("yearly")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.data.optString("title"), color = Color.White, fontSize = 16.sp)
                            Text(
                                "${date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}${if (yearly) " · every year" else ""}",
                                color = Color.Gray, fontSize = 13.sp,
                            )
                        }
                        Text(countdown(date, yearly, today), color = Accent, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "✕",
                            color = Color.Gray,
                            modifier = Modifier.clip(CircleShape).clickable(enabled = canShare) {
                                share(Kinds.DATE_REMOVED, JSONObject().put("of", item.id))
                            }.padding(10.dp),
                        )
                    }
                }
                if (adding) {
                    AddDate(
                        onAdd = { title, date, yearly ->
                            share(Kinds.DATE, JSONObject().put("title", title).put("date", date.toString()).put("yearly", yearly))
                            adding = false
                        },
                        onCancel = { adding = false },
                    )
                } else {
                    SecondaryButton("+ Add a date", Modifier.fillMaxWidth(), enabled = canShare, color = Palette.Rose) { adding = true }
                }
            }
        }
    }
    viewing?.let { uid -> PhotoViewer(uid, onClose = { viewing = null }) }
    pickingFor?.let { callback ->
        PickDate(
            onPicked = { date ->
                pickingFor = null
                callback(date)
            },
            onCancel = { pickingFor = null },
        )
    }
    if (pickingSince) {
        PickDate(
            onPicked = { date ->
                pickingSince = false
                share(Kinds.SINCE, JSONObject().put("date", date.toString()))
            },
            onCancel = { pickingSince = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddDate(onAdd: (String, LocalDate, Boolean) -> Unit, onCancel: () -> Unit) {
    var title by remember { mutableStateOf("") }
    var date by remember { mutableStateOf<LocalDate?>(null) }
    var yearly by remember { mutableStateOf(true) }
    var picking by remember { mutableStateOf(false) }
    Field {
        PrivateTextField(value = title, onValueChange = { title = it.take(60) }, hint = "What is it? (e.g. Our anniversary)", modifier = Modifier.fillMaxWidth())
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { picking = true }) {
            Text(date?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) ?: "Pick the date", color = Accent)
        }
        Checkbox(checked = yearly, onCheckedChange = { yearly = it })
        Text("Every year", color = Color.White)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onAdd(title.trim(), date!!, yearly) }, enabled = title.isNotBlank() && date != null) { Text("Add") }
        TextButton(onClick = onCancel) { Text("Cancel", color = Color.Gray) }
    }
    if (picking) {
        val state = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    picking = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
            colors = pickerColors(),
        ) { DatePicker(state = state, colors = pickerColors()) }
    }
}

@Composable
private fun Card(title: String, content: @Composable ColumnScope.() -> Unit) {
    GlassCard(Modifier.fillMaxWidth()) {
        SectionLabel(title)
        content()
    }
}

/** How long you've been together, counting up; or an invitation to set the day it began. */
@Composable
private fun TogetherCard(since: LocalDate?, canShare: Boolean, onSet: () -> Unit) {
    val beat by app.pocketcalc.ui.theme.rememberHeartbeat()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(LoveGradient)
            .press(enabled = canShare, scale = 0.97f, onClick = onSet)
            .padding(20.dp),
    ) {
        Column(Modifier.weight(1f)) {
            if (since == null) {
                Text("When did your story begin?", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                Text("Set the day, and we'll count every one since.", color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp)
            } else {
                val (words, days) = togetherFor(since, LocalDate.now())
                Text("Together for", color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(words, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                Text("$days days · since ${since.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}", color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
            }
        }
        Icon(
            AppIcons.Heart, null, tint = Color.White,
            modifier = Modifier.size(44.dp).graphicsLayer {
                scaleX = beat
                scaleY = beat
            },
        )
    }
}

/** A date picker in a dialog. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickDate(onPicked: (LocalDate) -> Unit, onCancel: () -> Unit) {
    val state = rememberDatePickerState()
    DatePickerDialog(
        onDismissRequest = onCancel,
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onPicked(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) } ?: onCancel()
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
        colors = pickerColors(),
    ) { DatePicker(state = state, colors = pickerColors()) }
}

/** Date pickers in the app's plum and rose rather than Material's grey. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun pickerColors() = androidx.compose.material3.DatePickerDefaults.colors(
    containerColor = Palette.PlumHigh,
    titleContentColor = Palette.TextDim,
    headlineContentColor = Palette.Text,
    weekdayContentColor = Palette.TextDim,
    navigationContentColor = Palette.Text,
    dayContentColor = Palette.Text,
    selectedDayContainerColor = Palette.Rose,
    selectedDayContentColor = Color.White,
    todayContentColor = Palette.Rose,
    todayDateBorderColor = Palette.Rose,
    yearContentColor = Palette.Text,
    selectedYearContainerColor = Palette.Rose,
    selectedYearContentColor = Color.White,
)

@Composable
private fun Answer(who: String, text: String) {
    Column {
        Text(who, color = Accent, fontSize = 13.sp)
        Text(text, color = Color.White, fontSize = 16.sp)
    }
}

/** Sorts upcoming dates first. */
private fun nextOf(item: SharedItem, today: LocalDate): Long {
    val date = runCatching { LocalDate.parse(item.data.optString("date")) }.getOrNull() ?: return Long.MAX_VALUE
    var next = date
    if (item.data.optBoolean("yearly")) {
        next = date.withYear(today.year)
        if (next.isBefore(today)) next = next.plusYears(1)
    }
    val days = java.time.temporal.ChronoUnit.DAYS.between(today, next)
    return if (days >= 0) days else 100_000 - days
}

private fun ago(at: Long): String {
    val minutes = ((System.currentTimeMillis() - at) / 60_000).coerceAtLeast(0)
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 24 * 60 -> "${minutes / 60} h ago"
        else -> "${minutes / (24 * 60)} d ago"
    }
}
