package app.pocketcalc.pet

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PetLogicTest {
    private val zone: ZoneId = ZoneOffset.ofHoursMinutes(5, 30)
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private var counter = 0
    private fun event(at: Long, care: Care, byMe: Boolean = true, species: Species? = null, name: String? = null) =
        PetEvent("e${counter++}", at, byMe, care, species, name)

    @Test
    fun noPetUntilAdopted() {
        assertNull(PetLogic.state(listOf(event(at(1, 9), Care.FEED)), at(1, 10), zone))
    }

    @Test
    fun bothPhonesAgreeWhateverOrderEventsArrive() {
        val events = listOf(
            event(at(1, 9), Care.ADOPT, species = Species.BUNNY, name = "Mochi"),
            event(at(1, 10), Care.FEED),
            event(at(1, 11), Care.HUG, byMe = false),
            event(at(1, 12), Care.PLAY),
        )
        val forward = PetLogic.state(events, at(1, 13), zone)
        val shuffled = PetLogic.state(events.reversed(), at(1, 13), zone)
        assertEquals(forward, shuffled)
        assertEquals("Mochi", forward!!.name)
        assertEquals(Species.BUNNY, forward.species)
    }

    @Test
    fun earlierAdoptionWins() {
        val state = PetLogic.state(
            listOf(
                event(at(1, 9, 1), Care.ADOPT, byMe = false, species = Species.FOX, name = "Pori"),
                event(at(1, 9, 0), Care.ADOPT, species = Species.CAT, name = "Kutty"),
            ),
            at(1, 10), zone,
        )!!
        assertEquals(Species.CAT, state.species)
        assertEquals("Kutty", state.name)
    }

    @Test
    fun timeMakesItHungryAndFoodHelps() {
        val adopt = event(at(1, 8), Care.ADOPT, species = Species.BEAR)
        val hungry = PetLogic.state(listOf(adopt), at(1, 20), zone)!!
        assertTrue(hungry.hunger >= 75)
        assertEquals(Mood.HUNGRY, hungry.mood(20))
        val fed = PetLogic.state(listOf(adopt, event(at(1, 20), Care.FEED)), at(1, 20), zone)!!
        assertTrue(fed.hunger < hungry.hunger)
    }

    @Test
    fun spammingTheSameCareCountsForLess() {
        val adopt = event(at(1, 8), Care.ADOPT, species = Species.DUCKLING)
        val spaced = PetLogic.state(listOf(adopt, event(at(1, 9), Care.HUG), event(at(1, 10), Care.HUG)), at(1, 10), zone)!!
        val spammed = PetLogic.state(listOf(adopt, event(at(1, 9), Care.HUG), event(at(1, 9, 1), Care.HUG)), at(1, 10), zone)!!
        assertTrue(spaced.bond > spammed.bond)
    }

    @Test
    fun streakCountsDaysYouBothCared() {
        val events = mutableListOf(event(at(1, 8), Care.ADOPT, species = Species.PENGUIN))
        for (day in 2..4) {
            events += event(at(day, 9), Care.FEED)
            events += event(at(day, 21), Care.HUG, byMe = false)
        }
        events += event(at(5, 9), Care.FEED) // only one of you so far today
        val state = PetLogic.state(events, at(5, 12), zone)!!
        assertEquals(3, state.streak)
        assertTrue(state.caredToday)
        assertEquals(false, state.partnerCaredToday)
        assertEquals(4, state.careDays)
        // 3 days of feed (10) + hug (12), streak bonuses 3 + 6 + 9, and today's feed (10).
        assertEquals(3 * 22 + 18 + 10, state.xp)
        assertEquals(2, state.level)
        assertEquals(Stage.BABY, state.stage)
        assertEquals(DailyGoals(fed = true, played = false, both = false), state.goals)
    }

    @Test
    fun levelsNeedMoreEachTime() {
        assertEquals(0, PetLogic.xpForLevel(1))
        assertEquals(40, PetLogic.xpForLevel(2))
        assertEquals(100, PetLogic.xpForLevel(3))
        assertEquals(1, PetLogic.levelFor(39))
        assertEquals(2, PetLogic.levelFor(40))
        assertEquals(3, PetLogic.levelFor(100))
        assertEquals(Stage.KID, Stage.forLevel(4))
        assertEquals(Stage.ADULT, Stage.forLevel(40))
    }

    @Test
    fun allThreeGoalsGiveABonusOnce() {
        val events = listOf(
            event(at(1, 8), Care.ADOPT, species = Species.BUNNY),
            event(at(1, 9), Care.FEED),
            event(at(1, 10), Care.PLAY, byMe = false),
            event(at(1, 18), Care.FEED, byMe = false),
        )
        val state = PetLogic.state(events, at(1, 19), zone)!!
        assertTrue(state.goals.all)
        // 10 + 12 + 10, the first day together (+3) and the goals bonus, counted once.
        assertEquals(10 + 12 + 10 + 3 + PetLogic.GOALS_BONUS, state.xp)
    }

    @Test
    fun tappingAllDayCantRushIt() {
        val events = mutableListOf(event(at(1, 8), Care.ADOPT, species = Species.FOX))
        for (minute in 0 until 600 step 11) events += event(at(1, 9) + minute * 60_000L, Care.HUG)
        val state = PetLogic.state(events, at(1, 20), zone)!!
        assertEquals(PetLogic.DAILY_CAP, state.xp)
    }

    @Test
    fun aNightAloneIsFine() {
        // Fed morning, afternoon and at 22:00, checked at 7:00: asleep, it barely got hungry overnight.
        val events = listOf(
            event(at(1, 8), Care.ADOPT, species = Species.BUNNY),
            event(at(1, 9), Care.FEED), event(at(1, 14), Care.FEED), event(at(1, 22), Care.FEED),
        )
        val morning = PetLogic.state(events, at(2, 7), zone)!!
        assertTrue("hunger ${morning.hunger}", morning.hunger < 50)
    }

    @Test
    fun namesAreCleanedAndCapped() {
        assertEquals("Mochi", PetLogic.cleanName("  Mo\u0000chi "))
        assertEquals(PetLogic.MAX_NAME, PetLogic.cleanName("x".repeat(50))!!.length)
        assertNull(PetLogic.cleanName("   "))
    }
}
