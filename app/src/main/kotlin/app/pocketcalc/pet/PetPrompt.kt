package app.pocketcalc.pet

import android.content.Context
import org.json.JSONObject

/** pet_prompt.json, bundled in assets: what the model is told and how it samples, and the lines that need no model. */
class PetPrompt(json: JSONObject) {
    val system: String = json.getString("system_prompt")
    val grammar: String = json.getString("grammar_gbnf")
    val sampling: Sampling = json.getJSONObject("generation").let { g ->
        check(g.getDouble("repeat_penalty") == 1.0) { "repeat_penalty isn't supported" }
        Sampling(
            temperature = g.getDouble("temperature").toFloat(),
            topP = g.getDouble("top_p").toFloat(),
            topK = g.getInt("top_k"),
            minP = g.getDouble("min_p").toFloat(),
            maxTokens = g.getInt("max_tokens"),
            contextSize = g.getInt("context"),
        )
    }
    val events: List<String> = json.getJSONObject("enums").strings("event_type")

    /** sos_sent / sos_received → lines. */
    val sos: Map<String, List<String>> = json.getJSONObject("sos_lines").let { s -> PetBrain.SOS.associateWith { s.strings(it) } }
    val sosMood: String = json.getJSONObject("sos_lines").getString("mood")
    val sosAnim: String = json.getJSONObject("sos_lines").getString("anim")

    /** "event_type/by" → lines, still with their placeholders and * marks. */
    val fallback: Map<String, List<String>> = json.getJSONObject("fallback_lines").let { f ->
        f.keys().asSequence().filter { it != "note" }.associateWith { f.strings(it) }
    }

    companion object {
        fun load(context: Context): PetPrompt =
            PetPrompt(JSONObject(context.assets.open("pet/pet_prompt.json").bufferedReader().use { it.readText() }))

        private fun JSONObject.strings(key: String): List<String> = getJSONArray(key).let { a -> (0 until a.length()).map { a.getString(it) } }
    }
}
