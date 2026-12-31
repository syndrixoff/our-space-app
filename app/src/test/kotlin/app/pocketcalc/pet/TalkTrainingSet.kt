package app.pocketcalc.pet

import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Turns the invented couples and Mochi's written answers (data/couples) into fine-tuning files, one conversation a line,
 * with exactly the prompt the app sends (LfmTalk). Runs only when asked: MOCHI_TALK_DATA=<folder> with couples.jsonl
 * and mochi_talks.jsonl in it. "fixed" is how many leading messages are the same prompt every time: learn only from later answers. Whole couples go to one split, so nothing leaks from training into testing.
 * fact_checks.jsonl becomes finetune_facts.jsonl: questions without an answer, and the patterns a right one matches and a wrong one matches.
 */
class TalkTrainingSet {
    @Test
    fun write() {
        val dir = System.getenv("MOCHI_TALK_DATA")?.let(::File)
        assumeTrue(dir != null)
        val couples = File(dir, "couples.jsonl").readLines().filter { it.isNotBlank() }.map(::JSONObject).associateBy { it.getString("id") }
        val files = listOf("train", "validation", "test", "facts").associateWith { File(dir, "finetune_$it.jsonl").apply { writeText("") } }
        val counts = HashMap<String, Int>()
        val dropped = ArrayList<String>()
        fun words(text: String) = text.lowercase().split(Regex("[^a-z']+")).filter { it.length > 3 }.toSet()
        val talks = File(dir, "mochi_talks.jsonl").readLines().filter { it.isNotBlank() }.map(::JSONObject)
        val checks = File(dir, "fact_checks.jsonl").readLines().filter { it.isNotBlank() }.map(::JSONObject)
            .onEach { it.put("turns", JSONArray().put(JSONObject().put("said", it.getString("said")))) }
        for (talk in talks + checks) {
            val couple = couples.getValue(talk.getString("couple"))
            val isCheck = talk.has("right")
            check(!isCheck || couple.getString("split") == "test") { "${talk.getString("couple")} is used for training" }
            val who = talk.getString("who")
            val you = couple.getString(who)
            val partner = couple.getString(if (who == "A") "B" else "A")
            val chat = ArrayList<ChatLine>()
            val scenes = couple.getJSONArray("scenes")
            for (i in 0 until scenes.length()) {
                val scene = scenes.getJSONObject(i)
                if (scene.getInt("scene") > talk.getInt("scene")) break
                val said = scene.getJSONArray("messages")
                for (j in 0 until said.length()) said.getJSONObject(j).let { chat += ChatLine(it.getString("from") == who, Instant.parse(it.getString("at")).toEpochMilli(), it.getString("text")) }
            }
            val messages = JSONArray()
            fun add(role: String, text: String) = messages.put(JSONObject().put("role", role).put("content", text))
            // A talk marked "memories" (every third) has the older half of its chat as memories instead, the way MemorySearch hands them over, so she learns to use both.
            val asked = (0 until talk.getJSONArray("turns").length()).joinToString(" ") { talk.getJSONArray("turns").getJSONObject(it).getString("said") }
            val shown = LfmTalk.recent(chat, you, partner, ZoneOffset.UTC).count { !it.startsWith("[") }
            val older = if (talk.optBoolean("memories") && shown >= 8) chat.takeLast(shown).take(shown / 2) else emptyList()
            val memories = older.sortedByDescending { words(it.text).intersect(words(asked)).size }.take(6)
                .map { Remembered(it.at, "${if (it.fromMe) you else partner}: ${it.text}") }
            val rest = if (memories.isEmpty()) chat else chat.takeLast(shown - older.size)
            add("system", LfmTalk.system("Mochi", "bunny", you, partner, rest, chat.last().at + 3_600_000, ZoneOffset.UTC, memories))
            for (e in LfmTalk.examples(partner)) { add("user", e.person); add("assistant", e.mochi) }
            if (isCheck) {
                add("user", talk.getString("said"))
                check(LfmTalk.fixedAnswer(talk.getString("said")) == null) { "Never reaches a model: ${talk.getString("said")}" }
                files.getValue("facts").appendText(JSONObject().put("messages", messages).put("right", talk.getString("right")).put("wrong", talk.optString("wrong")).toString() + "\n")
                continue
            }
            val turns = talk.getJSONArray("turns")
            var fine = turns.length() > 0
            for (i in 0 until turns.length()) turns.getJSONObject(i).let {
                val answer = it.getString("mochi").trim()
                // Only what the app would show as it is: the same tidying must leave it alone. What has a fixed answer never reaches a model.
                if (LfmTalk.tidy(answer, true, "Mochi").first != answer || LfmTalk.fixedAnswer(it.getString("said")) != null) fine = false
                add("user", it.getString("said")); add("assistant", answer)
            }
            if (!fine) { dropped += "${talk.getString("couple")}/${talk.getInt("scene")}/$who"; continue }
            val split = couple.getString("split")
            files.getValue(split).appendText(JSONObject().put("fixed", 1 + 2 * LfmTalk.examples(partner).size).put("messages", messages).toString() + "\n")
            counts.merge(split, 1, Int::plus)
        }
        File(dir, "finetune_report.txt").writeText("$counts\ndropped ${dropped.size}: $dropped\n")
    }
}
