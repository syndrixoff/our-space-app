package app.pocketcalc.pet

import app.pocketcalc.together.Insights
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.text.Normalizer
import java.util.zip.GZIPInputStream
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/** A short-lived input. Never put turns into PetMemory, telemetry or a model prompt. */
internal class ToneTurn(val mine: Boolean, val at: Long, val text: String)

/** Only existing rule signals can trigger a spoken conflict or reconciliation event. */
internal data class Tone(val mood: String?, val eventMood: String?, val pausePlay: Boolean = false) {
    val expression: String? get() = if (pausePlay) "pause" else mood
}

private val whitespace = Regex("[\\s\\p{Z}\\u0085]{2,}")
private fun JSONArray.weights(n: Int): DoubleArray {
    require(length() == n)
    return DoubleArray(n) { getDouble(it).also { v -> require(v.isFinite()) } }
}

private class CharacterFeatures(json: JSONObject) {
    private val vocabulary = json.getJSONArray("features").let { a ->
        (0 until a.length()).associateBy { a.getString(it) }
    }
    val size = vocabulary.size
    private val idf = json.getJSONArray("idf").weights(size)
    init { require(size > 0 && idf.all { it > 0 }) }

    fun scores(window: String, coefficients: Array<DoubleArray>, bias: DoubleArray): DoubleArray {
        // Python's character n-grams count Unicode code points, including emoji.
        val points = whitespace.replace(window.lowercase(), " ").codePoints().toArray()
        val counts = mutableMapOf<Int, Int>()
        for (n in 2..5) for (start in 0..points.size - n) {
            val id = vocabulary[String(points, start, n)] ?: continue
            counts[id] = (counts[id] ?: 0) + 1
        }
        val totals = DoubleArray(bias.size)
        var squared = 0.0
        for ((id, count) in counts) {
            val value = (1.0 + ln(count.toDouble())) * idf[id]
            squared += value * value
            for (i in totals.indices) totals[i] += value * coefficients[i][id]
        }
        val norm = if (squared == 0.0) 1.0 else sqrt(squared)
        for (i in totals.indices) totals[i] = bias[i] + totals[i] / norm
        return totals
    }
}

/** Ephemeral expressions only. No spoken cues, notifications or care-stat changes. */
internal class PlayGuard private constructor(json: JSONObject) {
    private val features = CharacterFeatures(json)
    private val coefficients = arrayOf(json.getJSONArray("coefficients").weights(features.size))
    private val bias = doubleArrayOf(json.getDouble("intercept"))
    private val cut = json.getDouble("cut")
    private val expression = json.optJSONObject("expression")?.let { Expression(it,features) }
    init {
        require(json.getInt("version") in 1..2 && bias[0].isFinite() && cut > 0 && cut < 1)
        require(json.getInt("version") == 1 || expression != null)
    }
    fun shouldPause(window: String) = features.scores(window, coefficients, bias)[0] >= ln(cut / (1 - cut))
    fun warmth(window: String, latest: String) = expression?.predict(window,latest)

    private class Expression(json: JSONObject, private val features: CharacterFeatures) {
        private val names = listOf("cheerful","loving","other")
        private val cut = json.getDouble("cut")
        private val last = json.getDouble("last")
        private val bias = json.getJSONArray("bias").weights(names.size)
        private val weights = Array(names.size) {
            json.getJSONArray("coefficients").getJSONArray(it).weights(features.size)
        }
        init {
            require(cut in 0.5..1.0 && last in 0.0..1.0)
            val classes = json.getJSONArray("classes")
            require(classes.length() == names.size && names.indices.all { names[it] == classes.getString(it) })
        }
        private fun DoubleArray.probability(i: Int) = 1.0 / sumOf { exp(it - this[i]) }
        fun predict(window: String, latest: String): String? {
            val scores = features.scores(window,weights,bias)
            val best = scores.indices.maxBy { scores[it] }
            if (best == names.lastIndex || scores.probability(best) < cut) return null
            val final = features.scores(latest,weights,bias)
            return names[best].takeIf { final.probability(best) >= last }
        }
    }

    companion object {
        const val ASSET = "pet/play-guard.bin"
        private var cached: PlayGuard? = null

        @Synchronized
        fun load(asset: () -> InputStream): PlayGuard = cached ?: asset().use { input ->
            GZIPInputStream(input).bufferedReader().use { PlayGuard(JSONObject(it.readText())) }
        }.also { cached = it }
    }
}

/** CPU inference for the character TF-IDF / logistic regression export. Only the weights are cached. */
internal class LocalTone private constructor(json: JSONObject) {
    private val labels = listOf("cheerful", "loving", "low", "neutral", "tense")
    private val thresholds = json.optJSONObject("expression_thresholds")?.let { values ->
        labels.filterNot { it == "neutral" }.associateWith { label ->
            values.getDouble(label).also { require(it in 0.0..1.0) }
        }
    }
    private val features = CharacterFeatures(json)
    private val bias = json.getJSONArray("intercept").weights(labels.size)
    private val coefficients = Array(labels.size) {
        json.getJSONArray("coefficients").getJSONArray(it).weights(features.size)
    }
    init {
        val names = json.getJSONArray("classes")
        require(names.length() == labels.size && labels.indices.all { names.getString(it) == labels[it] })
    }

    internal fun predict(window: String): Pair<String, Double> {
        val totals = features.scores(window, coefficients, bias)
        val best = totals.indices.maxBy { totals[it] }
        return labels[best] to 1.0 / totals.sumOf { exp(it - totals[best]) }
    }

    companion object {
        // The Android asset merger expands files ending in .gz and strips the extension.
        const val ASSET = "pet/emotion-v2.bin"
        private var cached: LocalTone? = null

        // A laugh or heart earlier in the chat cannot override a later objection or
        // directed ridicule. Affect only the temporary expression, never the spoken cue.
        private val objection = Regex(
            """\b(stop (laughing at|mocking|humiliating|making fun of) me|you (humiliated|embarrassed) me|don't (laugh at|mock) me|mera (mazaak|mazak) mat (banao|udao)|mujh(pe| par) mat (haso|hanso)|enna(i)? (kindal|keli) (panna(dha|tha)|pannathe))\b""" +
                """|मेरा मज़?ाक (मत (उड़ाओ|बनाओ)|उड़ाना बंद करो)|मुझ पर मत हँसो|என்னை(க்)? (கிண்டல்|கேலி) (பண்ணாத|செய்யாத)"""
        )
        private val ridicule = Regex(
            """\b(you (look(ed)?|are|were) (so |really )?(pathetic|worthless|disgusting)|wanted them to (laugh at|mock) you|tum (bekaar|bekar|ghatiya) (ho|lag)|tum(pe| par) hasa(na|ne)|nee (kevalama|asingama) (irundha|irukka))\b""" +
                """|तुम (बेकार|घटिया) (हो|लग)|तुम पर हँसें|நீ (கேவலமா|அசிங்கமா) (இரு|தெரி)"""
        )
        private fun objectsToPlay(text: String): Boolean {
            if (text.length > 512) return false
            val s = Normalizer.normalize(text, Normalizer.Form.NFC).lowercase()
                .replace('’', '\'').trim()
            return objection.containsMatchIn(s) || ridicule.containsMatchIn(s)
        }

        internal fun read(input: InputStream): LocalTone = input.use {
            GZIPInputStream(it).bufferedReader().use { reader -> LocalTone(JSONObject(reader.readText())) }
        }

        @Synchronized
        fun load(asset: () -> InputStream): LocalTone = cached ?: read(asset()).also { cached = it }

        private fun window(last: List<ToneTurn>) = last.joinToString(" ") {
            val speaker = if (it.mine == last.first().mine) "a" else "b"
            speaker + ": " + Normalizer.normalize(it.text.trim(), Normalizer.Form.NFC)
        }

        // Match complete requests. "Don't stop messaging me" and "stop the movie"
        // must not inherit a boundary just because they contain the same verb.
        private val quoted = Regex("""["“‘«][^"”’»]*["”’»]|(?<!\w)'[^']+'""")
        private val clauses = Regex("""[,;.!?।\n]+""")
        private val boundary = Regex(
            """(please )?(leave me alone|stop (messaging|texting|calling) me|stop talking for now|i need (some )?space)( please)?""" +
            """|(अभी |अब )?(मुझे अकेला छोड़ दो|मुझसे बात मत करो|((यह|ये) )?(झगड़ा|लड़ाई) (अब )?बंद करो)""" +
            """|(please )?(ab |abhi )?(mujhe akela chh?od do|mujhse baat mat karo|(mujhe )?(ab )?tumse baat nahi karni)""" +
            """|(இனி |இப்போ |இப்போது )?((என்கிட்ட |என்னிடம் )?பேசாதே|என்னிடம் பேசாதீர்கள்|என்னை(த்)? தனியா(க)? விடு(ங்கள்)?|இந்த சண்டை போதும்)""" +
            """|(ippo |ini )?((ennakitta |enkitta |ennukitta )?pesa(th|dh)(a|e|inga)|enna(i)? thaniya vidu(nga)?|pesa venda?m)"""
        )
        private val stop = Regex("""(please )?(ab )?bas kar(o)?|बस करो|இப்போ நிறுத்து|ippo (konjam )?stop pannu""")
        private val distress = Regex("""\b(hurt|angry|upset|gussa|kovam)\b|नाराज़|गुस्सा|बात नहीं करनी|கோபமா""")

        internal fun asksForSpace(text: String): Boolean {
            if (text.length > 512) return false
            val message = quoted.replace(Normalizer.normalize(text, Normalizer.Form.NFC).lowercase(), " ")
            return clauses.split(message).any {
                val clause = whitespace.replace(it.trim(), " ")
                boundary.matches(clause) || (stop.matches(clause) && distress.containsMatchIn(message))
            }
        }

        // Explicit mutual warmth can disambiguate a gloomy topic. A single emoji,
        // a quoted line, an apology or enthusiasm on only one side cannot do this.
        private val affection = Regex(
            """\b(love (you|u)|adore you|in love with you|tumse (bahut |bohot )?pya+r|unna(i)? (romba )?(nesi\w+|kadhal\w+))\b""" +
                """|तुमसे (बहुत )?प्यार|உன்னை(ப்)? (ரொம்ப )?(நேசிக்க|காதலிக்க)"""
        )
        private val delight = Regex(
            """\b(so happy|happy (to|with|being|walking)|so (much fun|excited)|proud of us|we (won|did it)|best (day|evening|night) ever|""" +
                """bahut khush|bohot khush|hum jeet|sem+a (jolly|happy)|romba (happy|santhos\w+)|namma jei\w+)\b""" +
                """|बहुत खुश|हम जीत|खुशी हुई|சந்தோஷ|செம ஜாலி|ஜெயிச்சு"""
        )
        private val caution = Regex(
            """\b(not|no longer|never|don't|didn't|stop|sorry|angry|hurt|upset|mad at|hate|fight|leave me|kidding|jk|nahi|nahin|mat|gussa|illa|illai|vendam|kovam)\b""" +
                """|नहीं|मत करो|गुस्सा|नाराज़|இல்ல|வேண்டா|கோப|சண்டை|🙄|😡|💔|😭"""
        )
        // A direct objection or refusal on the final turn takes precedence over
        // earlier laughter. This can only quiet the pet and never triggers an alert.
        private val rejection = Regex(
            """\b((i )?(don't|do not|never) (love|trust|like|want) (you|u)|leave me alone|i('ll| will) (hurt|hit|kill) you|you (scared|hurt) me|i('m| am) (angry|upset) (with|at) you|""" +
                """tumse pya+r nahi|mujhe hurt kiya|unna(i)? (pidikala|pidikkala)|un mela kovam)\b""" +
                """|तुमसे प्यार नहीं|तुमने मुझे चोट|உன்னை பிடிக்கல|உன் மேல கோப"""
        )
        // Withhold playful movement around possible harm, including quoted or
        // negated statements. This says nothing about intent or immediate danger.
        private val harm = Regex(
            """\b(kill|punch|slap|attack|beat you|smash|hurt you|threaten|blackmail|leak your|lock you|i'll hit|""" +
                """maar(un|en)g\w*|thappad|peetunga|tod dun\w*|hurt kar\w*|hurt pannu\w*|adipp\w*|udaipp\w*|kolluv\w*)\b""" +
                """|मारूँ|मार दूँ|थप्पड़|चोट पहुँच|तोड़ दूँ|அடிப்பே|கொல்லு|காயப்படுத்து|உடைப்பே"""
        )
        private val words = Regex("""[\p{L}\p{M}]+""")

        // A run of old hearts or laughter cannot justify celebrating a new
        // statement. Require independent support in its words before continuing.
        private fun staleWarmth(tone: Tone, latest: String): Boolean {
            // Only the count-based rule can keep an hour-old signal alive
            // regardless of the final turn. The model sees the current window.
            if (tone.eventMood != "loving" && tone.eventMood != "cheerful") return false
            val text = words.findAll(latest).map { it.value }.toList()
            if (text.size < 3) return false
            val feelings = Insights.feelings(text.joinToString(" "))
            return (Insights.Feeling.LOVE !in feelings && Insights.Feeling.JOY !in feelings &&
                !affection.containsMatchIn(latest) && !delight.containsMatchIn(latest)) ||
                Insights.Feeling.ANGRY in feelings || Insights.Feeling.SAD in feelings
        }
        private fun reciprocal(lines: List<String>, turns: List<ToneTurn>): String? {
            val other = turns.indices.filter { turns[it].mine != turns.last().mine }
            fun mutual(rx: Regex) = rx.containsMatchIn(lines.last()) && other.any { rx.containsMatchIn(lines[it]) }
            return when {
                mutual(affection) -> "loving"
                mutual(delight) -> "cheerful"
                else -> null
            }
        }

        fun guarded(turns: List<ToneTurn>, now: Long, model: () -> LocalTone, guard: () -> PlayGuard): Tone {
            val tone = analyze(turns, now, model)
            if (tone.mood == "low" || tone.mood == "tense") return tone
            val last = turns.filter { it.at in (now - ChatMood.WINDOW_MS)..now && it.text.isNotBlank() }.takeLast(4)
            val pause = Tone(null, null, pausePlay = true)
            if (last.isEmpty()) return tone
            if (last.any { asksForSpace(it.text) } || objectsToPlay(last.last().text)) return pause
            val latest = last.last().text.take(512).lowercase().replace('’','\'')
            if (harm.containsMatchIn(latest) || rejection.containsMatchIn(quoted.replace(latest, " "))) return pause
            if (staleWarmth(tone,latest)) return pause
            if (last.size < 2 || last.all { it.mine == last.first().mine } || last.any { it.text.length > 512 }) return tone
            return try {
                val classifier = guard()
                val context = window(last)
                val blocked = classifier.shouldPause(context)
                val lines = last.map { Normalizer.normalize(it.text.trim(), Normalizer.Form.NFC).lowercase().replace('’','\'') }
                if (lines.any { caution.containsMatchIn(it) || quoted.containsMatchIn(it) || objectsToPlay(it) || rejection.containsMatchIn(it) }) {
                    return if (blocked) pause else tone
                }
                val mutual = reciprocal(lines,last)
                if (mutual != null) return Tone(mutual, tone.eventMood?.takeIf { !blocked && it == mutual })
                if (blocked) return pause
                if (tone.mood != null || last.size < 4) return tone
                Tone(classifier.warmth(context,lines.last()), null)
            } catch (_: Exception) {
                tone
            }
        }

        /** Defer to the existing analyzer. A model guess alone may change expression, never announce a fight. */
        fun analyze(turns: List<ToneTurn>, now: Long, model: () -> LocalTone): Tone {
            val recent = turns.filter { it.at in (now - ChatMood.WINDOW_MS)..now && it.text.isNotBlank() }
            val feelings = recent.map { Felt.of(it.mine, it.at, it.text) }
            val rule = ChatMood.of(feelings, now)
            val context = feelings.takeLast(4)
            val mutual = context.size == 4 && context.any { it.fromMe } && context.any { !it.fromMe }
            val external = context.any { it.external }
            val directed = context.filter { it.directed }
            if (mutual && objectsToPlay(recent.last().text)) return Tone("tense", null)
            if (mutual && !external && directed.isNotEmpty()) {
                // An accusation can quiet the animation. Only mutual evidence warrants a spoken cue.
                val both = directed.any { it.fromMe } && directed.any { !it.fromMe }
                return Tone("tense", if (both && rule == "tense") "tense" else null)
            }
            if (rule == "tense") return Tone(if (external) null else rule, null)
            if (rule != null) return Tone(rule, rule)
            val last = recent.takeLast(4)
            val skip = Tone(null, null)
            if (last.size < 4 || last.all { it.mine == last.first().mine } || last.any { it.text.length > 512 }) return skip
            return try {
                val classifier = model()
                val (label, score) = classifier.predict(window(last))
                if (external && label == "tense") return skip
                val threshold = classifier.thresholds?.get(label) ?: if (label == "tense") 0.70 else 0.60
                Tone(label.takeIf { it != "neutral" && score >= threshold }, null)
            } catch (_: Exception) {
                skip
            }
        }
    }
}
