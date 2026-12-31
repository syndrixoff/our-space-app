package app.pocketcalc.pet

/**
 * Keeps the model honest. The model writes the line; these rules decide which moods and animations fit,
 * and reject lines that claim something the input does not support. Same rules as the training notebook.
 */
object PetRules {
    class Allowed(val moods: List<String>, val anims: List<String>)

    private val BASE = mapOf(
        "opened_app" to ("happy excited loving playful" to "wave bounce jump wiggle look_around"),
        "fed" to ("happy excited loving" to "eat wiggle bounce heart_eyes"),
        "played" to ("playful excited happy" to "jump spin bounce dance"),
        "hugged" to ("loving happy shy" to "nuzzle blush heart_eyes wiggle"),
        "petted" to ("loving happy calm shy" to "nuzzle blush wiggle heart_eyes"),
        "poked" to ("playful shy happy" to "jump wiggle hide spin"),
        "tickled" to ("playful excited happy" to "wiggle spin jump hide"),
        "bathed" to ("happy playful calm shy" to "wiggle spin hide bounce"),
        "message_sent" to ("happy loving excited" to "bounce heart_eyes wiggle wave"),
        "message_received" to ("excited happy loving" to "jump bounce heart_eyes wiggle look_around"),
        "partner_typing" to ("excited playful shy happy" to "look_around bounce wiggle hide"),
        "partner_came_online" to ("excited happy loving" to "wave jump bounce heart_eyes"),
        "both_online" to ("excited loving happy" to "dance spin jump heart_eyes"),
        "long_absence" to ("happy loving excited" to "jump nuzzle wave heart_eyes"),
        "streak_milestone" to ("excited happy loving" to "dance spin jump bounce"),
        "anniversary" to ("loving excited happy" to "dance heart_eyes spin blush"),
        "good_morning" to ("happy excited loving" to "wave bounce yawn jump"),
        "goodnight" to ("sleepy calm loving" to "sleep yawn nuzzle wave"),
        "level_up" to ("excited happy playful" to "dance spin jump bounce"),
        "hungry" to ("hungry" to "eat look_around wiggle"),
        "sleepy" to ("sleepy" to "yawn sleep"),
        "location_shared" to ("happy calm loving" to "look_around wave bounce"),
        "chat_tense" to ("worried calm loving sad" to "nuzzle look_around hide wave"),
        "made_up" to ("happy loving excited" to "dance heart_eyes spin jump"),
    )
    private val PARTY = setOf("streak_milestone", "anniversary", "level_up", "hungry", "sleepy")

    fun allowed(event: String, time: String, hunger: Int, happiness: Int, energy: Int, bond: Int, chat: String? = null): Allowed {
        if (event in PetBrain.SOS) return Allowed(listOf("worried"), listOf("look_around"))
        val b = BASE.getValue(event)
        val m = b.first.split(" ").toMutableList(); val a = b.second.split(" ").toMutableList()
        if ((time == "late_night" || energy < 20) && event !in PARTY) {
            m.clear(); m += listOf("sleepy", "calm", "loving")
            a.clear(); a += listOf("yawn", "sleep", "nuzzle"); if (event == "fed") a += "eat"
        }
        if (event == "hungry" && hunger >= 90) { m += "sad"; a += "cry" }
        else if (event != "hungry" && hunger >= 85 && event !in PARTY) m += "hungry"
        if (happiness < 25 && event in setOf("opened_app", "petted", "hugged")) m += listOf("sad", "calm")
        if (event in PetBrain.CARE && bond < 25) { m += "shy"; a += listOf("hide", "blush") }
        if (event in PetBrain.CARE && bond >= 80) m += "loving"
        // While the chat is tense she may be worried and cuddle up, whatever happened.
        if (chat == "tense" && event !in PetBrain.CHAT) { m += "worried"; a += "nuzzle" }
        return Allowed(m.distinct(), a.distinct())
    }

    /** Pass grammar_gbnf from pet_prompt.json. The result makes a wrong mood or animation impossible for this one call. */
    fun grammar(baseGrammar: String, allowed: Allowed): String {
        fun alt(l: List<String>) = l.joinToString(" | ") { "\"$it\"" }
        return baseGrammar.split("\n").joinToString("\n") {
            when { it.startsWith("mood ::=") -> "mood ::= " + alt(allowed.moods); it.startsWith("anim ::=") -> "anim ::= " + alt(allowed.anims); else -> it }
        }
    }

    /**
     * False if the line states a fact the input does not contain. Then generate once more, or use a fallback line.
     * days, now, yesterday and likes come from the SAME memory block you sent; pass null or an empty list when missing.
     */
    fun isGrounded(say: String, event: String, streak: Int, days: Int?, now: String?, yesterday: String?, likes: List<String> = emptyList()): Boolean {
        for (n in Regex("\\d+").findAll(say)) {
            val v = n.value.toIntOrNull() ?: return false
            if (v != days && !(event == "streak_milestone" && v == streak)) return false
        }
        val s = say.lowercase()
        if (Regex("\\b(yesterday|last night|still remember)\\b").containsMatchIn(s)) {
            if (yesterday == null) return false
            val day = Regex("""\b(yesterday|last night|still remember)\b""")
            for (sentence in s.split('.', '!', '?')) {
                if (day.containsMatchIn(sentence) && activities.any { (action, pattern) ->
                        action != yesterday && pattern.containsMatchIn(sentence)
                    }) return false
            }
        }
        if (Regex("\\bfirst (time|ever|hug|bath|meal|game|pets|tickle|poke)\\b").containsMatchIn(s) && now != "first") return false
        if (Regex("\\b(as usual|usually|normally|our usual|as always|right on time|every (day|night|evening|morning|afternoon))\\b").containsMatchIn(s) && now != "usual") return false
        if (Regex("\\b(been (a while|ages|so long))\\b").containsMatchIn(s) && now != "rare" && event != "long_absence") return false
        if (Regex("\\b(almost as nice as|thinking about|this calls for|perfect day|i remembered|dream team)\\b").containsMatchIn(s) &&
            likes.none { it.lowercase() in s }) return false
        return !Regex("\\b(he|she|him|her|his|hers)\\b").containsMatchIn(s)
    }

    private val SIDES = Regex("\\b(fault|blame\\w*|started it|fight\\w*|argu\\w*|quarrel\\w*)\\b")
    private val activities = mapOf(
        "fed" to Regex("""\b(feed|feeding|fed|meal|snack|breakfast|dinner)s?\b"""),
        "played" to Regex("""\b(play|playing|played|game)s?\b"""),
        "hugged" to Regex("""\b(hug|hugged|hugging|cuddle|cuddled)s?\b"""),
        "petted" to Regex("""\b(pets|petted|petting|head pats?)\b"""),
        "tickled" to Regex("""\btickl(e|es|ed|ing)\b"""),
        "poked" to Regex("""\bpok(e|es|ed|ing)\b"""),
        "bathed" to Regex("""\bbath(s|ed|ing)?\b"""),
    )

    /**
     * True if the line calls it a fight or blames someone. The chat's mood is only a guess from words, and she never
     * takes sides: she can be worried, cuddle up or ask for a break, never judge.
     */
    fun takesSides(say: String): Boolean = SIDES.containsMatchIn(say.lowercase())

    /** "I'm sleepy", and its hedged forms: "I'm a bit sleepy", "I'm kinda hungry". */
    private const val I_AM = "i'?m (a (little |tiny )?bit |a little |kind of |kinda |really |super |so )?"
    private val SLEEPY = Regex("\\b(sleepy power|a little sleepy|${I_AM}(sleepy|tired)|ya+wn|eyes are getting heavy|it's (so )?late|moon is up|stars look sleepy|be dreaming|blanket time)\\b")
    private val HUNGRY = Regex("\\b(rumbling|use a snack|belly growling|snack after this|${I_AM}(hungry|starving)|starving|(tummy|belly)('s| is) empty|empty (tummy|belly)|bowl looks)\\b")

    /**
     * False if the line says she is sleepy or hungry when her state says otherwise. Treat it like a failed
     * isGrounded(). Use the same time, hunger and energy that were sent to the model.
     */
    fun fitsState(say: String, event: String, time: String, hunger: Int, energy: Int): Boolean {
        val s = say.lowercase()
        if (SLEEPY.containsMatchIn(s) && energy >= 25 && time != "late_night" && event != "goodnight" && event != "sleepy") return false
        if (HUNGRY.containsMatchIn(s) && hunger < 60 && event != "hungry" && event != "fed") return false
        return true
    }
}
