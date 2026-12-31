package app.pocketcalc.chat

import org.json.JSONArray
import org.json.JSONObject

/**
 * What travels inside the Signal encryption. Only the two phones ever see it.
 * Delivery is confirmed by the partner's answer itself; [Delivered] is still understood from older versions.
 */
sealed interface WirePayload {
    /** [replyTo] is the id of the message this one answers, if any. Older versions ignore it. */
    data class Text(val id: String, val sentAt: Long, val body: String, val replyTo: String? = null) : WirePayload
    data class Delivered(val id: String) : WirePayload

    /** A position from the partner's live location sharing, which ends at [until]. */
    data class Location(
        val id: String,
        val at: Long,
        val lat: Double,
        val lon: Double,
        val accuracy: Float,
        val battery: Int,
        val until: Long,
    ) : WirePayload

    /** The partner stopped sharing their location. */
    data class LocationStop(val id: String, val at: Long) : WirePayload

    /** An emergency alert, with the position when the phone had one. */
    data class Sos(val id: String, val at: Long, val lat: Double?, val lon: Double?, val accuracy: Float?) : WirePayload

    /** Something either of you did for the shared pet; both phones replay these to get the same pet. */
    data class Pet(val id: String, val at: Long, val care: String, val species: String?, val name: String?) : WirePayload

    /** Something shared in "Us" (a daily answer, a mood, a date); [data] is a small JSON object. */
    data class Shared(val id: String, val at: Long, val kind: String, val data: String) : WirePayload

    /**
     * A voice message or a photo. [data] is the base64 of the Opus packets or the JPEG; [wave] is the
     * voice message's waveform (see Waveform). Inside Signal encryption like everything else.
     */
    data class Media(
        val id: String,
        val at: Long,
        val kind: String,
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val wave: String,
        val data: String,
    ) : WirePayload

    /**
     * A disappearing message (VanishRoom): [body], or a photo ([data], base64 JPEG). It stays [seconds] after it's
     * read. Neither phone ever stores it.
     */
    data class Vanish(
        val id: String, val at: Long, val seconds: Int, val body: String, val data: String? = null, val width: Int = 0, val height: Int = 0,
    ) : WirePayload

    /** Disappearing messages [of] were read just now: their time has started. */
    data class VanishRead(val id: String, val at: Long, val of: List<String>) : WirePayload

    /** "I'm calling you", with the call's own key for its audio. */
    data class CallOffer(val id: String, val at: Long, val key: String) : WirePayload

    /** The call ended, was declined, or the partner is busy. */
    data class CallEnd(val id: String, val at: Long, val reason: String) : WirePayload

    /** A piece of the partner's own voice from a call you both agreed to record ([of]); [data] is base64. */
    data class CallTrack(val id: String, val of: String, val part: Int, val parts: Int, val ms: Long, val data: String) : WirePayload

    /** What the partner said in it, written down on their phone (Recordings.write). */
    data class CallWords(val id: String, val of: String, val words: String) : WirePayload

    /** The partner deleted a recorded call: it goes here too. */
    data class CallForget(val id: String, val of: String) : WirePayload

    /**
     * A kind this version doesn't know yet, from a partner on a newer version. It is accepted and
     * skipped: refusing it would hold up every message queued behind it.
     */
    data class Unknown(val id: String, val type: String) : WirePayload

    fun encode(): ByteArray = when (this) {
        is Text -> JSONObject().put("t", "text").put("id", id).put("at", sentAt).put("body", body).apply { replyTo?.let { put("re", it) } }
        is Delivered -> JSONObject().put("t", "delivered").put("id", id)
        is Location -> JSONObject().put("t", "loc").put("id", id).put("at", at).put("lat", lat).put("lon", lon)
            .put("acc", accuracy.toDouble()).put("bat", battery).put("until", until)
        is LocationStop -> JSONObject().put("t", "loc-stop").put("id", id).put("at", at)
        is Sos -> JSONObject().put("t", "sos").put("id", id).put("at", at).apply {
            if (lat != null && lon != null) put("lat", lat).put("lon", lon).put("acc", (accuracy ?: 0f).toDouble())
        }
        is Pet -> JSONObject().put("t", "pet").put("id", id).put("at", at).put("care", care).apply {
            species?.let { put("species", it) }
            name?.let { put("name", it) }
        }
        is Shared -> JSONObject().put("t", "shared").put("id", id).put("at", at).put("kind", kind).put("data", data)
        is Media -> JSONObject().put("t", "media").put("id", id).put("at", at).put("kind", kind).put("ms", durationMs)
            .put("w", width).put("h", height).put("wave", wave).put("data", data)
        is Vanish -> JSONObject().put("t", "vanish").put("id", id).put("at", at).put("s", seconds).put("body", body)
            .apply { data?.let { put("data", it).put("w", width).put("h", height) } }
        is VanishRead -> JSONObject().put("t", "vanish-read").put("id", id).put("at", at).put("of", JSONArray(of))
        is CallOffer -> JSONObject().put("t", "call").put("id", id).put("at", at).put("key", key)
        is CallEnd -> JSONObject().put("t", "call-end").put("id", id).put("at", at).put("reason", reason)
        is CallTrack -> JSONObject().put("t", "call-track").put("id", id).put("of", of).put("part", part).put("parts", parts).put("ms", ms).put("data", data)
        is CallWords -> JSONObject().put("t", "call-words").put("id", id).put("of", of).put("words", words)
        is CallForget -> JSONObject().put("t", "call-forget").put("id", id).put("of", of)
        is Unknown -> throw IllegalStateException("unknown payloads are never sent")
    }.toString().encodeToByteArray()

    companion object {
        private const val MAX_BODY = 64 * 1024
        private val ID = Regex("[0-9a-f-]{36}")
        private val WORD = Regex("[a-z_]{1,16}")
        /** 32 bytes, base64. */
        private val KEY = Regex("[A-Za-z0-9+/]{43}=")
        private const val MAX_PARTS = 200
        private const val MAX_CALL_MS = 3 * 60 * 60_000L
        private const val MAX_PET_NAME = 40
        private const val MAX_SHARED = 4 * 1024
        /** Base64 of the largest photo or voice message: about 315 KB of bytes. */
        const val MAX_MEDIA_CHARS = 420_000
        val MEDIA_KINDS = setOf("voice", "photo")
        private val WAVE = Regex("[0-9a-f]{0,64}")

        fun decode(bytes: ByteArray): WirePayload {
            val text = bytes.decodeToString()
            require(shallow(text)) { "nested too deep" }
            val json = JSONObject(text)
            val id = json.getString("id")
            require(ID.matches(id)) { "invalid id" }
            return when (json.getString("t")) {
                "text" -> Text(
                    id, json.getLong("at"), json.getString("body").also { require(it.length <= MAX_BODY) { "message too long" } },
                    // A malformed reference is dropped, not a reason to refuse the message.
                    json.optString("re").takeIf { ID.matches(it) },
                )
                "delivered" -> Delivered(id)
                "loc" -> Location(
                    id, json.getLong("at"), latitude(json.getDouble("lat")), longitude(json.getDouble("lon")),
                    accuracy(json.getDouble("acc")), json.getInt("bat").coerceIn(-1, 100), json.getLong("until"),
                )
                "loc-stop" -> LocationStop(id, json.getLong("at"))
                "sos" -> if (json.has("lat") && json.has("lon")) {
                    Sos(id, json.getLong("at"), latitude(json.getDouble("lat")), longitude(json.getDouble("lon")), accuracy(json.optDouble("acc", 0.0)))
                } else {
                    Sos(id, json.getLong("at"), null, null, null)
                }
                "pet" -> Pet(
                    id, json.getLong("at"),
                    json.getString("care").also { require(WORD.matches(it)) { "invalid care" } },
                    json.optString("species").takeIf { it.isNotEmpty() }?.also { require(WORD.matches(it)) { "invalid species" } },
                    json.optString("name").takeIf { it.isNotEmpty() }?.also { require(it.length <= MAX_PET_NAME) { "name too long" } },
                )
                "shared" -> Shared(
                    id, json.getLong("at"),
                    json.getString("kind").also { require(WORD.matches(it)) { "invalid kind" } },
                    json.getString("data").also { require(it.length <= MAX_SHARED && shallow(it) && JSONObject(it).length() >= 0) { "invalid data" } },
                )
                "media" -> Media(
                    id, json.getLong("at"),
                    json.getString("kind").also { require(it in MEDIA_KINDS) { "invalid media kind" } },
                    json.optLong("ms", 0).also { require(it in 0..180_000) { "invalid duration" } },
                    json.optInt("w", 0).also { require(it in 0..8_192) { "invalid width" } },
                    json.optInt("h", 0).also { require(it in 0..8_192) { "invalid height" } },
                    json.optString("wave").also { require(WAVE.matches(it)) { "invalid wave" } },
                    json.getString("data").also { require(it.length in 1..MAX_MEDIA_CHARS) { "invalid media" } },
                )
                "vanish" -> Vanish(
                    id, json.getLong("at"),
                    json.getInt("s").also { require(it in 1..86_400) { "invalid time" } },
                    json.optString("body").also { require(it.length <= MAX_BODY) { "message too long" } },
                    json.optString("data").takeIf { it.isNotEmpty() }?.also { require(it.length <= MAX_MEDIA_CHARS) { "invalid media" } },
                    json.optInt("w", 0).also { require(it in 0..8_192) { "invalid width" } },
                    json.optInt("h", 0).also { require(it in 0..8_192) { "invalid height" } },
                )
                "vanish-read" -> VanishRead(
                    id, json.getLong("at"),
                    json.getJSONArray("of").let { a -> (0 until minOf(a.length(), 100)).map { a.getString(it) } }.filter(ID::matches),
                )
                "call" -> CallOffer(id, json.getLong("at"), json.getString("key").also { require(KEY.matches(it)) { "invalid key" } })
                "call-end" -> CallEnd(id, json.getLong("at"), json.getString("reason").also { require(WORD.matches(it)) { "invalid reason" } })
                "call-track" -> {
                    val parts = json.getInt("parts").also { require(it in 1..MAX_PARTS) { "invalid parts" } }
                    CallTrack(
                        id, recording(json), json.getInt("part").also { require(it in 0 until parts) { "invalid part" } }, parts,
                        json.getLong("ms").also { require(it in 0..MAX_CALL_MS) { "invalid duration" } },
                        json.getString("data").also { require(it.length in 1..MAX_MEDIA_CHARS) { "invalid track" } },
                    )
                }
                "call-words" -> CallWords(id, recording(json), json.getString("words").also { require(it.length <= MAX_MEDIA_CHARS) { "too many words" } })
                "call-forget" -> CallForget(id, recording(json))
                else -> Unknown(id, json.getString("t").take(32))
            }
        }

        /** Android reads nested JSON by calling itself, so thousands of brackets would end the app. Ours needs three. */
        internal fun shallow(text: String): Boolean {
            var depth = 0
            var quoted = false
            var escaped = false
            for (c in text) when {
                escaped -> escaped = false
                quoted -> if (c == '\\') escaped = true else if (c == '"') quoted = false
                c == '"' -> quoted = true
                c == '{' || c == '[' -> if (++depth > MAX_DEPTH) return false
                c == '}' || c == ']' -> depth--
            }
            return true
        }

        private const val MAX_DEPTH = 16

        private fun recording(json: JSONObject) = json.getString("of").also { require(ID.matches(it)) { "invalid recording" } }
        private fun latitude(value: Double) = value.also { require(it.isFinite() && it in -90.0..90.0) { "invalid latitude" } }
        private fun longitude(value: Double) = value.also { require(it.isFinite() && it in -180.0..180.0) { "invalid longitude" } }
        private fun accuracy(value: Double) = value.also { require(it.isFinite() && it >= 0) { "invalid accuracy" } }.coerceAtMost(100_000.0).toFloat()
    }
}
