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
        return index to QUESTIONS[index]
    }

    private val QUESTIONS = listOf(
        "What's a small thing I do that always makes you smile?",
        "Where would you take me for a perfect day out?",
        "What's your favourite memory of us so far?",
        "What song reminds you of me?",
        "What's one thing you want us to try together this year?",
        "When did you first know you liked me?",
        "What's your comfort food when you're sad?",
        "If we could live anywhere for a year, where?",
        "What's something you've never told me?",
        "What makes you feel most loved?",
        "What's the funniest thing that's happened to us?",
        "What's a dream you haven't told many people?",
        "Which of my habits is secretly cute?",
        "What would our perfect lazy Sunday look like?",
        "What's one thing I could do this week to make your day easier?",
        "What movie should we watch together next?",
        "What's a place from your childhood you'd love to show me?",
        "What are you most proud of this month?",
        "What's one thing you'd love us to learn together?",
        "Which trip do you dream of us taking?",
        "What's your favourite photo of us, and why?",
        "What little thing about today made you happy?",
        "What do you miss most when we're apart?",
        "If we had a theme song, what would it be?",
        "What's a fear you'd like help with?",
        "What do you think we're really good at as a team?",
        "What's the best gift you've ever received?",
        "What does a perfect date night look like to you?",
        "What's one thing you'd like to hear from me more often?",
        "What tiny detail about our first meeting do you remember?",
        "What food should we cook together soon?",
        "What's something you're looking forward to?",
        "What would you name our future pet?",
        "What's a compliment you've never forgotten?",
        "Which season feels most like us?",
        "What's the best advice you've ever got?",
        "What's a skill of mine you admire?",
        "What made you laugh the hardest recently?",
        "What does home mean to you?",
        "What's one tradition you'd love us to start?",
        "Which fictional couple are we most like?",
        "What's your idea of a perfect rainy day together?",
        "What did you dream about last night?",
        "What's something new you'd like to try this weekend?",
        "What's the kindest thing a stranger has done for you?",
        "If you could relive one day with me, which one?",
        "What's on your bucket list that I don't know about?",
        "What's your favourite way to say sorry?",
        "What should we celebrate this week, even if it's small?",
        "What's one thing you want to tell me right now?",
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
