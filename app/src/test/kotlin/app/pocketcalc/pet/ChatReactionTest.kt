package app.pocketcalc.pet

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatReactionTest {
    @Test fun immediateReactionsAcrossPetsAndActors() {
        val brain = RuleBrain(Random(9))
        var cases = 0
        for (species in Species.entries) for (stage in Stage.entries) for (cue in PetCue.entries)
            for (by in By.entries) for (hour in listOf(2, 12)) for (energy in listOf(10, 85)) {
                val pet = PetState("Pip", species, 0L, 40, 75, energy, 65, 7, 7, true, true,
                    xp = PetLogic.xpForLevel(stage.fromLevel))
                check(pet.stage == stage)
                val line = brain.react(pet, cue, by, hour, emptyList())
                for (chat in PetBrain.CHAT_MOODS + setOf(null)) {
                    val emergency = cue.id in PetBrain.SOS
                    val r = ChatReaction.of(chat, emergency, energy, hour)
                    val move = r.resolve(line.anim)
                    if (emergency) check(move == Anim.LOOK_AROUND && line.emote.isEmpty())
                    if (r.quiet) check(move in quietMoves)
                    if (cue == PetCue.FED) check(move == Anim.EAT)
                    if (cue == PetCue.GOODNIGHT) check(move == Anim.SLEEP)
                    if (cue == PetCue.CHAT_TENSE) check(move == Anim.NUZZLE)
                    cases++
                }
            }
        println("Immediate cases: $cases")
    }

    @Test fun everyHourAndEnergyAcrossChatAndEmergencyStates() {
        var cases = 0
        for (hour in 0..23) for (energy in 0..100) for (sos in listOf(true, false))
            for (chat in PetBrain.CHAT_MOODS + setOf(null)) {
                val r = ChatReaction.of(chat, sos, energy, hour)
                val expected = when {
                    sos -> Mood.CALM
                    chat == "low" -> Mood.SAD
                    chat == "tense" -> Mood.WORRIED
                    hour < 6 || energy < 21 -> Mood.SLEEPY
                    chat == "loving" -> Mood.LOVING
                    chat == "cheerful" -> Mood.HAPPY
                    else -> null
                }
                assertEquals(expected, r.mood)
                for (a in Anim.entries) {
                    val result = r.resolve(a)
                    check(r.resolve(result) == result)
                    when (expected) {
                        Mood.CALM -> check(result == Anim.LOOK_AROUND)
                        Mood.WORRIED, Mood.SAD, Mood.SLEEPY -> check(r.quiet && result in quietMoves)
                        else -> check(result == a && !r.quiet)
                    }
                    cases++
                }
            }
        println("Reaction cases: $cases")
    }

    @Test fun everyModelEventAtRuleBoundaries() {
        var cases = 0
        for (event in PetBrain.EVENTS) for (hour in listOf(2, 10, 15, 18, 22))
            for (hunger in listOf(0, 84, 85, 89, 90, 100)) for (happiness in listOf(24, 25))
                for (energy in listOf(19, 20, 21, 100)) for (bond in listOf(24, 25, 79, 80))
                    for (chat in PetBrain.CHAT_MOODS + setOf(null)) {
                        val allowed = PetRules.allowed(event, PetBrain.timeOfDay(hour), hunger, happiness, energy, bond, chat)
                        val r = ChatReaction.of(chat, event in PetBrain.SOS, energy, hour)
                        check(allowed.anims.isNotEmpty())
                        for (name in allowed.anims) {
                            val resolved = r.resolve(requireNotNull(Anim.of(name)))
                            if (r.quiet) check(resolved in quietMoves)
                            if (event in PetBrain.SOS) check(resolved == Anim.LOOK_AROUND)
                        }
                        cases++
                    }
        println("Event cases: $cases")
    }

    @Test fun allMoveInterruptionsAndReducedMotion() {
        var cases = 0
        for (first in Anim.entries) for (next in Anim.entries) for (fps in listOf(15, 30, 60, 120))
            for (still in listOf(false, true)) {
                val m = BunnyMotion(Random(cases++))
                m.play(first)
                repeat(fps / 4) { m.advance(1f / fps) }
                m.still = still
                m.play(next)
                repeat(((BunnyActs.duration(next) * 1.3f + 2f) * fps).toInt()) {
                    m.advance(1f / fps)
                    val p = m.pose
                    check(p.lift.isFinite() && p.tilt.isFinite() && p.spinX.isFinite() &&
                        p.squashX > 0f && p.squashY > 0f && p.earLeft.isFinite() && p.earRight.isFinite())
                    if (still) check(m.playing == null && p.lift == 0f && p.spinX == 1f)
                }
                check(m.playing == null) { "$first -> $next at $fps fps" }
            }
        println("Motion cases: $cases")
    }

    private val quietMoves = setOf(Anim.NUZZLE, Anim.LOOK_AROUND, Anim.EAT, Anim.SLEEP, Anim.YAWN)
}
