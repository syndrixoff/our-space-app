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
 * Audit harness, not part of the app: 20 fictional couples over 30 days on a controlled clock, following the path
 * the app's V2.4 care path. PetKeeper.log receives shared care independently of whether the screen
 * is visible. The UI still chooses when to speak. Runs only with MOCHI_AUDIT_DIR.
 * With MOCHI_VOICE_SERVER also set, day 30 gets five model-written lines per couple.
 */
class MochiPersonalitySim {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val start = LocalDate.of(2026, 11, 28)

    private data class Profile(
        val pet: String, val species: Species, val you: String?, val partner: String?,
        /** relative weights of fed, played, hugged, petted for each partner */
        val mine: List<Int>, val theirs: List<Int>,
        /** hours each partner usually cares */
        val myHours: List<Int>, val theirHours: List<Int>,
        val perDay: Int, val theirPerDay: Int, val skipEvery: Int, val opensPerDay: Int,
        val truth: Set<String>, val rename: String? = null, val forgetOnDay: Int? = null,
    )

    private val profiles = listOf(
        Profile("Mochi", Species.BUNNY, "Kavin", "Meera", listOf(5, 1, 1, 1), listOf(1, 1, 5, 2), listOf(8, 9, 13), listOf(21, 22), 4, 3, 0, 4, setOf("foodies", "loves_hugs")),
        Profile("Biscuit", Species.CAT, "Arjun", "Diya", listOf(1, 5, 1, 1), listOf(1, 5, 1, 1), listOf(18, 19), listOf(18, 20), 3, 3, 0, 3, setOf("playful")),
        Profile("Pori", Species.BEAR, null, null, listOf(1, 1, 4, 4), listOf(1, 1, 4, 4), listOf(22, 23, 0), listOf(23, 0), 3, 2, 0, 2, setOf("loves_hugs", "night_owls")),
        Profile("Nila", Species.PENGUIN, "Sam", "Riya", listOf(3, 1, 1, 1), listOf(3, 1, 1, 1), listOf(6, 7, 8), listOf(7, 8), 3, 3, 0, 3, setOf("foodies", "early_birds")),
        Profile("Kutti", Species.FOX, "Vikram", null, listOf(1, 1, 1, 1), listOf(1, 1, 1, 1), listOf(12, 17), listOf(12, 17), 1, 1, 3, 1, emptySet()),
        Profile("Tofu", Species.DUCKLING, "Leah", "Omar", listOf(1, 4, 1, 1), listOf(4, 1, 1, 1), listOf(10, 15), listOf(10, 15), 3, 3, 0, 3, setOf("playful", "foodies")),
        Profile("Appu", Species.BUNNY, "Priya", "Karthik", listOf(1, 1, 5, 1), listOf(1, 1, 5, 1), listOf(20, 21, 22), listOf(21, 22), 4, 4, 0, 5, setOf("loves_hugs"), rename = "Appu Kutty"),
        Profile("Muffin", Species.CAT, null, "Anu", listOf(2, 2, 2, 2), listOf(0, 0, 0, 0), listOf(9, 14, 19), listOf(12), 4, 0, 0, 3, emptySet()),
        Profile("Sundal", Species.BEAR, "Divya", "Rahul", listOf(0, 0, 0, 0), listOf(2, 2, 2, 2), listOf(12), listOf(9, 14, 19), 0, 4, 0, 2, emptySet()),
        Profile("Pepper", Species.PENGUIN, "Ishaan", "Tara", listOf(1, 1, 1, 5), listOf(1, 1, 1, 5), listOf(13, 16), listOf(13, 16), 5, 5, 0, 4, setOf("loves_hugs")),
        Profile("Laddu", Species.FOX, "Nithya", "Ashwin", listOf(4, 1, 0, 1), listOf(4, 1, 0, 1), listOf(7, 8, 19), listOf(8, 20), 3, 3, 0, 3, setOf("foodies"), forgetOnDay = 20),
        Profile("Kiwi", Species.BUNNY, "Sunny", "Kiwi", listOf(1, 3, 1, 1), listOf(1, 3, 1, 1), listOf(0, 1, 23), listOf(23, 1), 2, 2, 0, 2, setOf("playful", "night_owls")),
        Profile("Boba", Species.CAT, "Hana", "Jae", listOf(1, 1, 1, 1), listOf(1, 1, 1, 1), listOf(11, 16), listOf(11, 16), 2, 2, 4, 2, emptySet()),
        Profile("Chikoo", Species.DUCKLING, "Meena", "Ravi", listOf(5, 0, 1, 0), listOf(0, 0, 5, 1), listOf(6, 7), listOf(22, 23), 3, 3, 0, 3, setOf("foodies", "loves_hugs")),
        Profile("Momo", Species.BEAR, "Zara", "Ali", listOf(1, 5, 0, 1), listOf(1, 5, 0, 1), listOf(17, 18), listOf(17, 18), 4, 4, 0, 4, setOf("playful"), rename = "Momo Bear"),
        Profile("Puffin", Species.PENGUIN, "Elena", "Marco", listOf(1, 1, 3, 3), listOf(1, 1, 3, 3), listOf(9, 21), listOf(9, 21), 3, 3, 0, 3, setOf("loves_hugs")),
        Profile("Ginger", Species.FOX, "Ade", "Tolu", listOf(3, 3, 0, 0), listOf(3, 3, 0, 0), listOf(14), listOf(15), 2, 2, 0, 2, setOf("foodies", "playful"), forgetOnDay = 20),
        Profile("Pillow", Species.BUNNY, "Noor", "Imran", listOf(1, 0, 1, 4), listOf(1, 0, 1, 4), listOf(22, 23), listOf(22, 23), 3, 3, 0, 2, setOf("loves_hugs", "night_owls")),
        Profile("Nugget", Species.DUCKLING, "Tom", "Jess", listOf(4, 1, 1, 0), listOf(1, 4, 1, 0), listOf(7, 12), listOf(18, 19), 3, 3, 2, 3, setOf("foodies", "playful")),
        Profile("Dosa", Species.CAT, "Karan", "Simran", listOf(2, 2, 2, 2), listOf(2, 2, 2, 2), listOf(8, 13, 20), listOf(8, 13, 20), 2, 2, 0, 3, emptySet()),
    )

    private val careTypes = listOf(Care.FEED, Care.PLAY, Care.HUG, Care.PET)

    private fun pick(weights: List<Int>, r: Random): Care? {
        val total = weights.sum()
        if (total == 0) return null
        var x = r.nextInt(total)
        for ((i, w) in weights.withIndex()) { x -= w; if (x < 0) return careTypes[i] }
        return careTypes.last()
    }

    private class Box : PetMemory.Store, PetVault {
        var text: String? = null
        override fun load() = text
        override fun save(text: String) { this.text = text }
        override fun read(key: String) = if (key == PetKeeper.MEMORY) text else null
        override fun write(key: String, value: String) { check(key == PetKeeper.MEMORY); text = value }
        override fun delete(key: String) { if (key == PetKeeper.MEMORY) text = null }
    }

    @Test
    fun thirtyDays() {
        val dir = System.getenv("MOCHI_AUDIT_DIR")?.let(::File)
        assumeTrue("set MOCHI_AUDIT_DIR to run", dir != null)
        val server = System.getenv("MOCHI_VOICE_SERVER")
        val prompt = PetPrompt(JSONObject(File("src/main/assets/pet/pet_prompt.json").readText()))
        val out = JSONArray()
        for ((ci, p) in profiles.withIndex()) {
            val r = Random(500 + ci)
            val whims = PetWhims(Random(600 + ci))
            val box = Box()
            var keeper = PetKeeper(box, zone)
            var memory = keeper.withMemory { it }
            // Independent reference that always sees every committed care event.
            val full = PetMemory(Box(), zone)
            var clock = 0L
            val speaker = PetSpeaker(prompt, zone, { clock }, Random(700 + ci))
            val shared = ArrayList<PetEvent>()
            fun at(day: Int, hour: Int, minute: Int) = start.plusDays(day.toLong()).atTime(hour % 24, minute).atZone(zone).toInstant().toEpochMilli()
            shared += PetEvent("adopt", at(0, 9, 0) - 1, true, Care.ADOPT, p.species, p.pet)
            val seen = HashSet<Care>()
            val days = JSONArray()
            val lines = ArrayList<String>()
            var restartCheck: Boolean? = null
            var forgetCheck: Boolean? = null
            for (day in 0 until 30) {
                if (p.skipEvery > 0 && day % p.skipEvery == p.skipEvery - 1) {
                    days.put(JSONObject().put("day", day).put("skipped", true)); continue
                }
                if (p.rename != null && day == 10) shared += PetEvent("rename$day", at(day, 8, 0), true, Care.RENAME, name = p.rename)
                if (p.forgetOnDay == day) {
                    memory.wipe()
                    full.wipe()
                    forgetCheck = memory.build("opened_app", at(day, 8, 1)) == null && memory.likes().isEmpty()
                }
                if (day == 15) {
                    // App restart: the memory comes back from the vault text alone.
                    val before = memory.build("fed", at(day, 7, 59))
                    keeper = PetKeeper(box, zone)
                    memory = keeper.withMemory { it }
                    restartCheck = memory.build("fed", at(day, 7, 59)) == before
                }
                val todays = ArrayList<Pair<Long, PetEvent>>()
                repeat(p.perDay) { k -> pick(p.mine, r)?.let { c -> val h = p.myHours[r.nextInt(p.myHours.size)]; todays += at(day, h, 5 + 7 * k) to PetEvent("m$day-$k", at(day, h, 5 + 7 * k), true, c) } }
                repeat(p.theirPerDay) { k -> pick(p.theirs, r)?.let { c -> val h = p.theirHours[r.nextInt(p.theirHours.size)]; todays += at(day, h, 3 + 7 * k) to PetEvent("t$day-$k", at(day, h, 3 + 7 * k), false, c) } }
                // When her screen is open on this phone: a few minutes after each of your own visits.
                val opens = (0 until p.opensPerDay).map { at(day, (p.myHours + listOf(12, 18))[it % (p.myHours.size + 2)], 0) }
                fun screenOpen(t: Long) = opens.any { t in it..(it + 20 * 60_000) }
                var spokenToday = 0
                var heardToday = 0
                for ((t, e) in todays.sortedBy { it.first }) {
                    shared += e
                    keeper.log(e)
                    PetLines.event(e.care)?.let { full.log(it, if (e.byMe) "you" else "partner", t) }
                    val state = PetLogic.state(shared, t, zone) ?: continue
                    val cue = when (e.care) { Care.FEED -> PetCue.FED; Care.PLAY -> PetCue.PLAYED; Care.HUG -> PetCue.HUGGED; else -> PetCue.PETTED }
                    val why = when { !e.byMe -> Prompted.PARTNER; e.care !in seen -> Prompted.FIRST; else -> Prompted.TOUCH }
                    seen += e.care
                    // Your care happens on your screen; theirs is only heard here while her screen is open.
                    val shown = e.byMe || screenOpen(t)
                    if (!shown || !whims.speaks(why)) continue
                    clock = t
                    val spoken = speaker.speak(Heard(cue.id, if (e.byMe) "you" else "partner", t, state, Names(p.you, p.partner), "you"), null, null, keeper = keeper)
                    spoken.reply?.say?.let { lines += it }
                    spokenToday++
                    if (!e.byMe) heardToday++
                }
                for (o in opens) {
                    val state = PetLogic.state(shared, o, zone) ?: continue
                    full.log("opened_app", "you", o)
                    clock = o
                    speaker.speak(Heard("opened_app", "you", o, state, Names(p.you, p.partner), "you"), null, memory).reply?.say?.let { lines += it }
                }
                val endOfDay = at(day, 23, 50)
                val state = PetLogic.state(shared, endOfDay, zone)!!
                val block = memory.build("opened_app", endOfDay)
                days.put(JSONObject().put("day", day).put("events_shared", todays.size).put("spoken", spokenToday).put("partner_heard", heardToday)
                    .put("memory", block ?: JSONObject.NULL).put("memory_full", full.build("opened_app", endOfDay) ?: JSONObject.NULL).put("name", state.name).put("level", state.level).put("stage", state.stage.id)
                    .put("hunger", state.hunger).put("happiness", state.happiness).put("energy", state.energy).put("bond", state.bond).put("streak", state.streak))
            }
            // Ground truth from the shared log (what really happened), against what her memory learned.
            val mineTop = shared.filter { it.byMe && it.care in careTypes }.groupingBy { it.care }.eachCount().maxByOrNull { it.value }?.key
            val theirsTop = shared.filter { !it.byMe && it.care in careTypes }.groupingBy { it.care }.eachCount().maxByOrNull { it.value }?.key
            val logged = JSONObject(box.text ?: "{\"events\":[]}").getJSONArray("events")
            val result = JSONObject().put("couple", p.pet).put("species", p.species.id).put("you", p.you ?: JSONObject.NULL).put("partner", p.partner ?: JSONObject.NULL)
                .put("truth_traits", JSONArray(p.truth.toList())).put("true_fav_you", mineTop?.id ?: JSONObject.NULL).put("true_fav_partner", theirsTop?.id ?: JSONObject.NULL)
                .put("shared_care_events", shared.count { it.care in careTypes }).put("memory_events", logged.length())
                .put("memory_partner_events", (0 until logged.length()).count { logged.getJSONArray(it).getString(1) == "partner" })
                .put("restart_identical", restartCheck ?: JSONObject.NULL).put("forget_cleared", forgetCheck ?: JSONObject.NULL)
                .put("days", days).put("lines", JSONArray(lines))
            // Day 30 with the model, when a server is given: five moments, same inputs for every couple.
            if (server != null) {
                val gen = JSONArray()
                val voice = Voice(server, prompt.sampling)
                val final = PetLogic.state(shared, at(29, 20, 0), zone)!!
                for ((k, ev) in listOf("opened_app" to "you", "fed" to "partner", "hugged" to "you", "played" to "partner", "petted" to "you").withIndex()) {
                    clock = at(29, 20, 10 * k)
                    voice.case = "P$ci-$k"
                    val s = speaker.speak(Heard(ev.first, ev.second, clock, final, Names(p.you, p.partner), "both"), voice, memory, onWords = {})
                    gen.put(JSONObject().put("event", ev.first).put("by", ev.second).put("input", s.input ?: JSONObject.NULL)
                        .put("source", s.source.name).put("rejected", JSONArray(s.rejected.map { it.name })).put("say", s.reply?.say ?: JSONObject.NULL)
                        .put("mood", s.reply?.mood ?: JSONObject.NULL).put("anim", s.reply?.anim ?: JSONObject.NULL))
                }
                result.put("model_day30", gen)
            }
            out.put(result)
        }
        File(dir, "data/personality_sim.json").writeText(out.toString(1))
    }

    private class Voice(private val url: String, private val sampling: Sampling) : PetGenerator {
        var case = ""
        private var attempt = 0
        override fun generate(prompt: String, grammar: String, seed: Int): String? {
            val body = JSONObject().put("prompt", prompt).put("grammar", grammar).put("seed", ((case.hashCode().toLong() * 31 + attempt++) and 0x7fffffff).toInt())
                .put("temperature", sampling.temperature).put("top_p", sampling.topP).put("top_k", 0).put("min_p", 0.0)
                .put("n_predict", sampling.maxTokens).put("cache_prompt", true).put("samplers", JSONArray(listOf("temperature", "top_p")))
                .put("stop", JSONArray(listOf("<|im_end|>", "<|endoftext|>")))
            val c = URL("$url/completion").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.readTimeout = 180_000
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            return c.inputStream.use { JSONObject(String(it.readBytes())).optString("content", "") }.takeIf { it.isNotEmpty() }
        }
        override fun generateStreaming(prompt: String, grammar: String, seed: Int, soFar: (String) -> Boolean): String? {
            val full = generate(prompt, grammar, seed) ?: return null
            for (i in 1..full.length) if (!soFar(full.substring(0, i))) return null
            return full
        }
        override fun cancel() = Unit
        override fun resume() = Unit
    }
}
