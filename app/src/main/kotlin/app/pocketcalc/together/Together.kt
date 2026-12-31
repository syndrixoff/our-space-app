package app.pocketcalc.together

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import org.json.JSONObject

/** Kinds of things you share in "Us". Each is one end-to-end encrypted item both phones keep. */
object Kinds {
    const val ANSWER = "answer"
    const val MOOD = "mood"
    const val DATE = "date"
    const val DATE_REMOVED = "date_removed"
    /** The day your story started; the newest one counts. */
    const val SINCE = "since"
    /** A heart on a message (double-tap); an empty emoji takes it back. */
    const val REACTION = "reaction"
    /** What a link in a message leads to (LinkPreview). */
    const val PREVIEW = "preview"
    /** "Open when" letters: sealed until their day; and a note that the partner opened one. */
    const val LETTER = "letter"
    const val LETTER_OPENED = "letter_opened"
    /** "Thinking of you": a heartbeat on the partner's phone. */
    const val TOUCH = "touch"
    /** Things to do together: added, ticked off (or un-ticked), removed. */
    const val BUCKET = "bucket"
    const val BUCKET_DONE = "bucket_done"
    const val BUCKET_GONE = "bucket_gone"
    /** Today's This-or-That pick. */
    const val THIS_OR_THAT = "this_or_that"
    /** Mood insights: whether you've switched them on, and a day's summary. */
    const val INSIGHTS_ON = "insights_on"
    const val INSIGHT = "insight"
}

/** How long you've been together: "1 year 3 months" (or "12 days") and the total in days. */
fun togetherFor(since: LocalDate, today: LocalDate): Pair<String, Long> {
    val days = ChronoUnit.DAYS.between(since, today).coerceAtLeast(0)
    val period = java.time.Period.between(since, today)
    val words = buildList {
        if (period.years > 0) add("${period.years} year${if (period.years > 1) "s" else ""}")
        if (period.months > 0) add("${period.months} month${if (period.months > 1) "s" else ""}")
        if (isEmpty()) add("$days day${if (days != 1L) "s" else ""}")
    }.joinToString(" ")
    return words to days
}

data class SharedItem(val id: String, val at: Long, val byMe: Boolean, val kind: String, val data: JSONObject)

/**
 * One question a day, the same on both phones. Your answer is hidden from your partner's screen
 * until they've answered too, so neither of you just copies the other.
 */
object DailyQuestion {
    private val epoch: LocalDate = LocalDate.of(2026, 1, 1)

    fun forDay(day: LocalDate): Pair<Int, String> {
        val index = Math.floorMod(ChronoUnit.DAYS.between(epoch, day), QUESTIONS.size.toLong()).toInt()
        return index to QUESTIONS[index].first
    }

    /** The question with this number, for looking back; null for a number a newer version sent. */
    fun question(index: Int): String? = QUESTIONS.getOrNull(index)?.first

    /** Mochi's own answer, shown once you've both given yours: the same on both phones. */
    fun mochi(index: Int): String = QUESTIONS[index].second

    // What an answer was to is kept as its number: add at the end, never in between.
    private val QUESTIONS = listOf(
        "What's a small thing I do that always makes you smile?" to "Your ears, because you listen.",
        "Where would you take me for a perfect day out?" to "A meadow, then a longer meadow.",
        "What's your favourite memory of us so far?" to "The day you two picked me.",
        "What song reminds you of me?" to "The one you hum when you think nobody hears.",
        "What's one thing you want us to try together this year?" to "Building one very big blanket fort.",
        "When did you first know you liked me?" to "When you gave me my first snack.",
        "What's your comfort food when you're sad?" to "Strawberries. Also when I'm not sad.",
        "If we could live anywhere for a year, where?" to "Somewhere with grass up to my nose.",
        "What's something you've never told me?" to "I practise my serious face at night.",
        "What makes you feel most loved?" to "When you both say goodnight to me.",
        "What's the funniest thing that's happened to us?" to "The time I hopped into my own tail.",
        "What's a dream you haven't told many people?" to "To jump over the Moon. Just once.",
        "Which of my habits is secretly cute?" to "The way you talk to me like I'm people.",
        "What would our perfect lazy Sunday look like?" to "Naps, snacks, naps, you two.",
        "What's one thing I could do this week to make your day easier?" to "Leave a light on for me.",
        "What movie should we watch together next?" to "Any with a rabbit who wins.",
        "What's a place from your childhood you'd love to show me?" to "The burrow with the crooked door.",
        "What are you most proud of this month?" to "I learned to land on my feet.",
        "What's one thing you'd love us to learn together?" to "Synchronised hopping.",
        "Which trip do you dream of us taking?" to "To the sea. I want to bark at it.",
        "What's your favourite photo of us, and why?" to "The one where somebody blinked.",
        "What little thing about today made you happy?" to "A crumb. A big one.",
        "What do you miss most when we're apart?" to "The sound of you typing.",
        "If we had a theme song, what would it be?" to "Something with a lot of drums.",
        "What's a fear you'd like help with?" to "Thunder. Can I hide behind you?",
        "What do you think we're really good at as a team?" to "Remembering who likes which snack.",
        "What's the best gift you've ever received?" to "My name.",
        "What does a perfect date night look like to you?" to "Candles, and nobody steals my cushion.",
        "What's one thing you'd like to hear from me more often?" to "\"Good bunny.\"",
        "What tiny detail about our first meeting do you remember?" to "You were nervous. So was I.",
        "What food should we cook together soon?" to "Clover soup. It's just clover.",
        "What's something you're looking forward to?" to "The next time you open the door.",
        "What would you name our future pet?" to "Mochi the Second, please.",
        "What's a compliment you've never forgotten?" to "Someone said my nose is perfect.",
        "Which season feels most like us?" to "The first warm week of spring.",
        "What's the best advice you've ever got?" to "Eat the crunchy part first.",
        "What's a skill of mine you admire?" to "You always find the soft spot behind my ear.",
        "What made you laugh the hardest recently?" to "Hiccups. Mine.",
        "What does home mean to you?" to "Wherever you both are.",
        "What's one tradition you'd love us to start?" to "Dancing on the first of every month.",
        "Which fictional couple are we most like?" to "Two rabbits in a very old book.",
        "What's your idea of a perfect rainy day together?" to "A window, a blanket and three spoons.",
        "What did you dream about last night?" to "A carrot with wings.",
        "What's something new you'd like to try this weekend?" to "Tasting a purple carrot. They exist!",
        "What's the kindest thing a stranger has done for you?" to "Someone once moved a snail off the path.",
        "If you could relive one day with me, which one?" to "The first day. I'd hop slower.",
        "What's on your bucket list that I don't know about?" to "To see snow and sneeze at it.",
        "What's your favourite way to say sorry?" to "Flat ears and a shared snack.",
        "What should we celebrate this week, even if it's small?" to "That we're all here.",
        "What's one thing you want to tell me right now?" to "You're my favourite two.",
        "What did you think of me the first time we met?" to "I thought: big, warm, probably has snacks.",
        "What's one thing I taught you?" to "That hugs work even through a screen.",
        "What's a smell that makes you think of us?" to "Rain on warm grass.",
        "What's a small promise you'd like us to make?" to "One goodnight every night.",
        "What was the best part of today?" to "This part.",
        "What's something you'd like more help with?" to "Reaching the high shelf.",
        "What did you love doing when you were ten?" to "I was never ten, but I loved puddles.",
        "If we had a free day tomorrow, what first?" to "Breakfast, then second breakfast.",
        "What's a place we've been that you'd go back to?" to "The sunny spot by the window.",
        "What makes you laugh every time?" to "Hiccups.",
        "What's a word that describes us?" to "Snug.",
        "Which of my friends do you like most?" to "The one who brings cake.",
        "What do you want to be better at?" to "Sitting still.",
        "When do you feel calmest?" to "When you both are here and nobody talks.",
        "What's a food we should try together?" to "Purple carrots. They exist!",
        "What's something ordinary you love about us?" to "How you say each other's names.",
        "Who did you look up to as a child?" to "A very tall giraffe.",
        "What's a mistake that turned out well?" to "I took a wrong hop and found clover.",
        "What would you save first from our home?" to "You two. Then the blanket.",
        "What's the bravest thing you've done?" to "I met a dog.",
        "What do you wish people asked you more?" to "How was your nap?",
        "How do you like to be comforted?" to "Sit close and say nothing.",
        "What's one chore you secretly enjoy?" to "Folding my ears.",
        "What do you admire in my family?" to "That they made you.",
        "What would you name a boat of ours?" to "The Slow Carrot.",
        "What did you learn from someone older?" to "Eat the crunchy part first.",
        "What should we do less of?" to "Hurrying.",
        "What did I do lately that helped you?" to "You came back and said hi.",
        "What's the silliest thing you believe?" to "That the Moon follows me.",
        "What's something you want to thank me for?" to "For the scratches behind the ear.",
        "What will we laugh about in ten years?" to "How small the snacks were.",
    )
}

/** A daily game: two options, the same on both phones. Pick one each; see whether you matched. */
object ThisOrThat {
    private val epoch: LocalDate = LocalDate.of(2026, 1, 1)

    fun forDay(day: LocalDate): Pair<Int, Pair<String, String>> {
        val index = Math.floorMod(ChronoUnit.DAYS.between(epoch, day) * 7 + 3, PAIRS.size.toLong()).toInt()
        return index to PAIRS[index]
    }

    private val PAIRS = listOf(
        "Beach" to "Mountains", "Biryani" to "Dosa", "Movie night" to "Long drive", "Tea" to "Coffee",
        "Sunrise" to "Sunset", "Rain" to "Winter", "Cats" to "Dogs", "Texting" to "Calling",
        "Cook together" to "Order in", "Ilaiyaraaja" to "A. R. Rahman", "Early bird" to "Night owl",
        "Road trip" to "Flight", "Sweet" to "Spicy", "Books" to "Series", "Hugs" to "Kisses",
        "Temple visit" to "Mall visit", "Ice cream" to "Chocolate", "City" to "Village", "Photos" to "Videos",
        "Plan everything" to "Go with the flow", "Breakfast in bed" to "Dinner out", "Comedy" to "Romance",
        "Stay in" to "Go out", "Surprise gift" to "Gift you chose", "Pizza" to "Parotta", "Bike ride" to "Walk",
        "Morning person" to "Evening person", "Cuddles" to "Long talks", "Old songs" to "New songs",
        "Window seat" to "Aisle seat", "Tamil movie" to "English movie", "Slow dance" to "Silly dance",
    )
}

/**
 * How you are today, the design's five faces: shown on both phones, never analysed, never scored. Shared as an emoji
 * (the [emoji]), as before, so a phone with an older version still shows it; the old eight check-ins ([also]) read
 * as the nearest of the five.
 */
enum class DayMood(val label: String, val emoji: String, val also: Set<String>) {
    GREAT("Great", "😄", setOf("😍", "🥰", "😁")),
    GOOD("Good", "😊", setOf("😌")),
    OKAY("Okay", "😐", setOf("🥱")),
    LOW("Low", "😔", setOf("😰", "🤒", "😢")),
    UPSET("Upset", "😤", setOf("😠"));

    companion object {
        fun of(emoji: String?): DayMood? = entries.firstOrNull { it.emoji == emoji || emoji in it.also }
    }
}

/** "12 days to go", "Today!", or "2 years 3 months ago" for a date that passed (yearly dates roll to the next one). */
fun countdown(date: LocalDate, yearly: Boolean, today: LocalDate): String {
    var target = date
    if (yearly) {
        target = date.withYear(today.year)
        if (target.isBefore(today)) target = target.plusYears(1)
    }
    val days = ChronoUnit.DAYS.between(today, target)
    return when {
        days == 0L -> "Today!"
        days == 1L -> "Tomorrow"
        days > 0 -> "$days days to go"
        else -> {
            val period = java.time.Period.between(target, today)
            buildList {
                if (period.years > 0) add("${period.years} year${if (period.years > 1) "s" else ""}")
                if (period.months > 0) add("${period.months} month${if (period.months > 1) "s" else ""}")
                if (period.years == 0 && period.months == 0) add("${period.days} day${if (period.days != 1) "s" else ""}")
            }.joinToString(" ") + " ago"
        }
    }
}
