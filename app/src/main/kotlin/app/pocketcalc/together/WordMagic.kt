package app.pocketcalc.together

/**
 * Words that set off a little moment over the chat ("love you", "good night", a hug), worked out on this phone. Only
 * short messages that are mostly that word, and never upset or negated ones: hearts over "I don't love this" would
 * spoil the magic. No Android here.
 */
enum class WordMagic(pattern: String) {
    PARTY("happy (birthday|bday|anniversary|new year)|merry christmas|congrats|congratulations|piranthanaal|பிறந்தநாள்|வாழ்த்து|🎉|🥳|🎂"),
    NIGHT("good ?night|gud ?nite?|good ?nite|sweet dreams|sleep (well|tight)|இனிய இரவு|🌙|😴"),
    MORNING("good ?morning|gud ?mrng|gm|rise and shine|காலை வணக்கம்|🌞|☀️"),
    KISS("kiss(es)?|muah+|mwah+|umma+h?|mutham|முத்தம்|உம்மா|😘|💋|😗|😚"),
    HUG("hugs?|hugging|cuddles?|kattipudi|அணைப்பு|🤗|🫂"),
    LOVE("(love|luv|lub) (you|u|ya)|i love|love uu+|ily|miss (you|u)|missing you|kadhal|kaadhal|காதல்|❤️|🥰|😍|💕|💖"),
    LAUGH("(ha){2,}h?|(he){2,}h?|lo+l+|lmao+|rofl|😂|🤣");

    // Letters on neither side: "gm" isn't in "ogm". Emoji need no edges.
    private val words = Regex("(?<![\\p{L}\\p{M}])($pattern)(?![\\p{L}\\p{M}])", RegexOption.IGNORE_CASE)

    companion object {
        private const val MOST = 80
        private val SPOILED = Regex(
            "(?<![\\p{L}])(not|don'?t|dont|never|no|hate|angry|mad|stop|annoyed|sorry|sad|cry|crying|illa|illai|venam|vendam)(?![\\p{L}])|😡|😠|😢|😭|💔|⚠️",
            RegexOption.IGNORE_CASE,
        )

        /** The moment [text] sets off, or null. The rarest first: "good night, love you" is a good night. */
        fun of(text: String): WordMagic? {
            if (text.length > MOST || SPOILED.containsMatchIn(text)) return null
            return entries.firstOrNull { it.words.containsMatchIn(text) }
        }
    }
}
