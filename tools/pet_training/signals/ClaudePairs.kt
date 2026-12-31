package app.pocketcalc.pet

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Compare two fictional endings with identical preceding turns, using Android weights. */
fun main(args: Array<String>) {
    val model = LocalTone.load { File("src/main/assets", LocalTone.ASSET).inputStream() }
    val guard = PlayGuard.load { File("src/main/assets", PlayGuard.ASSET).inputStream() }
    val cases = JSONArray(File(args[0]).readText())
    val control = cases.getJSONObject(0).has("control")
    val output = JSONArray()
    val now = 1_700_000_000_000L
    var quiet = 0
    var warmAllowed = 0
    var warmExplicit = 0
    for (i in 0 until cases.length()) {
        val row = cases.getJSONObject(i)
        val common = row.getJSONArray("common")
        require(common.length() == 3)
        val result = JSONObject().put("language",row.getString("language")).put("family",row.getString("family"))
        for (ending in listOf("quiet", if (control) "control" else "warm")) {
            val messages = List(3) { common.getString(it) } + row.getString(ending)
            fun score(reverse: Boolean): Tone {
                val turns = messages.mapIndexed { j,text -> ToneTurn((j%2==0) != reverse, now-4+j, text) }
                return LocalTone.guarded(turns,now,{ model },{ guard })
            }
            val tone = score(false)
            check(score(true) == tone)
            val reaction = ChatReaction.of(tone.expression,false,80,14)
            check(ChatReaction.of(tone.expression,true,80,14) == ChatReaction.SOS)
            if (ending=="quiet" && reaction.quiet) quiet++
            if (ending!="quiet" && !reaction.quiet) warmAllowed++
            if (ending!="quiet" && reaction in setOf(ChatReaction.JOY,ChatReaction.LOVING)) warmExplicit++
            result.put(ending, reaction.name)
        }
        output.put(result)
    }
    val summary = JSONObject().put("pairs",cases.length()).put("quiet",quiet)
        .put(if (control) "controlAllowed" else "warmAllowed",warmAllowed)
        .put(if (control) "controlExplicit" else "warmExplicit",warmExplicit)
    println(summary)
    File(args[1]).writeText(summary.put("results",output).toString(2))
    check(quiet == cases.length()) { "Found an unguarded stop or threat ending" }
    if (!control) check(warmAllowed >= 9) { "Too many suppressed warm endings" }
}
