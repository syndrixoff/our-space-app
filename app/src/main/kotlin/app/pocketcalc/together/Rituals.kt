package app.pocketcalc.together

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** One message or photo from an earlier year, for "On this day". */
data class Moment(val at: Long, val byMe: Boolean, val text: String?, val photo: String? = null)

/** What there is to look back at today: how long ago, a few words, photos, and the question you both answered then. */
data class LookBack(val ago: String, val day: LocalDate, val words: List<Moment>, val photos: List<Moment>, val question: String? = null, val mine: String? = null, val theirs: String? = null)

/**
 * "On this day": the same day in earlier years, or a month or half a year ago while you're still new. It only ever shows
 * kind days: words that sound angry, sad or worried, an SOS or a warning never come back here, nor does anything from a
 * day that was mostly like that. Worked out on this phone from what is already in the vault; nothing is sent or stored.
 */
object OnThisDay {
    private const val WORDS = 2
    private const val SHORTEST = 12
    private const val LONGEST = 160
    private val sore = setOf(Insights.Feeling.ANGRY, Insights.Feeling.SAD, Insights.Feeling.STRESS)

    /** The days to look at, best first: whole years, the nearest first, then six months and one month ago. */
    fun days(today: LocalDate, first: LocalDate): List<Pair<String, LocalDate>> = buildList {
        for (years in 1..ChronoUnit.YEARS.between(first, today).toInt()) {
            val then = today.minusYears(years.toLong())
            // 29 February comes back only in leap years, not as the 28th.
            if (then.dayOfMonth == today.dayOfMonth) add((if (years == 1) "A year ago" else "$years years ago") to then)
        }
        for ((months, said) in listOf(6L to "Six months ago", 1L to "A month ago")) {
            val then = today.minusMonths(months)
            if (then.dayOfMonth == today.dayOfMonth && !then.isBefore(first)) add(said to then)
        }
    }

    /** What to show of one day, or null if there is nothing fit to show. */
    fun of(ago: String, day: LocalDate, moments: List<Moment>, answered: Triple<String, String, String>? = null): LookBack? {
        val texts = moments.filter { it.text != null }
        val hard = texts.count { isSore(it.text!!) }
        // A quarrel, or a bad day: leave it be, its photos too.
        if (hard >= 3 || hard > 0 && hard * 4 >= texts.size) return null
        val words = texts.filter { fits(it.text!!) }
            .sortedWith(compareByDescending<Moment> { warmth(it.text!!) }.thenByDescending { it.text!!.length })
            .take(WORDS).sortedBy { it.at }
        val photos = moments.filter { it.photo != null }
        if (words.isEmpty() && photos.isEmpty() && answered == null) return null
        return LookBack(ago, day, words, photos, answered?.first, answered?.second, answered?.third)
    }

    private fun isSore(text: String) = "SOS" in text || "THREAT" in text || Insights.feelings(text).keys.any { it in sore }

    private fun fits(text: String) = text.length in SHORTEST..LONGEST && "://" !in text && !isSore(text) && text.any { it.isLetter() }

    private fun warmth(text: String): Double = Insights.feelings(text).entries.sumOf { (feeling, times) -> feeling.weight * times }
}

/** The next day to look forward to. */
data class Coming(val title: String, val date: LocalDate, val days: Long)

/** The nearest of your dates that is still ahead (or today), yearly ones included; null if none is within [within] days. */
fun coming(dates: List<Triple<String, LocalDate, Boolean>>, today: LocalDate, within: Long = 60): Coming? = dates.mapNotNull { (title, date, yearly) ->
    var next = date
    if (yearly) {
        next = date.withYear(today.year)
        if (next.isBefore(today)) next = date.withYear(today.year + 1)
    }
    val days = ChronoUnit.DAYS.between(today, next)
    if (days in 0..within) Coming(title, next, days) else null
}.minByOrNull { it.days }

/**
 * What Mochi says about your rituals. Written by hand and always about the day itself, never about what either of you
 * wrote: so it needs no model, works on every phone, and is the same on both.
 */
object MochiRituals {
    fun onComing(coming: Coming): String = when (coming.days) {
        0L -> "It's today! I've been hopping since breakfast."
        1L -> "Only one more sleep!"
        in 2..7 -> "${coming.days} sleeps. I'm counting on my toes."
        in 8..20 -> "I'm already picking what to wear."
        else -> "Far away, but I've put it in my burrow calendar."
    }

    fun onLookBack(back: LookBack): String {
        val lines = when {
            back.photos.isNotEmpty() -> listOf("I kept these in my burrow for you.", "Look at you two!", "I like this one. Can we stay here a minute?")
            back.question != null -> listOf("You both answered this one, remember?", "Same question, older hearts.")
            else -> listOf("I found this in the soft grass.", "You two said this. I remember.", "Old words, still warm.")
        }
        return lines[Math.floorMod(back.day.toEpochDay(), lines.size.toLong()).toInt()]
    }

    /** Before anyone has answered, and once one of you has. */
    fun onQuestion(mine: Boolean, theirs: Boolean): String = when {
        mine && theirs -> "I answered too. Come and see!"
        mine -> "Now I'm guarding your answer. No peeking for anyone."
        theirs -> "Psst, there's an answer waiting for you."
        else -> "I already know mine."
    }
}
