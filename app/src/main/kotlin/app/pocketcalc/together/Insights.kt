package app.pocketcalc.together

/**
 * Mood insights: how the words you send have felt, day by day, as a gentle trend.
 *
 * Each phone reads only its own owner's sent messages, on the phone itself; the text never goes
 * anywhere. What's shared is one small summary a day (an overall feeling and the strongest kind),
 * and only while both of you have switched insights on. Nothing is scored, nothing compares you,
 * and it never guesses at honesty or intent: it's a weather report, not a judge.
 *
 * Understands English, Tanglish (Tamil in Latin letters), Tamil script and emoji.
 */
object Insights {
    enum class Feeling(val id: String, val emoji: String, val label: String, val weight: Double) {
        JOY("joy", "😊", "joyful", 1.0),
        LOVE("love", "🥰", "loving", 1.0),
        CALM("calm", "😌", "calm", 0.5),
        TIRED("tired", "🥱", "tired", -0.3),
        STRESS("stress", "😰", "stressed", -0.8),
        SAD("sad", "😔", "low", -1.0),
        ANGRY("angry", "😤", "upset", -1.0);

        companion object {
            fun of(id: String?): Feeling? = entries.firstOrNull { it.id == id }
        }
    }

    /** One day's summary: overall feeling from -100 (heavy) to 100 (bright), and the strongest kind. */
    data class Day(val valence: Int, val top: Feeling?, val messages: Int)

    private val WORDS: Map<String, Feeling> = buildMap {
        fun add(feeling: Feeling, vararg words: String) = words.forEach { put(it, feeling) }
        add(
            Feeling.JOY, "happy", "glad", "yay", "yayy", "great", "awesome", "amazing", "fun", "lol", "haha", "hahaha", "hehe", "excited",
            "best", "nice", "super", "semma", "sema", "jolly", "santhosham", "sandhosham", "santhoshama", "magizhchi", "magilchi", "mass",
            "wow", "cool", "perfect",
        )
        add(
            Feeling.LOVE, "love", "luv", "lub", "miss", "missing", "darling", "dear", "baby", "babe", "honey", "sweetheart", "cutie", "cute",
            "kiss", "hug", "hugs", "kadhal", "kaadhal", "anbu", "chellam", "chella", "kutty", "kutti", "kannu", "thangam", "uyir", "ammu", "adore",
        )
        add(Feeling.CALM, "okay", "ok", "fine", "relaxed", "peaceful", "chill", "calm", "alright", "seri", "sari", "paravala", "parava", "nimmathi")
        add(Feeling.TIRED, "tired", "sleepy", "sleep", "exhausted", "bored", "thookam", "thukkam", "tukkam", "tharuthu", "dull", "lazy", "yawn")
        add(
            Feeling.STRESS, "stress", "stressed", "tension", "worried", "worry", "scared", "afraid", "anxious", "nervous", "pressure",
            "bayam", "bayama", "panic", "deadline", "exam", "busy", "kashtam", "kastam", "problem",
        )
        add(
            Feeling.SAD, "sad", "cry", "crying", "upset", "hurt", "lonely", "alone", "depressed", "sogam", "kavalai", "azhuga",
            "aluga", "azhugai", "pain", "vali", "broken",
        )
        add(Feeling.ANGRY, "angry", "mad", "annoyed", "irritated", "hate", "kovam", "kobam", "kovama", "kadupu", "erichal", "furious")
    }

    // Tamil script stems: matched as prefixes, because Tamil words take many endings.
    private val TAMIL: List<Pair<String, Feeling>> = listOf(
        "சந்தோஷ" to Feeling.JOY, "மகிழ்" to Feeling.JOY, "சூப்பர்" to Feeling.JOY,
        "காதல்" to Feeling.LOVE, "அன்பு" to Feeling.LOVE, "செல்ல" to Feeling.LOVE, "முத்த" to Feeling.LOVE, "தங்க" to Feeling.LOVE,
        "நிம்மதி" to Feeling.CALM, "பரவாயில்ல" to Feeling.CALM,
        "தூக்க" to Feeling.TIRED, "களைப்" to Feeling.TIRED,
        "பயம" to Feeling.STRESS, "பய" to Feeling.STRESS, "கஷ்ட" to Feeling.STRESS, "டென்ஷன்" to Feeling.STRESS,
        "சோக" to Feeling.SAD, "கவலை" to Feeling.SAD, "அழு" to Feeling.SAD, "வலி" to Feeling.SAD,
        "கோப" to Feeling.ANGRY, "எரிச்சல்" to Feeling.ANGRY,
    )

    private val EMOJI: Map<String, Feeling> = buildMap {
        fun add(feeling: Feeling, vararg list: String) = list.forEach { put(it, feeling) }
        add(Feeling.JOY, "😂", "🤣", "😊", "😁", "😄", "😃", "😆", "🥳", "🎉", "😎", "👍", "✨")
        add(Feeling.LOVE, "❤", "❤️", "😍", "🥰", "😘", "💕", "💖", "💗", "💓", "💞", "💘", "😙", "🤗", "💋", "♥")
        add(Feeling.CALM, "🙂", "😌", "☺", "☺️", "🙏")
        add(Feeling.TIRED, "😴", "🥱", "😪")
        add(Feeling.STRESS, "😰", "😟", "😥", "😨", "😬", "😓")
        add(Feeling.SAD, "😢", "😭", "😔", "😞", "💔", "🥺", "😿", "☹", "☹️", "🙁")
        add(Feeling.ANGRY, "😡", "😤", "🤬", "😠", "👿")
    }

    private val NEGATIONS = setOf("not", "no", "never", "dont", "don't", "isnt", "isn't", "illa", "illai", "ille", "venam", "vendam")
    /** Negations written after the word, in Tanglish and Tamil script: "kovam illa", "கோபம் இல்லை", "panic panna koodadhu". */
    private val AFTER = setOf(
        "illa", "illai", "ille", "koodadhu", "kudadhu", "koodathu", "kudathu", "venam", "venaam", "vendam",
        "இல்லை", "இல்ல", "இல்லே", "வேண்டாம்", "வேணாம்", "கூடாது",
    )
    /** Small words that can come between a word and its negation: "happy ah illa", "kavalai pada vendam". */
    private val BETWEEN = setOf("ah", "a", "aa", "aaga", "panna", "pada")
    private val TOKEN = Regex("[\\p{L}\\p{M}']+")

    /** The feelings in one message, counted. */
    fun feelings(text: String): Map<Feeling, Int> {
        val counts = HashMap<Feeling, Int>()
        val lower = text.lowercase()
        val tokens = TOKEN.findAll(lower).map { it.value }.toList()
        for ((i, token) in tokens.withIndex()) {
            val feeling = WORDS[token] ?: TAMIL.firstOrNull { token.startsWith(it.first) }?.second ?: continue
            // "not happy", "happy illa": a negated bright word counts as a low one; a negated low word counts for nothing.
            val negated = tokens.getOrNull(i - 1) in NEGATIONS || tokens.getOrNull(i + 1) in AFTER ||
                (tokens.getOrNull(i + 1) in BETWEEN && tokens.getOrNull(i + 2) in AFTER)
            val counted = when {
                !negated -> feeling
                feeling.weight > 0 -> Feeling.SAD
                else -> null
            } ?: continue
            counts[counted] = (counts[counted] ?: 0) + 1
        }
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val single = String(Character.toChars(cp))
            EMOJI[single]?.let { counts[it] = (counts[it] ?: 0) + 1 }
            i += Character.charCount(cp)
        }
        return counts
    }

    /** A day's summary from the messages sent that day; null when there's nothing to go on. */
    fun summarize(texts: List<String>): Day? {
        if (texts.isEmpty()) return null
        val total = HashMap<Feeling, Int>()
        for (text in texts) for ((feeling, n) in feelings(text)) total[feeling] = (total[feeling] ?: 0) + n
        val hits = total.values.sum()
        if (hits == 0) return Day(0, null, texts.size)
        val valence = total.entries.sumOf { it.key.weight * it.value } / hits
        val top = total.entries.maxWith(compareBy<Map.Entry<Feeling, Int>> { it.value }.thenBy { -it.key.ordinal }).key
        return Day((valence * 100).toInt().coerceIn(-100, 100), top, texts.size)
    }
}
