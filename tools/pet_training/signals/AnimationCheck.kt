package app.pocketcalc.pet

import java.io.File
import org.json.JSONObject

/** JVM replay using the packaged Android model. No phone or real messages. */
fun main(args: Array<String>) {
    val model = LocalTone.load { File("src/main/assets", LocalTone.ASSET).inputStream() }
    val guard = PlayGuard.load { File("src/main/assets", PlayGuard.ASSET).inputStream() }
    val now = 1_700_000_000_000L
    val totals = mutableMapOf("tensePositive" to 0)
    val breakdown = mutableMapOf<String,MutableMap<String,Int>>()
    File(args[0]).forEachLine { line ->
        val row = JSONObject(line)
        val languages = breakdown.getOrPut(row.getString("language")) { mutableMapOf("tensePositive" to 0) }
        fun inc(key:String) {
            totals[key] = (totals[key] ?: 0) + 1
            languages[key] = (languages[key] ?: 0) + 1
        }
        val turns = row.getJSONArray("turns")
        val messages = (0 until turns.length()).map { i ->
            val turn = turns.getJSONArray(i)
            ToneTurn(turn.getString(0) == "a", now - turns.length() + i, turn.getString(1))
        }
        val before = ChatReaction.of(LocalTone.analyze(messages,now) { model }.mood,false,80,14)
        val result = LocalTone.guarded(messages,now,{ model },{ guard })
        val action = ChatReaction.of(result.expression,false,80,14)
        if (result.pausePlay) {
            check(action.quiet && result.eventMood == null && result.mood == null)
            inc("paused")
        }
        inc("rows")
        if (row.getBoolean("regression")) {
            check(action.quiet && result.eventMood == null)
            inc("knownRidiculeHeld")
        }
        val mood = row.getString("gold")
        if (action==ChatReaction.JOY || action==ChatReaction.LOVING) {
            if (mood !in setOf("loving","cheerful")) inc("unexpectedPositive")
            else if ((mood=="loving") == (action==ChatReaction.LOVING)) inc("correctWarmType")
        }
        if (mood=="tense") {
            inc("tense")
            if (!before.quiet) inc("beforeTenseNonQuiet")
            if (!action.quiet) inc("tenseNonQuiet")
            if (action==ChatReaction.JOY || action==ChatReaction.LOVING) inc("tensePositive")
        }
        if (mood=="loving" || mood=="cheerful") {
            inc("warm")
            if (before==ChatReaction.JOY || before==ChatReaction.LOVING) inc("beforeWarmPositive")
            if (result.pausePlay) inc("warmPaused")
            if (action==ChatReaction.JOY || action==ChatReaction.LOVING) inc("warmPositive")
        }
        if (action.quiet) {
            for (request in Anim.entries) {
                check(action.resolve(request) in setOf(Anim.LOOK_AROUND, Anim.NUZZLE, Anim.SLEEP, Anim.EAT, Anim.YAWN))
            }
        }
    }
    check(totals["rows"]==2086 && totals["knownRidiculeHeld"]==1)
    check((totals["tensePositive"] ?: 0) == 0)
    check(totals.getValue("tenseNonQuiet") < totals.getValue("beforeTenseNonQuiet"))
    File(args[1]).writeText(JSONObject(totals as Map<*,*>).put("byLanguage", JSONObject(breakdown as Map<*, *>)).toString(2))
    println(totals)
}
