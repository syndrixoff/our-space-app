package app.pocketcalc.pet

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * The part of the pet that learns every day. No ML, no network: it logs events on the phone and
 * turns them into the small "memory" block the model was trained to read.
 *
 * On every event:   val mem = memory.build(type)      // BEFORE logging, so "first"/"rare" are right
 *                   memory.log(type, by)
 *                   val prompt = PetBrain.prompt(systemPrompt, PetBrain.input(..., memory = mem))
 *
 * This class never touches a file. Everything goes through [Store] as one string, and the app must back
 * that with its encrypted vault. Create it after unlock, drop it on lock. Call it from one background thread.
 */
class PetMemory(private val store: Store, private val zone: ZoneId = ZoneId.systemDefault()) {

    interface Store {
        /** The last saved text, or null if nothing was saved yet. Throw if the vault is locked or unreadable. */
        fun load(): String?
        /** Replace the saved text in one step. */
        fun save(text: String)
    }

    private data class Ev(val type: String, val by: String, val at: Long)

    private val events = ArrayList<Ev>()          // always sorted by time
    private var meta = JSONObject()
    private var habitsDay: LocalDate? = null
    private var habits = JSONObject()

    /** Once per local slot. The timestamp stays in the encrypted memory and is erased on wipe. */
    fun opening(now: Long): PetCue {
        val last = meta.optLong("lastVisit", 0L)
        val slot = when (hour(now)) {
            in 6..11 -> "morningVisit"
            in 21..23 -> "nightVisit"
            else -> null
        }
        val first = slot != null && meta.optString(slot) != day(now).toString()
        meta.put("lastVisit", now)
        if (slot != null) meta.put(slot, day(now).toString())
        save()
        return when {
            last > 0 && now - last >= 7 * DAY -> PetCue.LONG_ABSENCE
            first && slot == "morningVisit" -> PetCue.GOOD_MORNING
            first -> PetCue.GOODNIGHT
            else -> PetCue.OPENED_APP
        }
    }

    init {
        store.load()?.let { text ->               // a read error must surface here, or the next save would wipe the memory
            val o = JSONObject(text)
            meta = o.getJSONObject("meta")
            val a = o.getJSONArray("events")
            for (i in 0 until a.length()) a.getJSONArray(i).let { events.add(Ev(it.getString(0), it.getString(1), it.getLong(2))) }
        }
    }

    /**
     * Record an event. SOS and chat-mood events are never stored. For partner events pass the time they happened, not the
     * time they arrived: late and out-of-order events are fine, and the same event twice is ignored.
     */
    fun log(type: String, by: String, at: Long = System.currentTimeMillis()) {
        require(type in PetBrain.EVENTS) { "unknown event type: $type" }
        if (type in PetBrain.SOS || type in PetBrain.CHAT) return
        val ev = Ev(type, by, at)
        val i = events.indexOfLast { it.at <= at } + 1
        if (events.subList(0, i).asReversed().takeWhile { it.at == at }.contains(ev)) return
        events.add(i, ev)
        val seen = meta.optJSONObject("seen") ?: JSONObject().also { meta.put("seen", it) }
        if (at < meta.optLong("born", Long.MAX_VALUE)) meta.put("born", at)
        if (at < seen.optLong(type, Long.MAX_VALUE)) seen.put(type, at)
        habitsDay = null
        val active = if (events.size > 500) activeDays(LocalDate.MAX) else emptyList()
        if (active.size > KEEP_DAYS + 7) {        // keep the last 60 active days, however long ago
            val first = active[active.size - KEEP_DAYS]
            events.removeAll { day(it.at) < first }
        }
        while (events.size > MAX_EVENTS) events.removeAt(0)
        save()
    }

    /** The memory block for this event, or null when there is nothing to say yet. Key order matters. */
    fun build(type: String, now: Long = System.currentTimeMillis()): String? {
        if (!meta.has("born") || type in PetBrain.SOS) return null
        // A tense chat is never "usual" or "first": she doesn't keep count of those.
        if (type in PetBrain.CHAT) return "{\"days\":${maxOf(1L, ChronoUnit.DAYS.between(day(meta.getLong("born")), day(now)) + 1)}}"
        val today = day(now)
        if (habitsDay != today) { habits = learnHabits(today); habitsDay = today }   // the daily learning step
        val p = ArrayList<String>()
        p += "\"days\":${maxOf(1L, ChronoUnit.DAYS.between(day(meta.getLong("born")), today) + 1)}"
        habits.optJSONArray("traits")?.let { a -> if (a.length() > 0) p += "\"traits\":" + list((0 until a.length()).map { a.getString(it) }) }
        for (k in listOf("fav_you", "fav_partner")) if (habits.has(k)) p += "\"$k\":\"${habits.getString(k)}\""
        familiarity(type, now)?.let { p += "\"now\":\"$it\"" }
        if (habits.has("yesterday")) p += "\"yesterday\":\"${habits.getString("yesterday")}\""
        likes().shuffled().take(3).let { if (it.isNotEmpty()) p += "\"likes\":" + list(it) }
        return "{" + p.joinToString(",") + "}"
    }

    /** Teach the pet a word ("mango"). Returns false if the word is not usable. */
    fun teach(word: String): Boolean {
        val w = word.trim().lowercase().replace(Regex("\\s+"), " ")
        if (!Regex("[a-z0-9][a-z0-9 '-]{1,19}").matches(w)) return false
        meta.put("likes", JSONArray((likes() - w + w).takeLast(20))); save(); return true
    }
    fun unteach(word: String) { meta.put("likes", JSONArray(likes() - word.trim().lowercase())); save() }
    fun likes(): List<String> = meta.optJSONArray("likes")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()

    /** Forget everything. Put this behind a visible button. */
    fun wipe() {
        events.clear(); meta = JSONObject(); habitsDay = null; habits = JSONObject(); save()
    }

    /**
     * Recomputed once a day from the last 14 days the couple was ACTIVE. Days away don't count, so a break
     * never erases a habit. It only changes when they come back and actually behave differently.
     */
    private fun learnHabits(today: LocalDate): JSONObject {
        val window = activeDays(today).takeLast(HABIT_DAYS).toSet()
        val recent = events.filter { it.by != "none" && day(it.at) in window }
        val out = JSONObject()
        val care = recent.filter { it.type in PetBrain.CARE }
        fun top(l: List<Ev>, min: Int) = l.groupingBy { it.type }.eachCount().maxByOrNull { it.value }?.takeIf { it.value >= min }?.key
        top(care.filter { it.by == "you" }, 3)?.let { out.put("fav_you", it) }
        top(care.filter { it.by == "partner" }, 3)?.let { out.put("fav_partner", it) }
        top(care.filter { day(it.at) == today.minusDays(1) }, 1)?.let { out.put("yesterday", it) }

        val score = LinkedHashMap<String, Double>()
        if (care.size >= 10) {
            fun share(vararg t: String) = care.count { it.type in t }.toDouble() / care.size
            score["loves_hugs"] = share("hugged", "petted") / .40
            score["foodies"] = share("fed") / .35
            score["playful"] = share("played", "tickled", "poked") / .45
            score["splashy"] = share("bathed") / .20
        }
        if (recent.size >= 20) {
            fun at(t: String) = recent.count { PetBrain.timeOfDay(hour(it.at)) == t }.toDouble() / recent.size
            score["night_owls"] = at("late_night") / .25
            score["early_birds"] = at("morning") / .40
            val activeDays = recent.map { day(it.at) }.distinct().size
            score["chatty"] = recent.count { it.type == "message_sent" || it.type == "message_received" }.toDouble() / activeDays / 10
        }
        out.put("traits", JSONArray(score.filter { it.value >= 1 }.entries.sortedByDescending { it.value }.take(3).map { it.key }))
        return out
    }

    /** first = never happened, rare = not in 7+ days, usual = this time of day on 4+ of the last 7 days. */
    private fun familiarity(type: String, now: Long): String? {
        if (type in NO_FAMILIARITY) return null
        if (meta.optJSONObject("seen")?.has(type) != true) return "first"
        val last = events.lastOrNull { it.type == type }?.at ?: return "rare"
        if (now - last >= 7 * DAY) return "rare"
        val slot = PetBrain.timeOfDay(hour(now)); val today = day(now)
        val days = events.filter { it.type == type && PetBrain.timeOfDay(hour(it.at)) == slot }.map { day(it.at) }
            .filter { it < today && it >= today.minusDays(7) }.distinct().size
        return if (days >= 4) "usual" else null
    }

    /** Days when a person did something. The pet's own events (hungry, sleepy) don't count. */
    private fun activeDays(before: LocalDate): List<LocalDate> =
        events.filter { it.by != "none" }.map { day(it.at) }.filter { it < before }.distinct().sorted()

    private fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    private fun hour(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).hour
    private fun list(l: List<String>) = l.joinToString(",", "[", "]") { PetBrain.quote(it) }
    private fun save() {
        val a = JSONArray(); for (e in events) a.put(JSONArray().put(e.type).put(e.by).put(e.at))
        store.save(JSONObject().put("meta", meta).put("events", a).toString())
    }

    private companion object {
        const val DAY = 86_400_000L
        const val KEEP_DAYS = 60
        const val MAX_EVENTS = 3000
        const val HABIT_DAYS = 14
        val NO_FAMILIARITY = setOf("long_absence", "anniversary", "streak_milestone", "level_up")
    }
}

data class PetReply(val say: String, val mood: String, val anim: String, val emote: String)

object PetBrain {
    val SOS = setOf("sos_sent", "sos_received")
    val CARE = setOf("fed", "played", "hugged", "petted", "poked", "tickled", "bathed")

    /** The chat's mood turned tense, or warm again after that. Never kept in her memory. */
    val CHAT = setOf("chat_tense", "made_up")

    val EVENTS = CARE + SOS + CHAT + setOf("opened_app", "message_sent", "message_received", "partner_typing", "partner_came_online", "both_online",
        "long_absence", "streak_milestone", "anniversary", "good_morning", "goodnight", "level_up", "hungry", "sleepy", "location_shared")

    /** The chat's mood, read on the phone from the last hour of messages (never the words): sent as "chat" when not neutral. */
    val CHAT_MOODS = setOf("tense", "low", "loving", "cheerful")

    /** Use this everywhere so "time" means the same thing in the input and in the memory. */
    fun timeOfDay(hour: Int) = when (hour) { in 5..11 -> "morning"; in 12..16 -> "afternoon"; in 17..20 -> "evening"; in 21..22 -> "night"; else -> "late_night" }

    /** Compact JSON in the exact key order the model was trained on. JSONObject can reorder keys, so this is built by hand. */
    fun input(petName: String, species: String, stage: String, hunger: Int, happiness: Int, energy: Int, bond: Int,
              time: String, streak: Int, online: String, you: String?, partner: String?, eventType: String, eventBy: String,
              recent: List<String>, memory: String?, chat: String? = null): String {
        val names = listOfNotNull(you?.let { "\"you\":" + quote(it) }, partner?.let { "\"partner\":" + quote(it) })
        return buildString {
            append("{\"pet\":{\"name\":${quote(petName)},\"species\":\"$species\",\"stage\":\"$stage\"},")
            append("\"state\":{\"hunger\":$hunger,\"happiness\":$happiness,\"energy\":$energy,\"bond\":$bond},")
            append("\"time\":\"$time\",\"streak\":$streak,\"online\":\"$online\",")
            if (chat != null) append("\"chat\":\"$chat\",")
            if (names.isNotEmpty()) append("\"names\":{${names.joinToString(",")}},")
            append("\"event\":{\"type\":\"$eventType\",\"by\":\"$eventBy\"},")
            append("\"recent\":[${recent.takeLast(3).joinToString(",") { "\"$it\"" }}]")
            if (memory != null) append(",\"memory\":$memory")
            append("}")
        }
    }

    fun prompt(system: String, inputJson: String) =
        "<|im_start|>system\n$system<|im_end|>\n<|im_start|>user\n$inputJson<|im_end|>\n<|im_start|>assistant\n"

    /** Null means unusable: keep your built-in animation and say nothing. */
    fun parse(raw: String): PetReply? = try {
        val o = JSONObject(raw.trim())
        PetReply(o.getString("say").trim(), o.getString("mood"), o.getString("anim"), o.getString("emote")).takeIf { it.say.length in 1..90 }
    } catch (e: Exception) { null }

    /**
     * The model only sees event types in "recent", never its own old lines, so the app has to block repeats.
     * If this is true, generate once more with another seed.
     */
    fun isRepeat(say: String, lastLines: List<String>): Boolean {
        fun grams(s: String) = "  ${s.lowercase().filter { it.isLetterOrDigit() || it == ' ' }} ".windowed(3).toSet()
        val g = grams(say)
        return lastLines.any { val h = grams(it); (g intersect h).size > .6 * (g union h).size }
    }

    /** One line for the notebook's feedback folder. rating: 1 = liked, -1 = disliked. This is plain text about
     *  the couple: keep it in the vault, and export only when the user explicitly asks. */
    fun feedbackLine(inputJson: String, r: PetReply, rating: Int) =
        "{\"input\":$inputJson,\"output\":{\"say\":${quote(r.say)},\"mood\":\"${r.mood}\",\"anim\":\"${r.anim}\",\"emote\":${quote(r.emote)}},\"rating\":$rating}"

    fun quote(s: String): String = buildString {
        append('"')
        for (c in s) when { c == '"' || c == '\\' -> append('\\').append(c); c < ' ' -> append(' '); else -> append(c) }
        append('"')
    }
}
