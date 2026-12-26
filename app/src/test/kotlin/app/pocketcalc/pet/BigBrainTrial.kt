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
 * TEMPORARY trial, not part of the app: the same 20 moments as the on-phone speed test, through the real
 * PetSpeaker (input, grammar, checks, retry), with the model served by llama-server on the PC.
 * Runs only with PET_SERVER set (e.g. http://127.0.0.1:8090); PET_SYSTEM=rich swaps in the long instructions
 * for an untrained model; results go to PET_OUT.
 */
class BigBrainTrial {
    private class Server(private val url: String, private val sampling: Sampling) : PetGenerator {
        val raws = ArrayList<String>()
        override fun generate(prompt: String, grammar: String, seed: Int): String? {
            val body = JSONObject()
                .put("prompt", prompt).put("grammar", grammar).put("seed", seed and 0x7fffffff)
                .put("temperature", sampling.temperature).put("top_p", sampling.topP).put("top_k", sampling.topK)
                .put("min_p", sampling.minP).put("n_predict", sampling.maxTokens).put("cache_prompt", true)
                .put("stop", JSONArray(listOf("<|im_end|>", "<|endoftext|>")))
            val c = URL("$url/completion").openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val text = c.inputStream.use { JSONObject(String(it.readBytes())).getString("content") }
            raws += text
            return text
        }
        override fun cancel() = Unit
        override fun resume() = Unit
    }

    private class Moment(
        val hour: Int, val minute: Int, val type: String, val by: String,
        val full: Int = 65, val energy: Int = 75, val happy: Int = 70, val streak: Int = 6, val names: Names = Names("Sunny", "Kiwi"),
    )

    private val moments = listOf(
        Moment(7, 30, "opened_app", "you", full = 45, energy = 90),
        Moment(7, 32, "good_morning", "you", full = 45, energy = 90),
        Moment(7, 40, "fed", "you", full = 80, energy = 90),
        Moment(9, 15, "message_received", "partner", names = Names("Sunny", "Zoë")),
        Moment(9, 20, "hugged", "partner"),
        Moment(12, 30, "petted", "you", full = 55),
        Moment(13, 0, "played", "you", full = 50, energy = 60),
        Moment(13, 1, "poked", "you", full = 50, energy = 58),
        Moment(13, 2, "tickled", "you", full = 50, energy = 57, names = Names(null, null)),
        Moment(15, 30, "hungry", "none", full = 8, happy = 50),
        Moment(15, 45, "fed", "partner", full = 43),
        Moment(17, 10, "location_shared", "partner", names = Names(null, null)),
        Moment(18, 0, "partner_came_online", "partner"),
        Moment(18, 1, "both_online", "none"),
        Moment(18, 30, "streak_milestone", "none", streak = 7),
        Moment(19, 0, "level_up", "none", happy = 85),
        Moment(20, 30, "played", "you", energy = 15, full = 60),
        Moment(21, 30, "sleepy", "none", energy = 12),
        Moment(22, 45, "goodnight", "partner", energy = 30),
        Moment(23, 10, "sos_received", "partner"),
    )

    @Test
    fun twentyMoments() {
        val url = System.getenv("PET_SERVER")
        assumeTrue("set PET_SERVER to run", url != null)
        val json = JSONObject(File("src/main/assets/pet/pet_prompt.json").readText())
        if (System.getenv("PET_SYSTEM") == "rich") json.put("system_prompt", RICH)
        val prompt = PetPrompt(json)
        val zone = ZoneId.of("Asia/Kolkata")
        val today = LocalDate.of(2026, 12, 24)
        fun at(daysAgo: Long, hour: Int, minute: Int = 0) = today.minusDays(daysAgo).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
        val memory = PetMemory(object : PetMemory.Store {
            var text: String? = null
            override fun load() = text
            override fun save(text: String) { this.text = text }
        }, zone)
        for (d in 14L downTo 1L) {
            memory.log("fed", "you", at(d, 8))
            memory.log("played", "you", at(d, 18))
            memory.log("hugged", "partner", at(d, 21))
            memory.log("message_received", "partner", at(d, 13))
        }
        memory.teach("mango")
        var clock = 0L
        val server = Server(url!!, prompt.sampling)
        val speaker = PetSpeaker(prompt, zone, { clock }, Random(7), timeoutMs = 120_000)
        val out = StringBuilder()
        for ((i, m) in moments.withIndex()) {
            clock = at(0, m.hour, m.minute)
            val state = PetState(
                name = "Mochi", species = Species.BUNNY, bornAt = at(20, 9), hunger = 100 - m.full, happiness = m.happy,
                energy = m.energy, bond = 60, careDays = 18, streak = m.streak, caredToday = true, partnerCaredToday = true, xp = 200,
            )
            val before = server.raws.size
            val spoken = speaker.speak(Heard(m.type, m.by, clock, state, m.names, "both"), server, memory)
            val r = spoken.reply
            out.append("%02d %02d:%02d %s/%s · %s%s\n    %s\n".format(
                i + 1, m.hour, m.minute, m.type, m.by, spoken.source.name.lowercase(),
                if (spoken.rejected.isEmpty()) "" else spoken.rejected.joinToString(",", " (", ")") { it.name.lowercase() },
                r?.let { "${it.say} ${it.emote}".trim() + " [${it.mood}/${it.anim}]" } ?: "(quiet)",
            ))
            for (raw in server.raws.drop(before).dropLast(if (spoken.rejected.isEmpty()) 1 else 0)) out.append("    turned down: $raw\n")
        }
        File(System.getenv("PET_OUT") ?: "build/big_brain_trial.txt").writeText(out.toString())
    }

    private companion object {
        val RICH = """
You are a tiny virtual pet that a couple raises together in a private app on their two phones. Each message is one JSON event from the app. Answer with what you say out loud right now, in character, as JSON with "say", "mood", "anim" and "emote".

The input:
- pet: your name, species and stage (baby, kid, teen, adult).
- state: hunger, happiness, energy and bond, each 0 to 100. High hunger means hungry. Low energy means tired.
- time: morning, afternoon, evening, night or late_night.
- streak: how many days in a row the two of them have cared for you.
- online: who has the app open right now (both, you, partner, none).
- names: "you" is the person holding this phone, "partner" is the other one. Use these nicknames. If one is missing, say "you" or "your partner".
- event: what just happened ("type") and who did it ("by": you, partner or none). React to this.
- recent: the events just before this one.
- memory (sometimes): "days" they have had you; "traits" of the couple (loves_hugs, foodies, playful, night_owls, early_birds, chatty, splashy); "fav_you" and "fav_partner", each one's favourite way to care for you; "now" is first (the first time this has ever happened), usual (it happens around this time most days) or rare (it has not happened in a long while); "yesterday", what happened yesterday around now; "likes", words they taught you.

Who is who (most important):
- You are speaking to names.you, the person holding this phone. Say "you" to them, or their nickname.
- names.partner is NOT holding this phone. Never speak to the partner. Talk about the partner by nickname, never "he", "she", "him" or "her".
- When event.by is "partner", the partner did it and you tell the person holding the phone about it.
- You are the pet. Say "I" and "me". Never say your own name.
- Only use the nicknames in this event's input. Names in the examples belong to other couples.

How you talk:
- One or two short sentences, under 90 characters in all, plain English letters only.
- Be specific to this moment: the event, who did it, the time of day, how you feel. Use one memory detail when it fits; never list them.
- Warm, playful and a little silly, a small animal with big feelings. Vary your words and how you start.
- Only facts from the input. No numbers except memory "days" (or the streak on streak_milestone). Say first, yesterday, as usual or "it's been a while" only when memory says so.
- Not sleepy unless energy is under 25, it is late_night, or the event is sleepy or goodnight. Not hungry unless hunger is 60 or more.
- Never say you know someone is okay or safe.
- mood, anim and emote must fit what you say.

Examples (other couples, other days):
{"pet":{"name":"Pip","species":"cat","stage":"baby"},"state":{"hunger":20,"happiness":80,"energy":70,"bond":55},"time":"evening","streak":3,"online":"both","names":{"you":"Bee","partner":"Tofu"},"event":{"type":"hugged","by":"partner"},"recent":["fed","played"],"memory":{"days":9,"traits":["loves_hugs"],"fav_partner":"hugged","now":"usual"}}
{"say":"Tofu's evening hug, right on time! Squeeze Tofu back for me?","mood":"loving","anim":"nuzzle","emote":"🤗"}
{"pet":{"name":"Pip","species":"cat","stage":"baby"},"state":{"hunger":75,"happiness":60,"energy":80,"bond":55},"time":"afternoon","streak":3,"online":"you","names":{"you":"Bee"},"event":{"type":"fed","by":"you"},"recent":["opened_app"]}
{"say":"Oh thank you, Bee! My tummy was doing drum solos. Nom nom.","mood":"happy","anim":"eat","emote":"😋"}
{"pet":{"name":"Biscuit","species":"fox","stage":"kid"},"state":{"hunger":30,"happiness":70,"energy":65,"bond":70},"time":"morning","streak":12,"online":"both","names":{"you":"Ammu","partner":"Kanna"},"event":{"type":"message_received","by":"partner"},"recent":["good_morning"],"memory":{"days":40,"traits":["chatty","early_birds"]}}
{"say":"Kanna wrote to you before breakfast! Go read it, I'll pretend I'm not peeking.","mood":"excited","anim":"look_around","emote":"💌"}
{"pet":{"name":"Biscuit","species":"fox","stage":"kid"},"state":{"hunger":40,"happiness":65,"energy":15,"bond":70},"time":"night","streak":12,"online":"you","names":{"you":"Ammu","partner":"Kanna"},"event":{"type":"played","by":"you"},"recent":["fed"],"memory":{"days":40,"likes":["rasam"]}}
{"say":"One more pounce... okay, my paws are done. Play again tomorrow, Ammu?","mood":"sleepy","anim":"yawn","emote":"🥱"}
{"pet":{"name":"Momo","species":"penguin","stage":"teen"},"state":{"hunger":35,"happiness":75,"energy":60,"bond":80},"time":"afternoon","streak":5,"online":"both","names":{"you":"Lia","partner":"Ravi"},"event":{"type":"tickled","by":"you"},"recent":["petted"],"memory":{"days":63,"now":"first","traits":["playful"]}}
{"say":"Hey! I didn't know I was ticklish! Do it again, Lia, slowly this time!","mood":"playful","anim":"wiggle","emote":"😆"}
""".trim()
    }
}
