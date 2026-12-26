package app.pocketcalc.pet

import java.io.File
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/*
 * The training set for Mochi's brain, built with the app's own input format and checked with its own rules.
 * Runs only with PET_TRAIN_DIR set:
 *   - no inputs.jsonl there yet: makes the moments (inputs.jsonl) and a short brief of each (brief.txt);
 *   - replies.txt there (one "id|say|mood|anim|emote" per line): checks every reply, writes train.jsonl (chat
 *     format: system, user, assistant) and rejects.txt.
 * Every name is made up.
 */
class PetTrainingSet {
    private val prompt = PetPrompt(JSONObject(File("src/main/assets/pet/pet_prompt.json").readText()))
    private val json = JSONObject(File("src/main/assets/pet/pet_prompt.json").readText())

    @Test
    fun build() {
        val dir = System.getenv("PET_TRAIN_DIR")?.let(::File)
        assumeTrue("set PET_TRAIN_DIR to run", dir != null)
        dir!!.mkdirs()
        val inputs = File(dir, "inputs.jsonl")
        if (!inputs.exists()) {
            val plan = (0 until (System.getenv("PET_TRAIN_COUNT")?.toInt() ?: 1200)).map { Planned(combos[it % combos.size], null) }
            makeMoments(inputs, File(dir, "brief.txt"), plan, seed = 20261224, firstId = 0)
        }
        // The chat's mood came later: its moments are made separately, so the first ones never change.
        val chatInputs = File(dir, "inputs_chat.jsonl")
        if (!chatInputs.exists()) makeMoments(chatInputs, File(dir, "brief_chat.txt"), chatPlan(), seed = 20261225, firstId = CHAT_FIRST_ID)
        val replies = File(dir, "replies.txt")
        if (replies.exists()) check(listOf(inputs, chatInputs), replies, File(dir, "train.jsonl"), File(dir, "rejects.txt"))
    }

    // The moments

    private class Planned(val combo: String, val chat: String?)

    /**
     * Moments with a chat mood: the chat turning tense and warming up again, and everyday events while it's tense,
     * low, loving or cheerful, spread over every event.
     */
    private fun chatPlan(): List<Planned> {
        fun spread(n: Int, chat: String, offset: Int) = (0 until n).map { Planned(combos[(it + offset) % combos.size], chat) }
        return List(70) { Planned("chat_tense/none", "tense") } +
            List(40) { Planned("made_up/none", if (it % 5 < 3) "loving" else "cheerful") } +
            spread(130, "tense", 0) + spread(50, "low", 7) + spread(40, "loving", 13) + spread(30, "cheerful", 21)
    }

    private val combos = listOf(
        "opened_app/you", "fed/you", "fed/partner", "played/you", "played/partner", "hugged/you", "hugged/partner",
        "petted/you", "petted/partner", "poked/you", "poked/partner", "tickled/you", "tickled/partner", "bathed/you",
        "bathed/partner", "message_sent/you", "message_received/partner", "partner_typing/partner", "partner_came_online/partner",
        "both_online/none", "long_absence/none", "streak_milestone/none", "anniversary/none", "good_morning/you",
        "good_morning/partner", "goodnight/you", "goodnight/partner", "level_up/none", "hungry/none", "sleepy/none",
        "location_shared/you", "location_shared/partner",
    )
    private val petNames = listOf(
        "Mochi", "Biscuit", "Pip", "Momo", "Chellam", "Bubbles", "Peanut", "Tofu", "Coco", "Laddu", "Muffin", "Pebble",
        "Nori", "Bun", "Kulfi", "Sprout", "Pudding", "Jalebi", "Button", "Toffee", "Maple", "Pixel", "Gulab", "Waffles",
    )
    private val nicknames = listOf(
        "Sunny", "Kiwi", "Bee", "Honey", "Babe", "Teddy", "Pumpkin", "Ammu", "Kanna", "Thangam", "Chinnu", "Sam", "Alex",
        "Jo", "Ria", "Arjun", "Meera", "Priya", "Karthik", "Divya", "Vikram", "Nila", "Anu", "Raj", "Sid", "Tara", "Leo",
        "Maya", "Noah", "Emma", "Appu", "Babu", "Ishu", "Kavi", "Lali", "Machi", "Ponnu", "Rose", "Ved", "Zara",
        "Zoë", "Chloé", "Renée",
    )
    private val likesPool = listOf(
        "mango", "biryani", "rain", "cricket", "ice cream", "dosa", "sunsets", "jasmine", "chai", "music", "stars",
        "the beach", "popcorn", "puppies", "pani puri", "filter coffee", "bubbles", "kites", "chocolate", "movies",
        "long drives", "strawberries", "the moon", "pizza", "butterflies", "songs", "jalebi", "snow",
    )
    private val traitsPool = listOf("loves_hugs", "foodies", "playful", "night_owls", "early_birds", "chatty", "splashy")
    private val species = listOf("cat", "bunny", "bear", "penguin", "fox", "duckling")
    private val stages = listOf("baby", "kid", "teen", "adult")
    private val milestones = listOf(3, 5, 7, 10, 14, 21, 30, 50, 75, 100)
    private val noFamiliarity = setOf("long_absence", "anniversary", "streak_milestone", "level_up")

    private fun makeMoments(inputs: File, brief: File, plan: List<Planned>, seed: Int, firstId: Int) {
        val rnd = Random(seed)
        val lines = StringBuilder()
        val briefs = StringBuilder()
        for ((n, planned) in plan.withIndex()) {
            val i = firstId + n
            val (type, by) = planned.combo.split("/")
            val chat = planned.chat
            val hour = when (type) {
                "good_morning" -> rnd.nextInt(5, 12)
                "goodnight" -> listOf(21, 22, 23, 0, 1).random(rnd)
                "sleepy" -> listOf(14, 20, 21, 22, 23, 0, 1, 2).random(rnd)
                else -> rnd.nextInt(0, 24).let { if (it in 2..5 && rnd.nextInt(3) > 0) it + 8 else it }
            }
            val time = PetBrain.timeOfDay(hour)
            var hunger = (rnd.nextInt(0, 101) + rnd.nextInt(0, 101)) / 2
            var energy = rnd.nextInt(10, 101)
            if (type == "hungry") hunger = rnd.nextInt(60, 101)
            if (type == "sleepy" && time != "late_night") energy = rnd.nextInt(5, 25)
            if (type == "fed" && rnd.nextInt(3) == 0) hunger = rnd.nextInt(55, 100)
            if (time == "late_night" && rnd.nextBoolean()) energy = rnd.nextInt(10, 40)
            val happiness = rnd.nextInt(20, 101)
            val bond = rnd.nextInt(15, 101)
            val streak = if (type == "streak_milestone") milestones.random(rnd) else rnd.nextInt(0, 41)
            val online = when (type) {
                "both_online", "partner_came_online" -> "both"
                "partner_typing", "message_received", "chat_tense", "made_up" -> listOf("both", "both", "you").random(rnd)
                else -> listOf("both", "you", "you", "partner", "none").random(rnd)
            }
            val people = nicknames.shuffled(rnd)
            val roll = rnd.nextInt(100)
            val you = if (roll < 10 || roll in 20..24) null else people[0]
            val partner = if (roll in 10..19 || roll in 20..24) null else people[1]
            val pet = petNames.random(rnd)
            val recent = (0 until rnd.nextInt(0, 4)).map { combos.random(rnd).substringBefore("/") }
            val memory = if (rnd.nextInt(100) < 85) memory(rnd, type) else null
            val input = PetBrain.input(pet, species.random(rnd), stages.random(rnd), hunger, happiness, energy, bond, time, streak, online, you, partner, type, by, recent, memory, chat)
            val allowed = PetRules.allowed(type, time, hunger, happiness, energy, bond, chat)
            lines.append(JSONObject().put("id", i).put("input", input).toString()).append('\n')
            briefs.append(brief(i, input, allowed)).append('\n')
        }
        inputs.writeText(lines.toString())
        brief.writeText(briefs.toString())
    }

    private fun memory(rnd: Random, type: String): String {
        val p = ArrayList<String>()
        val days = if (rnd.nextInt(5) == 0) rnd.nextInt(1, 8) else rnd.nextInt(8, 300)
        p += "\"days\":$days"
        if (type in PetBrain.CHAT) return "{" + p.joinToString(",") + "}"   // as PetMemory.build: only the days
        val traits = traitsPool.shuffled(rnd).take(listOf(0, 0, 1, 1, 2, 3).random(rnd))
        if (traits.isNotEmpty()) p += "\"traits\":" + traits.joinToString(",", "[", "]") { "\"$it\"" }
        if (rnd.nextBoolean()) p += "\"fav_you\":\"${PetBrain.CARE.random(rnd)}\""
        if (rnd.nextBoolean()) p += "\"fav_partner\":\"${PetBrain.CARE.random(rnd)}\""
        if (type !in noFamiliarity) when (rnd.nextInt(20)) {
            in 0..3 -> p += "\"now\":\"first\""
            in 4..8 -> p += "\"now\":\"usual\""
            in 9..10 -> p += "\"now\":\"rare\""
        }
        if (rnd.nextInt(5) < 2) p += "\"yesterday\":\"${PetBrain.CARE.random(rnd)}\""
        val likes = likesPool.shuffled(rnd).take(listOf(0, 0, 1, 1, 2, 3).random(rnd))
        if (likes.isNotEmpty()) p += "\"likes\":" + likes.joinToString(",", "[", "]") { "\"$it\"" }
        return "{" + p.joinToString(",") + "}"
    }

    /** One line a person can read quickly: what happened, to whom, and what she may do. */
    private fun brief(i: Int, input: String, allowed: PetRules.Allowed): String {
        val o = JSONObject(input)
        val pet = o.getJSONObject("pet")
        val s = o.getJSONObject("state")
        val ev = o.getJSONObject("event")
        val names = o.optJSONObject("names")
        val m = o.optJSONObject("memory")
        val mem = m?.let { mm -> mm.keys().asSequence().joinToString("; ") { k -> "$k " + mm.get(k).toString().replace("\"", "") } } ?: "none"
        return "%04d | %s by %s | %s %s %s | %s | hunger %d energy %d happy %d bond %d | you=%s partner=%s | online %s%s | streak %d | recent %s | mem: %s | moods %s | anims %s".format(
            i, ev.getString("type"), ev.getString("by"), pet.getString("species"), pet.getString("name"), pet.getString("stage"),
            o.getString("time"), s.getInt("hunger"), s.getInt("energy"), s.getInt("happiness"), s.getInt("bond"),
            names?.optString("you")?.ifEmpty { null } ?: "-", names?.optString("partner")?.ifEmpty { null } ?: "-",
            o.getString("online"), o.optString("chat").ifEmpty { null }?.let { " | CHAT $it" } ?: "",
            o.getInt("streak"), o.getJSONArray("recent").join(",").replace("\"", "").ifEmpty { "-" }, mem,
            allowed.moods.joinToString("/"), allowed.anims.joinToString("/"),
        )
    }

    // Checking the replies

    private fun check(inputs: List<File>, replies: File, train: File, rejects: File) {
        val byId = inputs.flatMap { it.readLines() }.filter { it.isNotBlank() }.map(::JSONObject).associate { it.getInt("id") to it.getString("input") }
        val emotes = json.getJSONObject("enums").getJSONArray("emote").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        val system = prompt.system
        val out = StringBuilder()
        val bad = StringBuilder()
        var good = 0
        val seenSays = HashMap<String, Int>()
        for (line in replies.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }) {
            val parts = line.split("|")
            fun reject(why: String) { bad.append(why).append(" :: ").append(line).append('\n') }
            if (parts.size != 5) { reject("FORMAT"); continue }
            val id = parts[0].trim().toIntOrNull()
            val input = id?.let { byId[it] } ?: run { reject("NO_SUCH_ID"); continue }
            val say = parts[1].trim()
            val mood = parts[2].trim()
            val anim = parts[3].trim()
            val emote = parts[4].trim()
            val o = JSONObject(input)
            val ev = o.getJSONObject("event")
            val type = ev.getString("type")
            val s = o.getJSONObject("state")
            val time = o.getString("time")
            val allowed = PetRules.allowed(type, time, s.getInt("hunger"), s.getInt("happiness"), s.getInt("energy"), s.getInt("bond"), o.optString("chat").ifEmpty { null })
            val names = o.optJSONObject("names")
            val memory = o.optJSONObject("memory")
            val likes = memory?.optJSONArray("likes")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            val petName = o.getJSONObject("pet").getString("name")
            val reply = "{\"say\":${PetBrain.quote(say)},\"mood\":\"$mood\",\"anim\":\"$anim\",\"emote\":\"$emote\"}"
            val check = PetLines.Check(
                type, o.getInt("streak"), time, s.getInt("hunger"), s.getInt("energy"), memory?.toString(), emptyList(), emptyList(),
                ownWords = listOfNotNull(petName, names?.optString("you")?.ifEmpty { null }, names?.optString("partner")?.ifEmpty { null }) + likes,
            )
            val why = when {
                say.length !in 1..90 -> "LENGTH ${say.length}"
                '"' in say || '\\' in say -> "QUOTE"
                mood !in allowed.moods -> "MOOD (allowed ${allowed.moods})"
                anim !in allowed.anims -> "ANIM (allowed ${allowed.anims})"
                emote !in emotes -> "EMOTE"
                Regex("\\b${Regex.escape(petName)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(say) -> "OWN_NAME"
                else -> PetLines.rejection(reply, check)?.name
            }
            if (why != null) { reject(why); continue }
            seenSays.merge(say.lowercase(), 1, Int::plus)?.let { if (it > 1) { reject("DUPLICATE"); return@let } }
            if ((seenSays[say.lowercase()] ?: 0) > 1) continue
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", system))
                .put(JSONObject().put("role", "user").put("content", input))
                .put(JSONObject().put("role", "assistant").put("content", reply))
            out.append(JSONObject().put("messages", messages).toString()).append('\n')
            good++
        }
        train.writeText(out.toString())
        rejects.writeText(bad.toString())
        println("PET_TRAIN good=$good rejected=${bad.lines().count { it.isNotBlank() }}")
    }

    private companion object {
        /** The chat-mood moments are numbered from here. */
        const val CHAT_FIRST_ID = 1200
    }
}
