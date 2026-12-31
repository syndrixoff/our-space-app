package app.pocketcalc.ui

import app.pocketcalc.ui.theme.fadingScroll
import app.pocketcalc.together.Coming
import app.pocketcalc.together.LookBack
import app.pocketcalc.together.MochiRituals
import app.pocketcalc.together.coming
import app.pocketcalc.ui.theme.Info
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.PlaceholderUs
import app.pocketcalc.ui.theme.PageColumn
import androidx.compose.animation.core.EaseOut
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.pocketcalc.chat.Messenger
import app.pocketcalc.chat.PhotoRef
import app.pocketcalc.data.Session
import app.pocketcalc.pet.Anim
import app.pocketcalc.pet.BunnyFace
import app.pocketcalc.pet.BunnyMotion
import app.pocketcalc.pet.PetLogic
import app.pocketcalc.pet.Species
import app.pocketcalc.together.DailyQuestion
import app.pocketcalc.together.DayMood
import app.pocketcalc.together.Insights
import app.pocketcalc.together.Kinds
import app.pocketcalc.together.SharedItem
import app.pocketcalc.together.ThisOrThat
import app.pocketcalc.together.countdown
import app.pocketcalc.together.togetherFor
import app.pocketcalc.ui.theme.DoodleWallpaper
import app.pocketcalc.ui.theme.Field
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.HEART
import app.pocketcalc.ui.theme.Hand
import app.pocketcalc.ui.theme.HeartLayer
import app.pocketcalc.ui.theme.InkCream
import app.pocketcalc.ui.theme.InkIcon
import app.pocketcalc.ui.theme.InkIcons
import app.pocketcalc.ui.theme.InkLine
import app.pocketcalc.ui.theme.Looks
import app.pocketcalc.ui.theme.Key
import app.pocketcalc.ui.theme.LocalCalm
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.Spot
import app.pocketcalc.ui.theme.Wobble
import app.pocketcalc.ui.theme.inkCard
import app.pocketcalc.ui.theme.inkHeader
import app.pocketcalc.ui.theme.inkShape
import app.pocketcalc.ui.theme.moved
import app.pocketcalc.ui.theme.press
import app.pocketcalc.ui.theme.rememberFountain
import app.pocketcalc.ui.theme.rememberInk
import app.pocketcalc.ui.theme.rememberMoves
import app.pocketcalc.ui.theme.rise
import app.pocketcalc.ui.theme.spot
import app.pocketcalc.ui.theme.wobblyLine
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The things on "Us", each on its own page. */
private enum class UsPage(val title: String, val icon: Array<String>, private val paint: () -> Color) {
    DATES("Dates", InkIcons.Dates, { Palette.Mint }),
    PHOTOS("Photos", InkIcons.Photos, { Palette.RoseText }),
    LETTERS("Letters", InkIcons.Letter, { Palette.ButterLine }),
    BUCKET("Bucket list", InkIcons.Bucket, { Palette.RoseText }),
    THIS_OR_THAT("This or that", InkIcons.Mountains, { Palette.ButterLine }),
    MOODS("Our moods", InkIcons.Wave, { Palette.Mint }),
    CALLS("Recorded calls", InkIcons.Phone, { Palette.RoseText });

    /** Asked for each time, so it follows the look. */
    val color: Color get() = paint()
}

/** The wallpaper's doodles here, a shade darker than the chat's. */
private val UsDoodle get() = if (Looks.now.id == 0) Color(0xFF3C2944) else Palette.Doodle

/**
 * "Us", as in the design: how many days you've been together in big brush numbers, your pet (heart-eyed, alive; tap
 * her and she leaps and throws hearts), today's question on a pink card taped to the page (answers hidden until you've
 * both answered), how you are today in five faces, and the things you keep together: dates, photos, letters, a bucket
 * list, this or that, your moods. Each of those opens on its own page. Everything here is shared end-to-end encrypted.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsScreen(onBack: () -> Unit, onSettings: () -> Unit) {
    var page by remember { mutableStateOf<UsPage?>(null) }
    BackHandler { if (page != null) page = null else onBack() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val today = remember { LocalDate.now() }
    val zone = remember { ZoneId.systemDefault() }
    var messenger by remember { mutableStateOf<Messenger?>(null) }
    var answers by remember { mutableStateOf(emptyList<SharedItem>()) }
    var moods by remember { mutableStateOf(emptyList<SharedItem>()) }
    var dates by remember { mutableStateOf(emptyList<SharedItem>()) }
    var canShare by remember { mutableStateOf(false) }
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
    // Bucket items whose newest change (added, ticked, removed) hasn't reached the partner yet.
    var bucketSending by remember { mutableStateOf(emptySet<String>()) }
    // What you shared that's still on its way to the partner's phone.
    var waiting by remember { mutableStateOf(emptySet<String>()) }
    // The face you just tapped, shown at once (before it's stored and read back).
    var tapped by remember { mutableStateOf<DayMood?>(null) }
    var insightsMine by remember { mutableStateOf(false) }
    var insightsTheirs by remember { mutableStateOf(false) }
    var myInsights by remember { mutableStateOf(emptyMap<LocalDate, Insights.Day>()) }
    var theirInsights by remember { mutableStateOf(emptyMap<LocalDate, Insights.Day>()) }
    var partnerName by remember { mutableStateOf<String?>(null) }
    var species by remember { mutableStateOf<Species?>(null) }
    var back by remember { mutableStateOf<LookBack?>(null) }
    var answering by remember { mutableStateOf(false) }
    var readingAnswers by remember { mutableStateOf(false) }
    // Everything above has been read once: until then the page shows shapes, not "None yet".
    var loaded by remember { mutableStateOf(false) }
    val week = remember(today) { (6 downTo 0).map { today.minusDays(it.toLong()) } }

    LaunchedEffect(Unit) {
        val chat = withContext(Dispatchers.IO) { Session.messenger(context) }
        messenger = chat
        withContext(Dispatchers.IO) {
            partnerName = runCatching { chat.partnerName() }.getOrNull()?.takeIf { it.isNotBlank() }
            species = runCatching { PetLogic.state(chat.petEvents(), System.currentTimeMillis(), zone)?.species }.getOrNull()
        }
        launch { back = withContext(Dispatchers.IO) { runCatching { chat.lookBack(today, zone) }.getOrNull() } }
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
                waiting = chat.sharedWaiting()
                val gone = chat.sharedItems(Kinds.BUCKET_GONE).map { it.data.optString("of") }.toSet()
                bucket = chat.sharedItems(Kinds.BUCKET).filter { it.id !in gone }
                // The newest tick or un-tick of each item wins.
                val ticks = chat.sharedItems(Kinds.BUCKET_DONE).groupBy { it.data.optString("of") }
                bucketDone = ticks.filterValues { it.last().data.optBoolean("done") }.keys
                bucketSending = bucket.filter { it.id in waiting || ticks[it.id]?.last()?.id in waiting }.mapTo(HashSet()) { it.id }
                val switches = chat.sharedItems(Kinds.INSIGHTS_ON)
                insightsMine = switches.lastOrNull { it.byMe }?.data?.optBoolean("on") == true
                insightsTheirs = switches.lastOrNull { !it.byMe }?.data?.optBoolean("on") == true
                if (insightsMine) {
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
            loaded = true
        }
    }

    fun share(kind: String, data: JSONObject, failed: () -> Unit = {}) {
        val chat = messenger ?: return failed()
        scope.launch {
            val done = withContext(Dispatchers.IO) { runCatching { chat.share(kind, data) }.isSuccess }
            if (!done) failed()
        }
    }

    val partner = partnerName ?: "Your partner"
    val (questionIndex, question) = remember(today) { DailyQuestion.forDay(today) }
    val todayKey = today.toString()
    val mine = answers.lastOrNull { it.byMe && it.data.optString("day") == todayKey }
    val theirs = answers.lastOrNull { !it.byMe && it.data.optString("day") == todayKey }
    val myMoodItem = moods.lastOrNull { it.byMe && it.data.optString("day") == todayKey }
    val myMood = DayMood.of(myMoodItem?.data?.optString("mood"))
    // Stored and read back: the tap has done its job.
    LaunchedEffect(myMood) { if (myMood == tapped) tapped = null }
    val theirMood = moods.lastOrNull { !it.byMe && it.data.optString("day") == todayKey }?.let { DayMood.of(it.data.optString("mood")) }
    val (totIndex, totOptions) = remember(today) { ThisOrThat.forDay(today) }
    val myPick = picks.lastOrNull { it.byMe && it.data.optString("day") == todayKey }?.data?.optInt("pick")
    val theirPick = picks.lastOrNull { !it.byMe && it.data.optString("day") == todayKey }?.data?.optInt("pick")

    // Her, alive and heart-eyed in the corner of the header.
    val calm = LocalCalm.current
    val motion = remember { BunnyMotion().apply { mood = BunnyFace.LOVING } }
    LaunchedEffect(calm) { motion.still = calm }
    val fountain = rememberFountain()

    AnimatedContent(
        page,
        transitionSpec = {
            // A page slides in from the right and slides back out the same way.
            val forward = targetState != null
            (slideInHorizontally(tween(220, easing = EaseOut)) { if (forward) it / 4 else -it / 5 } + fadeIn(tween(140))) togetherWith
                (slideOutHorizontally(tween(180)) { if (forward) -it / 5 else it / 4 } + fadeOut(tween(90)))
        },
        label = "us",
    ) { shown ->
        Box(Modifier.fillMaxSize().background(Palette.Night)) {
            DoodleWallpaper(UsDoodle, seed = 2)
            if (shown == null && !loaded) {
                PlaceholderUs()
            } else if (shown == null) {
                Column(Modifier.fillMaxSize().fadingScroll(clock = true)) {
                    UsHeader(
                        since = since,
                        today = today,
                        canSet = canShare,
                        species = species,
                        motion = motion,
                        onSet = { pickingSince = true },
                        onSettings = onSettings,
                        onHop = { at ->
                            if (!motion.still) motion.play(Anim.JUMP)
                            fountain.burst(at, count = 6, power = 1.1f)
                        },
                    )
                    Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 20.dp)) {
                        QuestionCard(
                            question = question,
                            status = when {
                                mine == null && theirs != null -> "$partner answered. Answer yours to see it."
                                mine == null -> "Answer, then see $partner's."
                                theirs == null -> "Waiting for $partner's answer."
                                else -> "You both answered."
                            },
                            action = if (mine == null) "Answer" else "Read",
                            enabled = canShare || mine != null,
                            mochi = MochiRituals.onQuestion(mine != null, theirs != null),
                            modifier = Modifier.rise(1),
                        ) { if (mine == null) answering = true else readingAnswers = true }

                        MoodRow(
                            chosen = tapped ?: myMood,
                            theirs = theirMood,
                            partner = partner,
                            enabled = canShare,
                            sending = tapped != null || myMoodItem?.id in waiting,
                            modifier = Modifier.padding(top = 24.dp).rise(2),
                        ) { mood ->
                            if (mood != (tapped ?: myMood)) {
                                tapped = mood
                                share(Kinds.MOOD, JSONObject().put("day", todayKey).put("mood", mood.emoji)) { tapped = null }
                            }
                        }

                        val next = coming(
                            dates.mapNotNull { item ->
                                runCatching { LocalDate.parse(item.data.optString("date")) }.getOrNull()?.let { Triple(item.data.optString("title"), it, item.data.optBoolean("yearly")) }
                            },
                            today,
                        )
                        next?.let { ComingCard(it, Modifier.padding(top = 24.dp).rise(3)) { page = UsPage.DATES } }
                        back?.let { LookBackCard(it, partner, Modifier.padding(top = 24.dp).rise(4)) { uid -> viewing = uid } }

                        Column(Modifier.padding(top = 16.dp)) {
                            DashedLine()
                            val subs = mapOf(
                                UsPage.DATES to datesLine(dates, today),
                                UsPage.PHOTOS to if (photos.isEmpty()) "None yet" else "${photos.size} kept private",
                                UsPage.LETTERS to lettersLine(letters, lettersOpened),
                                UsPage.BUCKET to if (bucket.isEmpty()) "Dream up a few" else "${bucket.count { it.id in bucketDone }} of ${bucket.size} done",
                                UsPage.THIS_OR_THAT to when {
                                    myPick == null && theirPick != null -> "1 waiting for you"
                                    myPick == null -> "${totOptions.first} or ${totOptions.second}?"
                                    theirPick == null -> "Waiting for $partner"
                                    myPick == theirPick -> "You matched today"
                                    else -> "You differ today"
                                },
                                UsPage.MOODS to "The last 30 days",
                                UsPage.CALLS to "Only if you both agreed",
                            )
                            for ((row, pair) in UsPage.entries.chunked(2).withIndex()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 8.dp)) {
                                    for ((side, thing) in pair.withIndex()) {
                                        Thing(thing, subs[thing].orEmpty(), Modifier.weight(1f).rise(3 + row * 2 + side)) { page = thing }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                UsPageFrame(shown.title, onBack = { page = null }) {
                    when (shown) {
                        UsPage.DATES -> DatesCard(dates, today, canShare, onAdd = { title, date, yearly ->
                            share(Kinds.DATE, JSONObject().put("title", title).put("date", date.toString()).put("yearly", yearly))
                        }, onRemove = { share(Kinds.DATE_REMOVED, JSONObject().put("of", it.id)) })
                        UsPage.PHOTOS -> PhotosCard(photos) { viewing = it }
                        UsPage.LETTERS -> LettersCard(
                            letters, lettersOpened, canShare, today,
                            onPickDate = { callback -> pickingFor = callback },
                            onSeal = { text, opens -> share(Kinds.LETTER, JSONObject().put("text", text).put("opens", opens.toString())) },
                            onOpen = { share(Kinds.LETTER_OPENED, JSONObject().put("of", it.id)) },
                        )
                        UsPage.BUCKET -> BucketCard(
                            bucket, bucketDone, bucketSending, canShare, partner,
                            onAdd = { share(Kinds.BUCKET, JSONObject().put("text", it)) },
                            onToggle = { item, done -> share(Kinds.BUCKET_DONE, JSONObject().put("of", item.id).put("done", done)) },
                            onRemove = { share(Kinds.BUCKET_GONE, JSONObject().put("of", it.id)) },
                        )
                        UsPage.THIS_OR_THAT -> ThisOrThatCard(totOptions, myPick, theirPick, canShare) { pick ->
                            share(Kinds.THIS_OR_THAT, JSONObject().put("day", todayKey).put("q", totIndex).put("pick", pick))
                        }
                        UsPage.CALLS -> RecordedCalls(messenger?.recordings, partner)
                        UsPage.MOODS -> {
                            MoodMonth(moods, today, partner)
                            InsightsCard(insightsMine, insightsTheirs, canShare, week, myInsights, theirInsights) { on ->
                                share(Kinds.INSIGHTS_ON, JSONObject().put("on", on))
                            }
                        }
                    }
                }
            }
            HeartLayer(fountain, Modifier.fillMaxSize())
        }
    }

    if (answering) {
        AnswerDialog(question, partner, theirs != null, canShare, onDismiss = { answering = false }) { text ->
            share(Kinds.ANSWER, JSONObject().put("day", todayKey).put("q", questionIndex).put("text", text))
            answering = false
            readingAnswers = theirs != null
        }
    }
    if (readingAnswers && mine != null) {
        Dialog(onDismissRequest = { readingAnswers = false }) {
            GlassCard(Modifier.fillMaxWidth(), padding = 22.dp) {
                Text(question, color = Palette.Text, fontSize = 28.sp, lineHeight = 30.sp, fontFamily = Hand)
                Answer("You", mine.data.optString("text"))
                if (theirs != null) Answer(partner, theirs.data.optString("text")) else Text("Waiting for $partner's answer 💭", color = Palette.TextDim, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                if (theirs != null) Answer("Mochi", DailyQuestion.mochi(questionIndex))
                PrimaryButton("Close", Modifier.fillMaxWidth()) { readingAnswers = false }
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

/** The next date to look forward to, for its tile: "Ooty in 11 days". */
private fun datesLine(dates: List<SharedItem>, today: LocalDate): String {
    val next = dates.minByOrNull { nextOf(it, today) } ?: return "Add the days that matter"
    val date = runCatching { LocalDate.parse(next.data.optString("date")) }.getOrNull() ?: return "Add the days that matter"
    val title = next.data.optString("title")
    return when (val left = countdown(date, next.data.optBoolean("yearly"), today)) {
        "Today!" -> "$title today!"
        "Tomorrow" -> "$title tomorrow"
        else -> if (left.endsWith("to go")) "$title in ${left.removeSuffix(" to go")}" else title
    }
}

/** Letters still sealed for you, for its tile: "1 opens 1 January". */
private fun lettersLine(letters: List<SharedItem>, opened: Set<String>): String {
    val sealed = letters.filter { !it.byMe && it.id !in opened }
        .mapNotNull { runCatching { LocalDate.parse(it.data.optString("opens")) }.getOrNull() }
    val first = sealed.minOrNull() ?: return if (letters.isEmpty()) "Write one for later" else "All opened"
    return "${sealed.size} opens ${first.format(DateTimeFormatter.ofPattern("d MMMM"))}"
}

/**
 * The top of "Us": the days together in big brush numbers under a crown, underlined twice in pink (the lines draw
 * themselves in), the day it began, a few doodles, and the pet, alive, standing on the header's edge.
 */
@Composable
private fun UsHeader(
    since: LocalDate?,
    today: LocalDate,
    canSet: Boolean,
    species: Species?,
    motion: BunnyMotion,
    onSet: () -> Unit,
    onSettings: () -> Unit,
    onHop: (Offset) -> Unit,
) {
    val calm = LocalCalm.current
    val drawn = remember { Animatable(if (calm) 1f else 0f) }
    LaunchedEffect(Unit) {
        delay(300)
        drawn.animateTo(1f, tween(1_000, easing = FastOutSlowInEasing))
    }
    val petSpot = remember { Spot() }
    Box(Modifier.fillMaxWidth().inkHeader(Palette.Hero, seed = 21).statusBarsPadding().height(200.dp)) {
        // The doodles around the number, as in the design.
        Canvas(Modifier.fillMaxSize()) {
            val unit = density
            fun doodle(path: String, x: Float, y: Float, turn: Float, scale: Float, color: Color, width: Float) {
                val shape = PathParser().parsePathString(path).toPath()
                translate(x * unit, y * unit) {
                    rotate(turn, Offset.Zero) {
                        scale(scale * unit, scale * unit, Offset.Zero) { drawPath(shape, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
                    }
                }
            }
            doodle("M12 4v5M12 15v5M4 12h5M15 12h5", 186f, 54f, 10f, 0.9f, Palette.Mint, 2.3f)
            doodle(HEART, 204f, 108f, -14f, 0.8f, Palette.RoseText, 2.6f)
            doodle("M12 3.500l2.300 5.400 6 .5-4.600 3.800 1.600 5.900-5.400-3.300-5.200 3.500 1.500-6L3.600 9.600l5.900-.6Z", 286f.coerceAtMost(size.width / unit - 112f), 0f, 12f, 0.9f, Palette.ButterLine, 2.1f)
            doodle("M3 13c2-5 4-5 5 0s4 5 5 0 4-5 6-1", 204f, 142f, 0f, 1f, Palette.Mint, 1.9f)
        }
        Column(
            Modifier
                .padding(start = 20.dp, top = 12.dp)
                .width(IntrinsicSize.Max)
                .then(if (canSet) Modifier.clickable(onClick = onSet) else Modifier),
        ) {
            Row {
                if (since != null) {
                    Text("${togetherFor(since, today).second}", color = Palette.Text, fontSize = 104.sp, lineHeight = 88.sp, fontFamily = Hand, maxLines = 1)
                } else {
                    Text("Our story", color = Palette.Text, fontSize = 58.sp, lineHeight = 88.sp, fontFamily = Hand, maxLines = 1)
                }
                Crown(Modifier.padding(start = 2.dp, top = 8.dp).size(46.dp, 30.dp))
            }
            Underline(drawn.value, Modifier.fillMaxWidth(0.82f).height(20.dp))
            Text(if (since != null) "days together" else "Tap to set the day it began", color = Palette.Text, fontSize = if (since != null) 28.sp else 20.sp, lineHeight = 28.sp, fontFamily = Hand, modifier = Modifier.padding(top = 2.dp))
            if (since != null) {
                Text(
                    "since ${since.format(DateTimeFormatter.ofPattern("d MMMM yyyy"))}",
                    color = Palette.TextDim, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold,
                )
            }
        }
        PetFigure(
            species,
            Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp)
                .offset(y = 10.dp)
                .size(150.dp, 169.dp)
                .spot(petSpot)
                .semantics {
                    contentDescription = "Say hi"
                    role = Role.Button
                }
                .clickable(interactionSource = null, indication = null) { onHop(Offset(petSpot.at.x, petSpot.at.y - 20f)) },
            motion,
        )
        SettingsButton(Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 24.dp), onClick = onSettings)
    }
}

/** The design's crown, in butter yellow with a cream edge, a little askew. */
@Composable
private fun Crown(modifier: Modifier) {
    val crown = remember { PathParser().parsePathString("M170 62l7-19 9 13 9-15 6 16 10-11 2 21c-14-3-28-4-43-5Z").toPath() }
    Canvas(modifier) {
        val unit = size.width / 50f
        rotate(10f, center) {
            scale(unit, unit, Offset.Zero) {
                translate(-168f, -40f) {
                    drawPath(crown, Palette.Butter)
                    drawPath(crown, InkCream, style = Stroke(1.78f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }
    }
}

/** Two pink strokes under the number, drawing themselves in left to right as [drawn] goes 0 → 1. */
@Composable
private fun Underline(drawn: Float, modifier: Modifier) {
    val line = remember { InkLine.of("M0 10c40-9 90-10 142-5M8 18c40-6 80-7 124-3") }
    Canvas(modifier) {
        val unit = size.width / 142f
        scale(unit, unit, Offset.Zero) {
            line.draw(this, drawn, Palette.RoseText, Stroke(3.33f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** Today's question, on a pink card with a strip of tape: what to do next, and the dark button that does it. */
@Composable
private fun QuestionCard(question: String, status: String, action: String, enabled: Boolean, mochi: String, modifier: Modifier, onAction: () -> Unit) {
    val moves = rememberMoves()
    val ink = rememberInk()
    Box(modifier.fillMaxWidth().padding(top = 12.dp).moved(moves)) {
        Column(
            Modifier
                .fillMaxWidth()
                .inkCard(Palette.Rose, InkCream, radius = 6f, seed = 31, width = 1.9f)
                .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 16.dp),
        ) {
            Text(question, color = Palette.Ink, fontSize = 28.sp, lineHeight = 29.sp, fontFamily = Hand)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
                Text(status, color = Palette.Ink, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(16.dp))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(46.dp)
                        .press(enabled = enabled, ink = ink) {
                            // The card shakes itself awake.
                            moves.play(listOf(Key(), Key(turn = -2f, sx = 1.02f), Key(turn = 1.4f, sx = 1.02f), Key()), 640)
                            onAction()
                        }
                        .inkShape(Palette.Ink, Palette.Ink, ink, 23.dp, seed = 33)
                        .padding(horizontal = 24.dp),
                ) { Text(action, color = Palette.OnInk, fontSize = 25.sp, fontFamily = Hand, maxLines = 1) }
            }
            Text("Mochi: $mochi", color = Palette.Ink, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
        }
        // A strip of tape holding it to the page.
        Canvas(Modifier.align(Alignment.TopCenter).offset(y = 2.dp).size(62.dp, 19.dp)) {
            rotate(-3f) { drawRect(Palette.Butter.copy(alpha = 0.95f)) }
        }
    }
}

/** The next day to look forward to, with the number of sleeps in big letters. Tapping it opens your dates. */
@Composable
private fun ComingCard(coming: Coming, modifier: Modifier, onOpen: () -> Unit) {
    GlassCard(modifier.fillMaxWidth().press(onClick = onOpen)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(coming.title, color = Palette.Text, fontSize = 28.sp, lineHeight = 30.sp, fontFamily = Hand)
                Text("Mochi: ${MochiRituals.onComing(coming)}", color = Palette.TextDim, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.width(16.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (coming.days == 0L) "Today" else "${coming.days}", color = Palette.MintText, fontSize = if (coming.days == 0L) 32.sp else 56.sp, lineHeight = 48.sp, fontFamily = Hand, maxLines = 1)
                if (coming.days > 0) Text(if (coming.days == 1L) "day" else "days", color = Palette.TextDim, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** "On this day": a few words, photos and answers from an earlier year. */
@Composable
private fun LookBackCard(back: LookBack, partner: String, modifier: Modifier, onPhoto: (String) -> Unit) {
    GlassCard(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(back.ago, color = Palette.Text, fontSize = 28.sp, lineHeight = 30.sp, fontFamily = Hand)
                Text(back.day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)), color = Palette.TextDim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Info("Picked on this phone from your chat, answers and photos. Days that sound sad or angry are left out.", "on this day")
        }
        for (moment in back.words) Answer(if (moment.byMe) "You" else partner, moment.text.orEmpty())
        if (back.question != null) {
            Text(back.question, color = Palette.Text, fontSize = 24.sp, lineHeight = 26.sp, fontFamily = Hand)
            Answer("You", back.mine.orEmpty())
            Answer(partner, back.theirs.orEmpty())
        }
        val first = back.photos.firstOrNull()?.photo
        if (first != null) SecondaryButton(if (back.photos.size == 1) "See photo" else "See ${back.photos.size} photos", Modifier.fillMaxWidth(), icon = AppIcons.Picture) { onPhoto(first) }
        Text("Mochi: ${MochiRituals.onLookBack(back)}", color = Palette.TextDim, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** The design's faces: eyes and mouth for each mood, 32 units across, drawn over a wobbly circle. */
private val FACES = mapOf(
    DayMood.GREAT to "M8 14c1-3 5-3 6 0M18 14c1-3 5-3 6 0M9 20c3 6 11 6 14 0Z",
    DayMood.GOOD to "M10.500 12v2M21.500 12v2M10 20c3 4 9 4 12 0",
    DayMood.OKAY to "M10.500 12v2M21.500 12v2M11 22h10",
    DayMood.LOW to "M10.500 12v2M21.500 12v2M10 24c3-4 9-4 12 0",
    DayMood.UPSET to "M8 10l6 3M24 10l-6 3M11 15v1M21 15v1M10 24l3-2 3 2 3-2 3 2",
)

/** How each face moves when picked: a leap and a squash, a happy wiggle, a shrug, a droop, a stamp. */
private val FACE_MOVES = mapOf(
    DayMood.GREAT to listOf(Key(), Key(y = -20f, turn = -14f), Key(sx = 1.15f, sy = 0.85f), Key(y = -8f, turn = 10f), Key()),
    DayMood.GOOD to listOf(Key(), Key(turn = -14f, sx = 1.1f), Key(turn = 14f, sx = 1.1f), Key()),
    DayMood.OKAY to listOf(Key(), Key(x = -6f), Key(x = 6f), Key()),
    DayMood.LOW to listOf(Key(), Key(y = 9f, turn = -8f, sx = 1.05f, sy = 0.92f), Key(y = 9f, turn = -8f), Key()),
    DayMood.UPSET to listOf(Key(), Key(x = -5f, turn = -5f), Key(x = 5f, turn = 5f), Key(x = -5f, turn = -5f), Key(x = 5f, turn = 5f), Key()),
)

/**
 * "How are you today?": the question on its own line, five faces (the one you picked in butter yellow) that shrink to
 * fit a narrow phone, what became of your tap (sending, or seen by your partner), and how your partner is, with their
 * face. Nothing squeezes in beside the title.
 */
@Composable
private fun MoodRow(chosen: DayMood?, theirs: DayMood?, partner: String, enabled: Boolean, sending: Boolean, modifier: Modifier, onPick: (DayMood) -> Unit) {
    Column(modifier.fillMaxWidth()) {
        Text("How are you today?", color = Palette.Text, fontSize = 27.sp, lineHeight = 30.sp, fontFamily = Hand)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            for (mood in DayMood.entries) {
                MoodFace(mood, mood == chosen, enabled, Modifier.weight(1f)) { onPick(mood) }
            }
        }
        Text(
            when {
                !enabled -> "Pair and confirm your safety number to share how you feel."
                chosen == null -> "Tap a face: $partner sees it too."
                sending -> "Sending to $partner…"
                else -> "$partner can see you feel ${chosen.label.lowercase()} ✓"
            },
            color = if (enabled && chosen != null && !sending) Palette.MintText else Palette.TextDim,
            fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 8.dp),
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            if (theirs != null) {
                FaceMark(theirs, Modifier.size(26.dp))
                Text("  $partner feels ${theirs.label.lowercase()} today", color = Palette.Text, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold)
            } else {
                Text("$partner hasn't said how they feel today.", color = Palette.TextFaint, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun MoodFace(mood: DayMood, chosen: Boolean, enabled: Boolean, modifier: Modifier, onPick: () -> Unit) {
    val ink = rememberInk()
    val moves = rememberMoves()
    val view = LocalView.current
    val face = remember(mood) { PathParser().parsePathString(FACES.getValue(mood)).toPath() }
    // The picked face grows a little, so the change is seen even out of the corner of an eye.
    val grown by animateFloatAsState(if (chosen) 1.08f else 1f, tween(240, easing = EaseOut), label = "picked")
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .semantics {
                contentDescription = mood.label
                role = Role.Button
                selected = chosen
            }
            .press(enabled = enabled, ink = ink) {
                view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
                moves.play(FACE_MOVES.getValue(mood), 760)
                onPick()
            },
    ) {
        Box(
            Modifier
                .moved(moves, TransformOrigin(0.5f, 0.9f))
                .graphicsLayer {
                    scaleX = grown
                    scaleY = grown
                }
                // As big as the design (58), smaller where five don't fit.
                .widthIn(max = 58.dp)
                .fillMaxWidth()
                .aspectRatio(1f)
                .inkShape(if (chosen) Palette.Butter else Palette.PlumHigh, InkCream, ink, 29.dp, seed = 81 + mood.ordinal),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val unit = size.width / 60f
                scale(unit, unit, Offset.Zero) {
                    translate(8f, 9f) {
                        scale(1.35f, 1.35f, Offset.Zero) {
                            drawPath(face, if (chosen) Palette.Ink else Palette.Text, style = Stroke(2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                    }
                }
            }
        }
        Text(
            mood.label,
            color = if (chosen) Palette.ButterLine else Palette.Text,
            fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** A mood's face, small and filled, for your partner's line. */
@Composable
private fun FaceMark(mood: DayMood, modifier: Modifier) {
    val face = remember(mood) { PathParser().parsePathString(FACES.getValue(mood)).toPath() }
    Canvas(modifier.clip(CircleShape).background(Palette.Mint)) {
        val unit = size.width / 60f
        scale(unit, unit, Offset.Zero) {
            translate(8f, 9f) {
                scale(1.35f, 1.35f, Offset.Zero) {
                    drawPath(face, Palette.Ink, style = Stroke(3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }
    }
}

/** A hand-drawn dashed line between sections. */
@Composable
private fun DashedLine() {
    Canvas(Modifier.fillMaxWidth().height(8.dp)) {
        val points = Wobble.line(size.width, 24.dp.toPx(), 1.2.dp.toPx(), seed = 4)
        drawPath(
            wobblyLine(points, size.height / 2f),
            DashColor,
            style = Stroke(1.78.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 8.dp.toPx()))),
        )
    }
}

private val DashColor get() = if (Looks.now.id == 0) Color(0xFF8A6A90) else Palette.TextFaint

/** Each thing's own little move when tapped: hop, pop, fly, wobble, flip, stretch. */
private val THING_MOVES = mapOf(
    UsPage.DATES to listOf(Key(), Key(y = -14f, turn = -8f), Key(sx = 1.12f, sy = 0.88f), Key()),
    UsPage.PHOTOS to listOf(Key(), Key(sx = 1.25f, turn = 6f), Key(sx = 0.94f), Key()),
    UsPage.LETTERS to listOf(Key(), Key(x = 10f, y = -12f, turn = 16f), Key(x = -3f, y = 2f, turn = -6f), Key()),
    UsPage.BUCKET to listOf(Key(), Key(turn = -10f), Key(turn = 10f), Key()),
    UsPage.THIS_OR_THAT to listOf(Key(), Key(sx = -1f, sy = 1f), Key()),
    UsPage.MOODS to listOf(Key(), Key(sx = 1f, sy = 1.45f), Key(sx = 1f, sy = 0.7f), Key()),
    UsPage.CALLS to listOf(Key(), Key(turn = -12f), Key(turn = 12f), Key()),
)

/** One of the things you keep together: its ink icon (which redraws and moves on a tap), name and how it stands. */
@Composable
private fun Thing(thing: UsPage, sub: String, modifier: Modifier, onOpen: () -> Unit) {
    val ink = rememberInk()
    val moves = rememberMoves()
    val scope = rememberCoroutineScope()
    val calm = LocalCalm.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .height(62.dp)
            .press(ink = ink) {
                moves.play(THING_MOVES.getValue(thing), 720)
                // Let the move be seen before the page slides in.
                scope.launch {
                    if (!calm) delay(240)
                    onOpen()
                }
            },
    ) {
        InkIcon(thing.icon, thing.color, ink, Modifier.moved(moves), size = 42.dp, width = 1.8f, first = 0)
        Column(Modifier.weight(1f)) {
            Text(thing.title, color = Palette.Text, fontSize = 24.sp, lineHeight = 24.sp, fontFamily = Hand, maxLines = 1)
            Text(sub, color = Palette.TextDim, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A thing's own page: a header with its name and the way back, over the wallpaper, then its contents. */
@Composable
private fun UsPageFrame(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val ink = rememberInk()
    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .inkHeader(Palette.Hero, seed = 27)
                .statusBarsPadding()
                .padding(start = 16.dp, end = 20.dp, top = 12.dp, bottom = 16.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(46.dp)
                    .semantics {
                        contentDescription = "Back"
                        role = Role.Button
                    }
                    .press(ink = ink, onClick = onBack)
                    .inkShape(Palette.PlumHigh, InkCream, ink, 23.dp, seed = 29),
            ) { InkIcon(InkIcons.Back, Palette.Text, ink, size = 26.dp, width = 2.4f) }
            Text(title, color = Palette.Text, fontSize = 40.sp, lineHeight = 40.sp, fontFamily = Hand, maxLines = 1)
        }
        PageColumn(
            gap = 16.dp,
            modifier = Modifier.fillMaxSize().fadingScroll().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 24.dp),
            content = content,
        )
    }
}

/** The dates that matter to you two, soonest first, with how long to go; add one, or take one away. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DatesCard(dates: List<SharedItem>, today: LocalDate, canShare: Boolean, onAdd: (String, LocalDate, Boolean) -> Unit, onRemove: (SharedItem) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    GlassCard(Modifier.fillMaxWidth()) {
        if (dates.isEmpty()) Text("Anniversaries, birthdays, trips… add the days that matter to you two.", color = Palette.TextDim, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        for (item in dates.sortedBy { nextOf(it, today) }) {
            val date = runCatching { LocalDate.parse(item.data.optString("date")) }.getOrNull() ?: continue
            val yearly = item.data.optBoolean("yearly")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.data.optString("title"), color = Palette.Text, fontSize = 24.sp, lineHeight = 26.sp, fontFamily = Hand)
                    Text(
                        "${date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}${if (yearly) " · every year" else ""}",
                        color = Palette.TextDim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(countdown(date, yearly, today), color = Palette.MintText, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                val ink = rememberInk()
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(44.dp).press(enabled = canShare, ink = ink) { onRemove(item) },
                ) { InkIcon(InkIcons.Close, Palette.TextDim, ink, size = 16.dp, width = 2.6f, first = 0) }
            }
        }
        if (adding) {
            AddDate(
                onAdd = { title, date, yearly ->
                    onAdd(title, date, yearly)
                    adding = false
                },
                onCancel = { adding = false },
            )
        } else {
            SecondaryButton("Add date", Modifier.fillMaxWidth(), enabled = canShare, color = Palette.RoseText) { adding = true }
        }
    }
}

/** The last 30 days, a dot a day for each of you, coloured by how you were. */
@Composable
private fun MoodMonth(moods: List<SharedItem>, today: LocalDate, partner: String) {
    val days = remember(today) { (29 downTo 0).map { today.minusDays(it.toLong()) } }
    GlassCard(Modifier.fillMaxWidth()) {
        Text("How you've both been", color = Palette.Text, fontSize = 26.sp, lineHeight = 28.sp, fontFamily = Hand)
        for ((who, byMe) in listOf("You" to true, partner to false)) {
            val byDay = remember(moods, byMe) {
                moods.filter { it.byMe == byMe }.groupBy { it.data.optString("day") }.mapValues { (_, items) -> DayMood.of(items.last().data.optString("mood")) }
            }
            Text(who, color = Palette.TextDim, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                for (day in days) {
                    val mood = byDay[day.toString()]
                    Box(Modifier.weight(1f).aspectRatio(0.55f).clip(CircleShape).background(mood?.let { MOOD_COLORS.getValue(it) } ?: Palette.PlumHigh))
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (mood in DayMood.entries) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(MOOD_COLORS.getValue(mood)))
                    Text(" ${mood.label}", color = Palette.TextDim, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private val MOOD_COLORS get() = mapOf(
    DayMood.GREAT to Palette.ButterLine,
    DayMood.GOOD to Palette.Mint,
    DayMood.OKAY to DashColor,
    DayMood.LOW to Palette.Violet,
    DayMood.UPSET to Palette.Rose,
)

/** Answering today's question: written here, hidden from your partner until they've answered too. */
@Composable
private fun AnswerDialog(question: String, partner: String, theyAnswered: Boolean, canShare: Boolean, onDismiss: () -> Unit, onShare: (String) -> Unit) {
    var draft by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        GlassCard(Modifier.fillMaxWidth(), padding = 22.dp) {
            Text(question, color = Palette.Text, fontSize = 28.sp, lineHeight = 30.sp, fontFamily = Hand)
            Text(
                if (theyAnswered) "$partner answered. Share yours to see theirs." else "$partner sees it once they've answered too.",
                color = Palette.TextDim, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            )
            Field {
                PrivateTextField(value = draft, onValueChange = { draft = it.take(500) }, hint = "Your answer", singleLine = false, modifier = Modifier.fillMaxWidth())
            }
            PrimaryButton("Share", Modifier.fillMaxWidth(), enabled = canShare && draft.isNotBlank()) { onShare(draft.trim()) }
            SecondaryButton("Skip", Modifier.fillMaxWidth(), onClick = onDismiss)
        }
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
            Text(date?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) ?: "Pick the date", color = Palette.RoseText, fontSize = 20.sp, fontFamily = Hand)
        }
        Checkbox(checked = yearly, onCheckedChange = { yearly = it }, colors = CheckboxDefaults.colors(checkedColor = Palette.Rose, checkmarkColor = Palette.Ink))
        Text("Every year", color = Palette.Text, fontWeight = FontWeight.SemiBold)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PrimaryButton("Add", Modifier.weight(1f), enabled = title.isNotBlank() && date != null) { onAdd(title.trim(), date!!, yearly) }
        SecondaryButton("Cancel", Modifier.weight(1f), onClick = onCancel)
    }
    if (picking) {
        PickDate(onPicked = {
            date = it
            picking = false
        }, onCancel = { picking = false })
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
            }) { Text("OK", color = Palette.RoseText, fontSize = 22.sp, fontFamily = Hand) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel", color = Palette.TextDim, fontSize = 22.sp, fontFamily = Hand) } },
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
    selectedDayContentColor = Palette.Ink,
    todayContentColor = Palette.Rose,
    todayDateBorderColor = Palette.Rose,
    yearContentColor = Palette.Text,
    selectedYearContainerColor = Palette.Rose,
    selectedYearContentColor = Palette.Ink,
)

@Composable
private fun Answer(who: String, text: String) {
    Column {
        Text(who, color = Palette.RoseText, fontSize = 20.sp, lineHeight = 22.sp, fontFamily = Hand)
        Text(text, color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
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
    val days = ChronoUnit.DAYS.between(today, next)
    return if (days >= 0) days else 100_000 - days
}
