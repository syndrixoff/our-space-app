package app.pocketcalc.pet

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PetWhimsTest {
    // Rare moments

    @Test
    fun aRareMomentIsAboutOneInThirtyInteractions() {
        val whims = PetWhims(Random(1))
        val moments = (0 until 30_000).mapNotNull { whims.rareMoment() }
        assertTrue("${moments.size} in 30000", moments.size in 850..1_150)
        assertEquals("all six turn up", Rare.entries.toSet(), moments.toSet())
    }

    @Test
    fun neverTheSameRareMomentTwiceInARow() {
        val whims = PetWhims(Random(2))
        val moments = (0 until 60_000).mapNotNull { whims.rareMoment() }
        for (i in 1 until moments.size) assertNotEquals("moment $i", moments[i - 1], moments[i])
    }

    // Talking

    @Test
    fun sheTalksOnAboutOneTouchInThree() {
        val whims = PetWhims(Random(3))
        val spoke = (0 until 9_000).count { whims.speaks(Prompted.TOUCH) }
        assertTrue("$spoke of 9000", spoke in 2_700..3_300)
    }

    @Test
    fun partnerEventsFirstsMilestonesAndSosAlwaysGetAWord() {
        val whims = PetWhims(Random(4))
        for (why in listOf(Prompted.PARTNER, Prompted.FIRST, Prompted.MILESTONE, Prompted.SOS)) {
            assertTrue(why.name, (0 until 1_000).all { whims.speaks(why) })
        }
    }

    // Her own life

    private fun mostOften(hour: Int, energy: Int, mood: Mood): Idle {
        val whims = PetWhims(Random(5))
        return (0 until 4_000).map { whims.idle(hour, energy, mood) }.groupingBy { it }.eachCount().maxBy { it.value }.key
    }

    @Test
    fun idleActivitiesSuitTheHourEnergyAndMood() {
        assertEquals(Idle.NAP, mostOften(hour = 1, energy = 20, mood = Mood.SLEEPY))
        assertEquals(Idle.SNACK_HUNT, mostOften(hour = 15, energy = 60, mood = Mood.HUNGRY))
        assertEquals(Idle.HOP_ABOUT, mostOften(hour = 14, energy = 90, mood = Mood.PLAYFUL))
        assertEquals(Idle.STRETCH, mostOften(hour = 8, energy = 50, mood = Mood.CALM))
    }

    @Test
    fun allEightActivitiesCanHappen() {
        val whims = PetWhims(Random(6))
        val seen = HashSet<Idle>()
        for (hour in 0 until 24) for (mood in Mood.entries) for (energy in listOf(10, 50, 90)) repeat(20) { seen += whims.idle(hour, energy, mood) }
        assertEquals(Idle.entries.toSet(), seen)
    }

    @Test
    fun sheKeepsAtItForTwoToFourMinutes() {
        val whims = PetWhims(Random(7))
        repeat(1_000) { assertTrue(whims.idleMillis() in 120_000L..240_000L) }
    }

    // In her body

    private fun BunnyMotion.run(seconds: Float) = repeat((seconds * 60).toInt()) { advance(1f / 60) }

    @Test
    fun sheDoesHerOwnThingAndATouchQuietsItForAWhile() {
        val m = BunnyMotion(Random(8))
        m.startIdle(Idle.NAP)
        m.run(1.5f)
        assertTrue("nodding off (${m.actingValue(Ch.HEAD_NOD)})", m.actingValue(Ch.HEAD_NOD) > 10f)
        assertEquals(BunnyFace.SLEEPY, m.pose.face)
        m.poke(BunnyPart.HEAD, 0f)
        m.run(1f)
        assertTrue("woken by the touch (${m.actingValue(Ch.HEAD_NOD)})", abs(m.actingValue(Ch.HEAD_NOD)) < 2f)
        m.run(BunnyMotion.IDLE_PAUSE)
        assertTrue("back to her nap when left alone", m.actingValue(Ch.HEAD_NOD) > 10f)
    }

    @Test
    fun aMoveTakesOverFromHerActivityAndSheGoesBackAfter() {
        val m = BunnyMotion(Random(9))
        m.startIdle(Idle.HUM)
        m.run(1f)
        m.play(Anim.JUMP)
        var high = 0f
        repeat(60) { m.advance(1f / 60); high = maxOf(high, m.pose.lift) }
        assertTrue("the jump took over (${high})", high > 80f)
        m.run(1.7f)
        assertEquals("the jump is over", null, m.playing)
        assertEquals(Idle.HUM, m.idling)
        var swaying = 0f
        repeat(120) { m.advance(1f / 60); swaying = maxOf(swaying, abs(m.actingValue(Ch.TILT))) }
        assertTrue("humming again ($swaying°)", swaying > 3f)
    }

    @Test
    fun noTwoPlaysOfAMoveAreTheSame() {
        val peaks = (0 until 40).map { seed ->
            val m = BunnyMotion(Random(seed))
            m.play(Anim.JUMP)
            var top = 0f
            repeat(60) { m.advance(1f / 60); top = maxOf(top, m.actingValue(Ch.LIFT)) }
            top
        }
        assertTrue("different heights: ${peaks.distinct().size} of 40", peaks.distinct().size > 30)
        assertTrue("but all a jump: ${peaks.min()}..${peaks.max()}", peaks.all { it in 100f..140f })
        assertTrue("some go one way, some the other", (0 until 40).map { seed ->
            val m = BunnyMotion(Random(seed))
            m.play(Anim.WAVE)
            m.run(0.6f)
            m.pose.armRight > m.pose.armLeft
        }.toSet().size == 2)
    }

    @Test
    fun everyRareMomentEndsBackAtRest() {
        for (rare in Rare.entries) {
            val m = BunnyMotion(Random(10))
            m.play(rare)
            assertTrue(m.inRareMoment)
            m.run(BunnyActs.duration(Move.of(rare)) * 1.2f + 2f)
            assertEquals("$rare over", null, m.playing)
            for (channel in 0 until Ch.COUNT) assertEquals("$rare channel $channel", 0f, m.actingValue(channel), 0.001f)
            assertEquals("$rare facing us", 1f, m.pose.spinX, 0.001f)
        }
    }

    @Test
    fun theBackflipTurnsAllTheWayAroundHerMiddle() {
        val m = BunnyMotion(Random(11))
        m.play(Rare.BACKFLIP)
        var most = 0f
        repeat(90) { m.advance(1f / 60); most = maxOf(most, abs(m.pose.flip)) }
        assertTrue("a whole turn (${most}°)", most > 300f)
    }

    @Test
    fun moveNamesLineUpWithTheModelsAnimations() {
        for (anim in Anim.entries) assertEquals(anim.name, Move.of(anim).name)
        for (rare in Rare.entries) assertEquals(rare.name, Move.of(rare).name)
    }
}
