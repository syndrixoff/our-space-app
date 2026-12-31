package app.pocketcalc.disguise

import android.content.Context
import java.time.LocalTime
import kotlin.random.Random

/** Parts of the day, each with its own lines. */
enum class DayPart {
    MORNING, AFTERNOON, EVENING;

    companion object {
        fun at(hour: Int) = when (hour) {
            in 5..11 -> MORNING
            in 12..16 -> AFTERNOON
            else -> EVENING
        }
    }
}

/**
 * What the alert says when a message arrives: a line the disguise itself could push, never a word of the message or who
 * sent it. Every disguise has its own queue for each [DayPart], in a random order; a line comes back only after all the
 * others have been used.
 */
object Hints {
    // Beside the app's other small settings. Only line numbers are kept.
    private const val PREFS = "settings"

    @Synchronized
    fun next(context: Context, disguise: Disguise, hour: Int = LocalTime.now().hour): String {
        val part = DayPart.at(hour)
        val lines = lines(disguise, part)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "tips_${disguise.ordinal}_${part.ordinal}"
        val (line, queue) = draw(prefs.getString(key, null), lines.size)
        prefs.edit().putString(key, queue).apply()
        return lines[line]
    }

    /**
     * The next line's number from the [saved] queue, and the queue to save: the numbers still to come, then "|" and the one
     * just used. An empty or unreadable queue is shuffled anew, never starting with the line used last.
     */
    internal fun draw(saved: String?, size: Int, random: Random = Random.Default): Pair<Int, String> {
        val (left, last) = saved.orEmpty().split('|').let { it[0] to it.getOrNull(1)?.toIntOrNull() }
        val waiting = left.split(',').mapNotNull { it.toIntOrNull() }.filter { it in 0 until size }.distinct().ifEmpty {
            val fresh = (0 until size).shuffled(random)
            if (size > 1 && fresh.first() == last) fresh.drop(1) + fresh.first() else fresh
        }
        return waiting.first() to waiting.drop(1).joinToString(",") + "|" + waiting.first()
    }

    /** What the alert says while the partner calls: more pressing than the others, but still the disguise talking. */
    fun ringing(disguise: Disguise): String = ringingLines(disguise).random()

    internal fun ringingLines(disguise: Disguise): List<String> = when (disguise) {
        Disguise.CALCULATOR -> listOf("Quick, before you lose count!", "Your answer is ready. Tap to see it.", "One sum can't wait.")
        Disguise.NOTES -> listOf("Reminder: this one can't wait.", "Something on your list is due now.", "It's time. Open your note.")
        Disguise.SATELLA -> listOf("Something bright is passing right now.", "Look up! This view won't last.", "A comet is close. Catch it now.")
    }

    /** What the alert says for as long as a call lasts. */
    fun during(disguise: Disguise): String = when (disguise) {
        Disguise.CALCULATOR -> "Still working it out"
        Disguise.NOTES -> "Note open"
        Disguise.SATELLA -> "Following a planet"
    }

    internal fun lines(disguise: Disguise, part: DayPart): List<String> = when (disguise) {
        Disguise.CALCULATOR -> when (part) {
            DayPart.MORNING -> listOf(
                "Miss me? Your numbers do.", "Good morning! Ready to count on me?", "Coffee + calculator = a good start.",
                "New day, clean display.", "Splitting breakfast? I'm quick.", "Your day adds up better with me.",
            )
            DayPart.AFTERNOON -> listOf(
                "Miss me? It's been a few sums.", "Splitting the lunch bill? Tap me.", "Halfway through the day. That's 50%.",
                "Tip: % gives you a percentage.", "Got a minute? Let's work something out.", "Something doesn't add up without you.",
            )
            DayPart.EVENING -> listOf(
                "Miss me? One last sum before bed?", "How did today add up?", "Dinner for two? I'll split it.",
                "Your calculator is feeling a little empty.", "Still awake? So are your numbers.", "Time to total up the day.",
            )
        }
        Disguise.NOTES -> when (part) {
            DayPart.MORNING -> listOf(
                "Miss me? Today's page is blank.", "Good morning! What's on your list?", "Write it down before you forget.",
                "A fresh page is waiting.", "Three things to do today?", "Had a dream worth keeping?",
            )
            DayPart.AFTERNOON -> listOf(
                "Miss me? Your notes do.", "Got an idea? Jot it down.", "Time to check your list.",
                "Shopping later? Start a list.", "You left a thought unfinished.", "A quick note now saves time later.",
            )
            DayPart.EVENING -> listOf(
                "Miss me? Tell me about today.", "Anything to remember for tomorrow?", "One line about today?",
                "Clear your head: write it down.", "Tomorrow's list won't write itself.", "Your notebook is still open.",
            )
        }
        Disguise.SATELLA -> when (part) {
            DayPart.MORNING -> listOf(
                "Miss me? The planets kept moving.", "Good morning from 150 million km away.", "The Sun is up. Come and see it closer.",
                "Mercury is having a fast day.", "Where is Mars this morning?", "A new day on Earth. Jupiter has had two.",
            )
            DayPart.AFTERNOON -> listOf(
                "Miss me? Saturn saved you a ring.", "Take a short trip to Neptune.", "Sunlight took 8 minutes to reach you.",
                "Venus is hotter than your lunch.", "Got a minute? Cross the solar system.", "Something is passing by Jupiter.",
            )
            DayPart.EVENING -> listOf(
                "Miss me? The sky is waiting.", "Look up tonight, then look in here.", "Which planet will you visit tonight?",
                "The Moon says hello.", "Quiet night out by Saturn.", "One more orbit before bed?",
            )
        }
    }
}
