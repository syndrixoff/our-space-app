package app.pocketcalc.pet

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The pets you can adopt. Names and ids match the pet brain's input format. */
enum class Species(val id: String, val title: String) {
    CAT("cat", "Cat"),
    BUNNY("bunny", "Bunny"),
    BEAR("bear", "Bear cub"),
    PENGUIN("penguin", "Penguin"),
    FOX("fox", "Fox"),
    DUCKLING("duckling", "Duckling");

    companion object {
        fun of(id: String?): Species? = entries.firstOrNull { it.id == id }
    }
}

/** Grows up as it levels up. An active couple reaches Kid in about two days, Teen in a week, Adult in a month. */
enum class Stage(val id: String, val fromLevel: Int, val scale: Float) {
    BABY("baby", 1, 0.8f),
    KID("kid", 4, 0.87f),
    TEEN("teen", 9, 0.94f),
    ADULT("adult", 18, 1f);

    companion object {
        fun forLevel(level: Int): Stage = entries.last { level >= it.fromLevel }
    }
}

/** Today's three goals, shared: completing all of them gives a bonus. */
data class DailyGoals(val fed: Boolean, val played: Boolean, val both: Boolean) {
    val done: Int get() = listOf(fed, played, both).count { it }
    val all: Boolean get() = done == 3
}

/** Everything either of you can do that changes the pet. Each one is shared with the partner. */
enum class Care(val id: String) {
    ADOPT("adopt"),
    FEED("feed"),
    PLAY("play"),
    HUG("hug"),
    PET("pet"),
    RENAME("rename");

    companion object {
        fun of(id: String?): Care? = entries.firstOrNull { it.id == id }
    }
}

data class PetEvent(
    val id: String,
    val at: Long,
    val byMe: Boolean,
    val care: Care,
    val species: Species? = null,
    val name: String? = null,
)

/** Same names as the pet brain's moods. */
enum class Mood(val id: String) {
    HAPPY("happy"), EXCITED("excited"), LOVING("loving"), PLAYFUL("playful"), SHY("shy"),
    CALM("calm"), SLEEPY("sleepy"), HUNGRY("hungry"), SAD("sad"), WORRIED("worried"),
}

data class PetState(
    val name: String,
    val species: Species,
    val bornAt: Long,
    /** 0 = full, 100 = starving. */
    val hunger: Int,
    val happiness: Int,
    val energy: Int,
    val bond: Int,
    /** Days on which anyone cared for it: it grows with these. */
    val careDays: Int,
    /** Consecutive days, up to today or yesterday, on which you both cared for it. */
    val streak: Int,
    val caredToday: Boolean,
    val partnerCaredToday: Boolean,
    /** Love points earned together, ever. */
    val xp: Int = 0,
    val goals: DailyGoals = DailyGoals(fed = false, played = false, both = false),
) {
    val level: Int get() = PetLogic.levelFor(xp)
    /** Points into the current level, and how many the level takes. */
    val levelProgress: Pair<Int, Int> get() = (xp - PetLogic.xpForLevel(level)) to (PetLogic.xpForLevel(level + 1) - PetLogic.xpForLevel(level))
    val stage: Stage get() = Stage.forLevel(level)

    fun mood(hour: Int): Mood = when {
        hunger >= 75 -> Mood.HUNGRY
        energy <= 20 || hour in 0..5 -> Mood.SLEEPY
        happiness <= 25 -> Mood.SAD
        bond >= 60 && happiness >= 65 -> Mood.LOVING
        happiness >= 85 -> Mood.HAPPY
        energy >= 80 && happiness >= 60 -> Mood.PLAYFUL
        else -> Mood.CALM
    }
}

/**
 * The pet's state is never stored: both phones replay the same shared events in the same order,
 * so they always agree, and nothing can drift.
 *
 * Needs: time passing makes it hungrier and a little less happy, slowly at night while it sleeps,
 * so a feed morning, afternoon and evening keeps it content. It never dies.
 *
 * Growth: every bit of care earns love points (XP). Repeating the same care within a few minutes
 * counts for less, and each of you can earn at most [DAILY_CAP] a day, so tapping a button all day
 * can't rush it: caring together, every day, does. Three daily goals (fed, played, both of you came
 * by) give a bonus when all are done, and each day of your streak adds a little more.
 */
object PetLogic {
    private const val HOUR = 3_600_000L
    private const val REPEAT_WINDOW_MS = 10 * 60_000L
    const val MAX_NAME = 20
    const val DAILY_CAP = 100
    const val GOALS_BONUS = 40
    private const val STREAK_BONUS = 3
    private const val STREAK_BONUS_DAYS = 10

    private fun xpOf(care: Care): Int = when (care) {
        Care.FEED -> 10
        Care.PLAY -> 12
        Care.HUG -> 12
        Care.PET -> 4
        Care.ADOPT, Care.RENAME -> 0
    }

    /** Total XP needed to reach [level]: 40 for level 2, then 20 more for each level after. */
    fun xpForLevel(level: Int): Int {
        val n = (level - 1).coerceAtLeast(0)
        return 40 * n + 10 * n * (n - 1)
    }

    fun levelFor(xp: Int): Int {
        var level = 1
        while (xpForLevel(level + 1) <= xp) level++
        return level
    }

    fun state(events: List<PetEvent>, now: Long, zone: ZoneId): PetState? {
        val sorted = events.sortedWith(compareBy<PetEvent>({ it.at }, { it.id }))
        // If you both adopted at the same moment, the earlier adoption wins on both phones.
        val adoption = sorted.firstOrNull { it.care == Care.ADOPT && it.species != null } ?: return null
        var name = cleanName(adoption.name) ?: adoption.species!!.title
        var hunger = 20.0
        var happiness = 70.0
        var energy = 80.0
        var bond = 10.0
        var clock = adoption.at
        val lastOfKind = HashMap<Care, Long>()
        val myDays = HashSet<LocalDate>()
        val partnerDays = HashSet<LocalDate>()
        var xp = 0
        val earned = HashMap<Pair<LocalDate, Boolean>, Int>()
        val fedDays = HashSet<LocalDate>()
        val playedDays = HashSet<LocalDate>()
        val bonusDays = HashSet<LocalDate>()
        val togetherDays = HashSet<LocalDate>()

        // Hour by hour, because the pet sleeps at night (23:00 to 07:00) and needs less then.
        fun pass(to: Long) {
            var t = clock
            while (t < to) {
                val step = minOf(to - t, HOUR - Math.floorMod(t, HOUR)).coerceAtLeast(1)
                val hours = step.toDouble() / HOUR
                val hour = Instant.ofEpochMilli(t).atZone(zone).hour
                val night = hour >= 23 || hour < 7
                hunger += (if (night) 1.5 else 5.0) * hours
                happiness -= (if (night) 0.5 else 2.0) * hours
                energy += 10 * hours
                bond -= 0.1 * hours
                t += step
            }
            hunger = hunger.coerceIn(0.0, 100.0)
            happiness = happiness.coerceIn(0.0, 100.0)
            energy = energy.coerceIn(0.0, 100.0)
            bond = bond.coerceIn(0.0, 100.0)
        }

        fun streakEnding(day: LocalDate): Int {
            var count = 0
            var d = day
            while (d in togetherDays) {
                count++
                d = d.minusDays(1)
            }
            return count
        }

        for (event in sorted) {
            if (event.at < adoption.at || event.care == Care.ADOPT) continue
            pass(event.at)
            clock = event.at
            val repeat = lastOfKind[event.care]?.let { event.at - it < REPEAT_WINDOW_MS } == true
            val k = if (repeat) 0.4 else 1.0
            lastOfKind[event.care] = event.at
            when (event.care) {
                Care.FEED -> {
                    hunger -= 35 * k
                    happiness += 4 * k
                }
                Care.PLAY -> {
                    happiness += 14 * k
                    energy -= 15
                    hunger += 6
                }
                Care.HUG -> {
                    happiness += 9 * k
                    bond += 3 * k
                }
                Care.PET -> {
                    happiness += 5 * k
                    bond += 1.5 * k
                }
                Care.RENAME -> name = cleanName(event.name) ?: name
                Care.ADOPT -> Unit
            }
            if (event.care != Care.RENAME) {
                val day = Instant.ofEpochMilli(event.at).atZone(zone).toLocalDate()
                (if (event.byMe) myDays else partnerDays) += day
                val key = day to event.byMe
                val already = earned[key] ?: 0
                val gain = minOf((xpOf(event.care) * k).toInt(), DAILY_CAP - already).coerceAtLeast(0)
                earned[key] = already + gain
                xp += gain
                if (event.care == Care.FEED) fedDays += day
                if (event.care == Care.PLAY) playedDays += day
                // The first time in a day that both of you have come by: a streak bonus.
                if (day in myDays && day in partnerDays && togetherDays.add(day)) {
                    xp += STREAK_BONUS * minOf(streakEnding(day), STREAK_BONUS_DAYS)
                }
                if (day !in bonusDays && day in fedDays && day in playedDays && day in togetherDays) {
                    bonusDays += day
                    xp += GOALS_BONUS
                }
            }
            hunger = hunger.coerceIn(0.0, 100.0)
            happiness = happiness.coerceIn(0.0, 100.0)
            energy = energy.coerceIn(0.0, 100.0)
            bond = bond.coerceIn(0.0, 100.0)
        }
        pass(now)

        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val together = myDays intersect partnerDays
        // A streak still counts until the end of today, so it doesn't break at midnight before anyone's awake.
        var day = if (today in together) today else today.minusDays(1)
        var streak = 0
        while (day in together) {
            streak++
            day = day.minusDays(1)
        }
        return PetState(
            name = name,
            species = adoption.species!!,
            bornAt = adoption.at,
            hunger = hunger.coerceIn(0.0, 100.0).toInt(),
            happiness = happiness.coerceIn(0.0, 100.0).toInt(),
            energy = energy.coerceIn(0.0, 100.0).toInt(),
            bond = bond.coerceIn(0.0, 100.0).toInt(),
            careDays = (myDays union partnerDays).size,
            streak = streak,
            caredToday = today in myDays,
            partnerCaredToday = today in partnerDays,
            xp = xp,
            goals = DailyGoals(fed = today in fedDays, played = today in playedDays, both = today in togetherDays),
        )
    }

    fun cleanName(name: String?): String? =
        name?.filter { !it.isISOControl() }?.trim()?.take(MAX_NAME)?.takeIf { it.isNotEmpty() }
}
