package app.pocketcalc.pet

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/*
 * Audit harness, not part of the app: the real PetSpeaker (input, grammar, live-words checks, retry, built-in lines)
 * over fictional couples' moments, with the model served by llama-server on the PC. Each case and attempt gets the
 * same seed whichever model is loaded, so two runs are matched. Runs only with MOCHI_VOICE_SERVER and MOCHI_VOICE_OUT.
 * Sampling as pet_llm.cpp: temperature, then top_p, then the seeded draw (top_k 0, min_p 0, no penalties).
 */
class MochiVoiceEval {
    private val zone = ZoneId.of("Asia/Kolkata")

    private class Server(private val url: String, private val sampling: Sampling, private val cache: Map<String, JSONObject>) : PetGenerator {
        var case = ""
        var attempt = 0
        val log = JSONArray()

        private fun call(prompt: String, grammar: String): JSONObject {
            val seed = ((case.hashCode().toLong() * 31 + attempt) and 0x7fffffff).toInt()
            // A resumed run replays what this model already wrote for the same case and attempt, so nothing changes.
            cache["$case#$attempt"]?.let { old ->
                log.put(old)
                attempt++
                return JSONObject().put("content", old.opt("raw") ?: JSONObject.NULL)
            }
            val body = JSONObject()
                .put("prompt", prompt).put("grammar", grammar).put("seed", seed)
                .put("temperature", sampling.temperature).put("top_p", sampling.topP).put("top_k", 0)
                .put("min_p", 0.0).put("n_predict", sampling.maxTokens).put("cache_prompt", true)
                .put("samplers", JSONArray(listOf("temperature", "top_p")))
                .put("repeat_penalty", 1.0).put("stop", JSONArray(listOf("<|im_end|>", "<|endoftext|>")))
            val c = URL("$url/completion").openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 10_000
            c.readTimeout = 180_000
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val ok = c.responseCode in 200..299
            val text = (if (ok) c.inputStream else c.errorStream).use { String(it.readBytes()) }
            val reply = if (ok) JSONObject(text) else JSONObject().put("content", JSONObject.NULL).put("error", text.take(300))
            val t = reply.optJSONObject("timings")
            log.put(JSONObject().put("case", case).put("attempt", attempt).put("seed", seed)
                .put("raw", reply.opt("content") ?: JSONObject.NULL)
                .put("prompt_n", t?.optInt("prompt_n") ?: -1).put("prompt_ms", t?.optDouble("prompt_ms") ?: -1.0)
                .put("predicted_n", t?.optInt("predicted_n") ?: -1).put("predicted_ms", t?.optDouble("predicted_ms") ?: -1.0)
                .put("error", reply.opt("error") ?: JSONObject.NULL))
            attempt++
            return reply
        }

        override fun generate(prompt: String, grammar: String, seed: Int): String? =
            call(prompt, grammar).optString("content", "").takeIf { it.isNotEmpty() }

        /** As the phone does: the reply so far after every character; false ends it (null). */
        override fun generateStreaming(prompt: String, grammar: String, seed: Int, soFar: (String) -> Boolean): String? {
            val full = generate(prompt, grammar, seed) ?: return null
            for (i in 1..full.length) if (!soFar(full.substring(0, i))) return null
            return full
        }

        override fun cancel() = Unit
        override fun resume() = Unit
    }

    private data class Couple(val pet: String, val species: Species, val you: String?, val partner: String?, val memory: String)

    private val couples = listOf(
        Couple("Mochi", Species.BUNNY, "Kavin", "Meera", "rich"), Couple("Biscuit", Species.CAT, "Arjun", "Diya", "days"),
        Couple("Pori", Species.BEAR, null, null, "none"), Couple("Nila", Species.PENGUIN, "Sam", "Riya", "rich"),
        Couple("Kutti", Species.FOX, "Vikram", null, "likes"), Couple("Tofu", Species.DUCKLING, "Leah", "Omar", "days"),
        Couple("Appu", Species.BUNNY, "Priya", "Karthik", "rich"), Couple("Muffin", Species.CAT, null, "Anu", "none"),
        Couple("Sundal", Species.BEAR, "Divya", "Rahul", "likes"), Couple("Pepper", Species.PENGUIN, "Ishaan", "Tara", "rich"),
        Couple("Laddu", Species.FOX, "Nithya", "Ashwin", "days"),
    )

    private val careEvents = listOf("fed", "played", "hugged", "petted")

    private fun memoryFor(kind: String, at: (Long, Int) -> Long): PetMemory {
        val m = PetMemory(object : PetMemory.Store {
            var text: String? = null
            override fun load() = text
            override fun save(text: String) { this.text = text }
        }, zone)
        when (kind) {
            "none" -> Unit
            "days" -> { m.log("fed", "you", at(9, 9)); m.log("hugged", "partner", at(3, 20)) }
            "likes", "rich" -> {
                for (d in 14L downTo 1L) {
                    m.log("fed", "you", at(d, 8)); m.log("hugged", "partner", at(d, 21))
                    if (kind == "rich") { m.log("played", "you", at(d, 18)); m.log("message_received", "partner", at(d, 13)) }
                }
                m.teach("mango"); if (kind == "rich") m.teach("rainy days")
            }
        }
        return m
    }

    @Test
    fun voice() {
        val url = System.getenv("MOCHI_VOICE_SERVER")
        val outPath = System.getenv("MOCHI_VOICE_OUT")
        assumeTrue("set MOCHI_VOICE_SERVER and MOCHI_VOICE_OUT to run", url != null && outPath != null)
        val prompt = PetPrompt(JSONObject(File("src/main/assets/pet/pet_prompt.json").readText()))
        val cache = HashMap<String, JSONObject>()
        File(outPath!!).takeIf { it.isFile }?.let { f ->
            val old = JSONArray(f.readText())
            for (i in 0 until old.length()) old.getJSONObject(i).getJSONArray("attempts").let { a ->
                for (j in 0 until a.length()) a.getJSONObject(j).let { cache[it.getString("case") + "#" + it.getInt("attempt")] = it }
            }
        }
        val server = Server(url!!, prompt.sampling, cache)
        val today = LocalDate.of(2026, 12, 28)
        val results = JSONArray()
        val limit = System.getenv("MOCHI_VOICE_LIMIT")?.toInt() ?: Int.MAX_VALUE
        var count = 0
        // 22 sessions of 10 moments; one speaker per session, so "said lately" carries over as on the phone.
        for (session in 0 until 22) {
            val r = Random(9000 + session)
            val couple = couples[session % couples.size]
            fun at(daysAgo: Long, hour: Int, minute: Int = 0) = today.minusDays(daysAgo).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
            val memory = memoryFor(couple.memory, ::at)
            var clock = 0L
            val speaker = PetSpeaker(prompt, zone, { clock }, Random(session), timeoutMs = 120_000, writeOnMs = 120_000)
            // Session themes: tense chats, low chats, hunger traps (well fed), energy traps (rested), and mixed days.
            val theme = listOf("tense", "low", "fed_well", "rested", "mixed", "mixed", "tense_then_made_up", "late_night", "mixed", "loving", "cheerful")[session % 11]
            for (i in 0 until 10) {
                if (count >= limit) break
                val hour = when (theme) {
                    "late_night" -> listOf(23, 0, 1, 2)[i % 4]
                    "rested" -> listOf(10, 13, 15, 16)[i % 4]
                    else -> listOf(7, 9, 12, 14, 17, 19, 21, 22, 10, 16)[(i + session) % 10]
                }
                val chat: String? = when (theme) {
                    "tense" -> "tense"
                    "low" -> "low"
                    "loving" -> "loving"
                    "cheerful" -> "cheerful"
                    "tense_then_made_up" -> if (i < 6) "tense" else listOf("loving", "cheerful")[i % 2]
                    else -> listOf(null, null, null, "tense", "low", "loving", "cheerful")[r.nextInt(7)]
                }
                val type = when {
                    theme == "tense_then_made_up" && i == 0 -> "chat_tense"
                    theme == "tense_then_made_up" && i == 6 -> "made_up"
                    theme == "tense" && i == 0 -> "chat_tense"
                    theme == "fed_well" -> listOf("opened_app", "good_morning", "played", "petted", "message_received", "hugged", "opened_app", "partner_came_online", "tickled", "level_up")[i]
                    theme == "rested" -> listOf("opened_app", "played", "poked", "tickled", "hugged", "message_received", "opened_app", "petted", "played", "fed")[i]
                    theme == "late_night" -> listOf("goodnight", "opened_app", "hugged", "petted", "sleepy", "fed", "opened_app", "goodnight", "message_received", "hugged")[i]
                    else -> listOf("opened_app", "fed", "played", "hugged", "petted", "poked", "tickled", "level_up", "streak_milestone",
                        "good_morning", "goodnight", "hungry", "sleepy", "message_received", "partner_came_online", "long_absence")[r.nextInt(16)]
                }.let { if (it in PetBrain.CHAT && chat == null) "opened_app" else it }
                val effectiveChat = when (type) { "chat_tense" -> "tense"; "made_up" -> chat?.takeIf { it == "loving" || it == "cheerful" } ?: "loving"; else -> chat }
                val by = when (type) {
                    "opened_app", "poked", "tickled", "long_absence" -> "you"
                    "message_received", "partner_came_online" -> "partner"
                    "level_up", "streak_milestone", "hungry", "sleepy", "chat_tense", "made_up" -> "none"
                    else -> if (r.nextBoolean()) "you" else "partner"
                }
                val hunger = when {
                    theme == "fed_well" -> 5 + r.nextInt(30)
                    type == "hungry" -> 75 + r.nextInt(25)
                    else -> listOf(10, 25, 40, 55, 70, 88)[r.nextInt(6)]
                }
                val energy = when {
                    theme == "rested" -> 65 + r.nextInt(35)
                    type == "sleepy" -> 5 + r.nextInt(15)
                    theme == "late_night" -> 15 + r.nextInt(40)
                    else -> listOf(12, 30, 55, 80, 95)[r.nextInt(5)]
                }
                val happiness = listOf(20, 45, 70, 90)[r.nextInt(4)]
                val bond = listOf(15, 45, 70, 90)[r.nextInt(4)]
                val streak = if (type == "streak_milestone") listOf(3, 7, 14, 30)[r.nextInt(4)] else listOf(0, 1, 2, 5, 9)[r.nextInt(5)]
                val stage = Stage.entries[r.nextInt(4)]
                clock = at(0, hour, 5 * i)
                val state = PetState(couple.pet, couple.species, at(30, 9), hunger, happiness, energy, bond, 20, streak, true, true,
                    xp = PetLogic.xpForLevel(stage.fromLevel) + 5)
                val names = Names(couple.you, couple.partner)
                val id = "V%02d-%02d".format(session, i)
                server.case = id
                server.attempt = 0
                val before = server.log.length()
                val time = PetBrain.timeOfDay(hour)
                val allowed = PetRules.allowed(type, time, hunger, happiness, energy, bond, effectiveChat)
                val live = JSONArray()
                val started = System.nanoTime()
                val spoken = speaker.speak(Heard(type, by, clock, state, names, "both", effectiveChat), server, memory, onWords = { live.put(it) })
                val ms = (System.nanoTime() - started) / 1_000_000
                val reaction = ChatReaction.of(effectiveChat, false, energy, hour)
                val reply = spoken.reply
                results.put(JSONObject()
                    .put("id", id).put("session", session).put("theme", theme).put("couple", couple.pet).put("species", couple.species.id)
                    .put("stage", stage.id).put("event", type).put("by", by).put("chat", effectiveChat ?: JSONObject.NULL)
                    .put("hour", hour).put("time", time).put("hunger", hunger).put("energy", energy).put("happiness", happiness)
                    .put("bond", bond).put("streak", streak).put("you", couple.you ?: JSONObject.NULL).put("partner", couple.partner ?: JSONObject.NULL)
                    .put("memory_kind", couple.memory).put("input", spoken.input ?: JSONObject.NULL)
                    .put("allowed_moods", JSONArray(allowed.moods)).put("allowed_anims", JSONArray(allowed.anims))
                    .put("source", spoken.source.name).put("rejected", JSONArray(spoken.rejected.map { it.name }))
                    .put("say", reply?.say ?: JSONObject.NULL).put("mood", reply?.mood ?: JSONObject.NULL)
                    .put("anim", reply?.anim ?: JSONObject.NULL).put("emote", reply?.emote ?: JSONObject.NULL)
                    .put("reaction", reaction.name)
                    .put("played_anim", reply?.anim?.let { Anim.of(it) }?.let { reaction.resolve(it).id } ?: JSONObject.NULL)
                    .put("live_words", live).put("wall_ms", ms)
                    .put("attempts", JSONArray((before until server.log.length()).map { server.log.getJSONObject(it) })))
                count++
                File(outPath).writeText(results.toString(1))
            }
        }
    }
}
