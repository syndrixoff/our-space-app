package app.pocketcalc.mind

import android.content.Context
import app.pocketcalc.call.CallPlayer
import app.pocketcalc.data.MessageStore
import app.pocketcalc.data.Recordings
import app.pocketcalc.media.VoiceClip
import app.pocketcalc.pet.ChatLine
import app.pocketcalc.pet.LfmTalk
import app.pocketcalc.pet.PetModelHost
import app.pocketcalc.pet.Said
import app.pocketcalc.pet.SosCalm
import java.time.ZoneId

/** Something shown to Mochi: a photo, or a video's pictures and sound. The first picture stands for it on the screen. */
class Shown(val kind: String, val pictures: List<ByteArray>, val sound: ShortArray? = null)

/** Who is talking with whom, and whether she may read the chat ([reads]: both partners agreed). */
class Company(val pet: String, val species: String, val you: String, val partner: String, val reads: Boolean)

/**
 * Mochi in conversation: what she sees, hears, remembers and answers, all on this phone. Words that must not be left to a
 * model, and everything during an SOS, get fixed answers. Slow: call off the main thread. Nothing is logged.
 */
class Mind(private val context: Context, private val store: MessageStore, private val recordings: () -> Recordings?) {
    val memories = Memories(store.db)

    /**
     * Her answer to [said], streamed to [soFar], and kept in the talk with what was said. Null if she can't think now: then
     * nothing is kept, so it can be sent again.
     */
    fun answer(said: String, shown: Shown?, spoken: Boolean, who: Company, soFar: (String) -> Unit): String? {
        val now = System.currentTimeMillis()
        val fixed = if (SosCalm.active(now)) CALM else LfmTalk.fixedAnswer(said)
        val seen = if (shown == null || fixed != null) null else look(shown) ?: return null
        // What's said inside a video can be a cry for help too.
        val words = fixed ?: seen?.let { LfmTalk.fixedAnswer(it) } ?: think(said, seen, who, now, soFar) ?: return null
        memories.said(now, true, said, shown?.kind ?: if (spoken) "voice" else null, shown?.pictures?.firstOrNull(), seen)
        memories.said(System.currentTimeMillis(), false, words)
        if (seen != null && who.reads) memories.keep(Memories.SHOWN, now, true, listOf(said, seen).filter { it.isNotBlank() }.joinToString(" "), Finder.kept(context, "$said $seen"), null)
        return words
    }

    /** She can answer this recording from its sound, and danger can be heard in it (Alarm). Others are written down first. */
    fun hears(clip: VoiceClip): Boolean = PetModelHost.hears && Finder.hears(context) && clip.durationMs <= HEARS_MS

    /**
     * Her answer to something said aloud, from the sound itself: nobody waits for it to be written down. The recording is kept
     * in the vault until [writeDownTalk] has done that, after the talk. Null if she can't answer now: then nothing is kept.
     */
    fun answer(clip: VoiceClip, who: Company, soFar: (String) -> Unit): String? {
        val now = System.currentTimeMillis()
        val words = if (SosCalm.active(now)) CALM else {
            val sound = Media.voice(clip.data)?.takeIf { it.isNotEmpty() } ?: return null
            val vector = if (Alarm.wake(context)) Finder.asked(context, sound) else null
            // If it can't be checked, or she can't make sense of the sound, it is written down first after all.
            vector?.let { Alarm.answer(it) ?: think("", null, who, now, soFar, sound, it) } ?: return if (!PetModelHost.talks) null else
                Ears.hear(context, sound)?.joinToString(" ") { it.text }?.takeIf { it.isNotBlank() }?.let { answer(it, null, true, who, soFar) }
        }
        memories.said(now, true, "", "voice", sound = clip.data)
        memories.said(System.currentTimeMillis(), false, words)
        return words
    }

    /**
     * Writes down one thing said aloud to her, so she can remember it ([remember]: she may) and check it: words that must not be
     * left to a model get their fixed answer now, after her own. False when there is nothing left to do.
     */
    @Synchronized
    fun writeDownTalk(remember: Boolean): Boolean {
        if (!Ears.can(context) || PetModelHost.wanted) return false
        val (id, at, clip) = memories.unwritten(unheard) ?: return false
        val heard = Media.voice(clip)?.let { Ears.hear(context, it) }
        if (heard == null) return true.also { unheard += id }
        val words = heard.joinToString(" ") { it.text }.trim()
        val fixed = LfmTalk.fixedAnswer(words)
        val keep = remember && fixed == null && words.length >= WORTH_CHARS
        if (memories.written(id, at, words, keep, if (keep) Finder.kept(context, words) else null) && fixed != null && memories.replyTo(id) != fixed && !SosCalm.active(System.currentTimeMillis()))
            memories.said(System.currentTimeMillis(), false, fixed)
        return true
    }

    /** Said aloud but couldn't be written down: tried again the next time the app is unlocked. */
    private val unheard = HashSet<Long>()

    private fun think(said: String, seen: String?, who: Company, now: Long, soFar: (String) -> Unit, sound: ShortArray? = null, heard: ByteArray? = null): String? {
        val before = memories.talk(TURNS * 2)
        val zone = ZoneId.systemDefault()
        val chat = if (who.reads) chat() else emptyList()
        // What the prompt shows already isn't worth remembering again.
        val shown = LfmTalk.recent(chat, who.you, who.partner, zone).joinToString("\n")
        // Something said aloud has no words yet: its sound does the asking ([heard]).
        val asked = if (heard != null) "" else if (said.length >= SHORT) said else listOfNotNull(before.lastOrNull { it.mine }?.text, said, seen).joinToString(" ")
        val old = if (who.reads && (heard != null || asked.isNotBlank())) memories.find(asked, heard ?: Finder.asked(context, asked), who.you, who.partner).filterNot { old -> old.text.take(LfmTalk.LINE_CHARS) in shown || before.any { it.text.length >= WORTH_CHARS && it.text in old.text } } else emptyList()
        val system = LfmTalk.system(who.pet, who.species, who.you, who.partner, chat, now, zone, old)
        return PetModelHost.talk(system, LfmTalk.examples(who.partner) + turns(before), told(said, seen), who.pet, now.toInt(), sound) { soFar(it); true }
    }

    /** What she makes of it, marked as a guess; null if she couldn't look. */
    private fun look(shown: Shown): String? {
        val pictures = shown.pictures.map { PetModelHost.see(it) ?: return null }.distinct()
        val said = shown.sound?.let { Ears.hear(context, it) }?.joinToString(" ") { it.text }?.take(HEARD_CHARS)
        return buildString {
            append(if (shown.kind == "video") "The video seems to show: " else "The photo seems to show: ").append(pictures.joinToString(" "))
            if (!said.isNullOrBlank()) append(" Someone in it says: \"$said\"")
        }
    }

    /** The couple's latest messages, with what she heard or saw in them where she has been through them. */
    private fun chat(): List<ChatLine> {
        val latest = store.latest(LATEST).filterNot { it.media }
        val taken = memories.taken(latest.filter { it.kind != null }.map { it.id })
        return latest.map { m ->
            ChatLine(m.fromMe, m.sentAt, when (m.kind) {
                "voice" -> taken[m.id]?.let { "(voice message) $it" } ?: "(sent a voice message)"
                "photo" -> taken[m.id]?.let { "(sent a photo that seems to show: $it)" } ?: "(sent a photo)"
                else -> m.text
            })
        }
    }

    /**
     * Goes through a few messages she hasn't been through yet. False when there's nothing left she can do now. Only while
     * the app is open and nobody waits for her: the caller sees to that, and asks again for the next few.
     */
    fun read(): Boolean {
        if (!Finder.can(context)) return false
        val kinds = buildSet { if (Ears.can(context) && !PetModelHost.wanted) add("voice"); if (PetModelHost.talks) add("photo") }
        val next = memories.unread(FEW, kinds, failed)
        val first = next.firstOrNull() ?: return readCall()
        // Voice and photos are slow: one at a time, so she can stop in between.
        for (message in if (first.kind == null) next.takeWhile { it.kind == null } else listOf(first)) {
            var picture: ByteArray? = null
            val text = when (message.kind) {
                null -> message.text.takeIf { it.length >= WORTH_CHARS }
                "voice" -> bytes(message)?.let(Media::voice)?.let { Ears.hear(context, it) }?.joinToString(" ") { it.text }
                    .also { if (it == null) failed += message.id } ?: continue
                else -> bytes(message)?.also { picture = it }?.let(PetModelHost::see).also { if (it == null) failed += message.id } ?: continue
            }?.takeIf { it.isNotBlank() }
            // A photo is found by what is in it, not only by what she made of it.
            val vector = text?.let { words -> picture?.let { Finder.kept(context, it) } ?: Finder.kept(context, words) ?: return false }
            memories.keep(message, text, vector)
        }
        return true
    }

    /** One side of a recorded call into her memory, sentence by sentence. False when there is none left. */
    private fun readCall(): Boolean {
        val recordings = recordings() ?: return false
        val (call, mine) = recordings.unread() ?: return false
        // All of them first: a side is remembered whole or not at all, never twice.
        val lines = (if (mine) call.mine else call.theirs).orEmpty().filter { it.text.length >= WORTH_CHARS }
        val vectors = lines.map { Finder.kept(context, it.text) ?: return false }
        lines.forEachIndexed { i, line -> memories.keep(Memories.CALL, call.at + line.fromMs, mine, line.text, vectors[i], call.id) }
        recordings.markRead(call.id, mine)
        return true
    }

    /**
     * Writes down what this phone's owner said in one recorded call, after the call, a few minutes at a time. False when
     * there is nothing to do. You both agreed to this for that call, so it doesn't wait for "read our chat".
     */
    fun writeDownCall(): Boolean {
        val recordings = recordings() ?: return false
        if (!Ears.can(context) || PetModelHost.wanted) return false
        val id = recordings.unheard() ?: return false
        val words = Ears.withRoom(context) {
            CallPlayer.packets(recordings.track(id, mine = true)).chunked(PACKETS).flatMapIndexed { i, some ->
                // Someone wants to talk to her: a long call waits, and is done from the start another time.
                if (PetModelHost.wanted) return@withRoom null
                val start = i * PACKETS * 20L
                val heard = Media.voice(CallPlayer.join(some))?.let { Ears.hear(context, it) } ?: return@withRoom null
                heard.map { Heard(start + it.fromMs, start + it.toMs, it.text) }
            }
        } ?: return false
        recordings.heard(id, sentences(words))
        return true
    }

    /** Forgets the chat and calls she looked through. The messages and recordings stay. */
    fun forget() {
        memories.forget()
        recordings()?.forgotten()
    }

    /** Couldn't be taken in: tried again the next time the app is unlocked. */
    private val failed = java.util.Collections.synchronizedSet(HashSet<Long>())

    private fun bytes(message: Unread): ByteArray? = message.uid?.let { uid ->
        store.db.rawQuery("SELECT data FROM attachments WHERE uid = ?", arrayOf(uid)).use { if (it.moveToFirst()) it.getBlob(0) else null }
    }

    companion object {
        /** The talk with her is on the screen: nothing is written down or remembered until it is closed. */
        @Volatile var talking = false

        /** Said during an SOS, with no AI. */
        const val CALM = "I'm right here with you. Stay where you're safe, and call 112 if you need help now."
        private const val TURNS = 3
        private const val HEARS_MS = 30_000L
        /** Stands for something said aloud that has no words yet. */
        private const val ALOUD = "(a voice message)"
        private const val LATEST = 60
        private const val SHORT = 25
        private const val FEW = 8
        private const val WORTH_CHARS = 12
        /** Five minutes of 20 ms packets. */
        private const val PACKETS = 5 * 60 * 50
        /** The speech model cuts anywhere; a line to read, play or remember should be a whole sentence. */
        internal fun sentences(words: List<Heard>): List<Heard> = buildList {
            for (piece in words) {
                val last = lastOrNull()
                if (last == null || last.text.last() in ".?!" || last.text.length > LINE || piece.fromMs - last.toMs > PAUSE_MS) add(piece)
                else set(lastIndex, Heard(last.fromMs, piece.toMs, last.text + " " + piece.text))
            }
        }

        private const val LINE = 200
        private const val PAUSE_MS = 2_000L
        private const val HEARD_CHARS = 500

        /** What was said as the model reads it, with what she saw. */
        fun told(said: String, seen: String?): String = if (seen == null) said else listOf(said.ifBlank { "Look at this!" }, "($seen)").joinToString(" ")

        /** The last turns, each with its answer; anything without one is left out. */
        fun turns(rows: List<TalkRow>): List<Said> = rows.zipWithNext().filter { (a, b) -> a.mine && !b.mine }.map { (a, b) -> Said(told(a.text, a.seen).ifBlank { ALOUD }, b.text) }
    }
}
