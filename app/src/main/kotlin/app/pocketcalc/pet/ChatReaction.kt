package app.pocketcalc.pet

/** A temporary expression, never a change to the pet's care stats. */
enum class ChatReaction(val mood: Mood?, val entry: Anim?, val quiet: Boolean = false) {
    NORMAL(null, null),
    PAUSE(Mood.CALM, null, true),
    TENSE(Mood.WORRIED, Anim.LOOK_AROUND, true),
    LOW(Mood.SAD, Anim.NUZZLE, true),
    LOVING(Mood.LOVING, Anim.HEART_EYES),
    JOY(Mood.HAPPY, Anim.DANCE),
    REST(Mood.SLEEPY, null, true),
    SOS(Mood.CALM, Anim.LOOK_AROUND, true);

    fun allowsWords(cue: PetCue): Boolean = when {
        cue == PetCue.SOS_SENT || cue == PetCue.SOS_RECEIVED -> true
        this == PAUSE || this == SOS -> false
        this == TENSE || this == LOW -> cue == PetCue.CHAT_TENSE && this == TENSE
        else -> true
    }

    fun resolve(request: Anim): Anim = when (this) {
        SOS -> Anim.LOOK_AROUND
        PAUSE -> when (request) {
            Anim.EAT, Anim.SLEEP, Anim.YAWN -> request
            else -> Anim.LOOK_AROUND
        }
        TENSE, LOW -> when (request) {
            Anim.LOOK_AROUND, Anim.EAT, Anim.SLEEP, Anim.YAWN -> request
            else -> Anim.NUZZLE
        }
        REST -> when (request) {
            Anim.EAT, Anim.SLEEP, Anim.YAWN, Anim.NUZZLE -> request
            else -> Anim.YAWN
        }
        else -> request
    }

    companion object {
        fun of(chat: String?, sos: Boolean, energy: Int, hour: Int): ChatReaction = when {
            sos -> SOS
            chat == "tense" -> TENSE
            chat == "low" -> LOW
            chat == "pause" -> PAUSE
            energy <= 20 || hour in 0..5 -> REST
            chat == "loving" -> LOVING
            chat == "cheerful" -> JOY
            else -> NORMAL
        }
    }
}
