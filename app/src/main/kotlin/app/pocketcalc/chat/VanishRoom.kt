package app.pocketcalc.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * One disappearing message. [goesAt] is when it's gone (on [VanishRoom]'s clock), once it has been read; null until
 * then. [photo] is a JPEG, or null for words.
 */
class VanishMessage(
    val id: String,
    val fromMe: Boolean,
    val body: String,
    val photo: ByteArray?,
    val width: Int,
    val height: Int,
    /** How long it stays once read. */
    val seconds: Int,
    val state: State,
    val goesAt: Long?,
    internal val since: Long,
) {
    enum class State { WAITING, DELIVERED, READ }

    internal fun with(state: State = this.state, goesAt: Long? = this.goesAt) =
        VanishMessage(id, fromMe, body, photo, width, height, seconds, state, goesAt, since)
}

/**
 * Disappearing messages. They exist here, in memory, and nowhere else: this class is given no database, no files, no
 * log and no model, and nothing that reads the chat (the pet, moods, words that set off a moment, the album, backups)
 * is given this class. What waits to be sent waits here too, already encrypted.
 *
 * So a full lock, a restart or the app being closed by Android ends them all here, read or not. Ours that the partner's
 * phone lost that way before reading them are sent again from here ([unreadByThem], [resend]). Otherwise each goes
 * [VanishMessage.seconds] after it's read: on both phones, as the reader's phone says when it was. Unread ones go
 * after a day. Safe to call from any thread. No Android here.
 */
class VanishRoom(private val clock: () -> Long) {
    /** An encrypted envelope waiting its turn. [messageId] is null for "I've read it". */
    class Waiting(val envelopeId: String, val messageId: String?, val sealed: ByteArray, val createdAt: Long)

    private val waiting = ArrayList<Waiting>()
    private val _messages = MutableStateFlow(emptyList<VanishMessage>())
    /** Oldest first. */
    val messages: StateFlow<List<VanishMessage>> = _messages

    /** How long the next ones you send stay. */
    @Volatile var seconds = DEFAULT_SECONDS

    /** Ours, just encrypted: shown at once, and waiting to go. */
    @Synchronized
    fun sent(payload: WirePayload.Vanish, photo: ByteArray?, envelope: Waiting) {
        waiting += envelope
        add(VanishMessage(payload.id, true, payload.body, photo, payload.width, payload.height, payload.seconds, VanishMessage.State.WAITING, null, clock()))
    }

    /** Theirs. The same one twice counts once. */
    @Synchronized
    fun received(payload: WirePayload.Vanish, photo: ByteArray?) {
        if (_messages.value.any { it.id == payload.id }) return
        add(VanishMessage(payload.id, false, payload.body, photo, payload.width, payload.height, payload.seconds, VanishMessage.State.DELIVERED, null, clock()))
    }

    private fun add(message: VanishMessage) {
        val all = _messages.value + message
        val dropped = all.take((all.size - MOST).coerceAtLeast(0))
        _messages.value = all.drop(dropped.size)
        dropped.forEach { it.photo?.fill(0) }
    }

    /** You're looking at theirs: its time starts. True the first time, when their phone should be told. */
    @Synchronized
    fun read(id: String): Boolean {
        val message = _messages.value.firstOrNull { it.id == id && !it.fromMe && it.goesAt == null } ?: return false
        start(setOf(message.id))
        return true
    }

    /** They've read these of ours: their time starts here too. */
    @Synchronized
    fun readByThem(ids: Set<String>) = start(_messages.value.filter { it.fromMe && it.goesAt == null && it.id in ids }.mapTo(HashSet()) { it.id })

    private fun start(ids: Set<String>) {
        if (ids.isEmpty()) return
        val now = clock()
        _messages.value = _messages.value.map { if (it.id in ids) it.with(VanishMessage.State.READ, now + it.seconds * 1_000L) else it }
    }

    @Synchronized
    fun queue(envelope: Waiting) {
        waiting += envelope
    }

    /** Ours that reached their phone but haven't been read there: gone from it if their app restarted since. */
    @Synchronized
    fun unreadByThem(): List<VanishMessage> = _messages.value.filter { it.fromMe && it.goesAt == null && it.state == VanishMessage.State.DELIVERED }

    /**
     * One of ours goes again (their phone lost it unread), freshly encrypted: it waits its turn as when it was new. Its
     * day still counts from when it was first sent. Their phone takes the same one only once.
     */
    @Synchronized
    fun resend(id: String, envelope: Waiting) {
        val message = _messages.value.firstOrNull { it.id == id && it.fromMe && it.goesAt == null }
        if (message == null || waiting.any { it.messageId == id }) {
            envelope.sealed.fill(0)
            return
        }
        waiting += envelope
        _messages.value = _messages.value.map { if (it.id == id) it.with(VanishMessage.State.WAITING) else it }
    }

    /** What's waiting to be sent, oldest first. */
    @Synchronized
    fun line(): List<Waiting> = waiting.toList()

    /** Their phone has it. */
    @Synchronized
    fun delivered(envelopeId: String) {
        val envelope = waiting.firstOrNull { it.envelopeId == envelopeId } ?: return
        waiting -= envelope
        envelope.sealed.fill(0)
        _messages.value = _messages.value.map { if (it.id == envelope.messageId && it.state == VanishMessage.State.WAITING) it.with(VanishMessage.State.DELIVERED) else it }
    }

    /** Takes away what's due. When the next one is due (on the clock), or null if none is. */
    @Synchronized
    fun sweep(): Long? {
        val now = clock()
        val (gone, left) = _messages.value.partition { due(it) <= now }
        if (gone.isNotEmpty()) {
            _messages.value = left
            gone.forEach { it.photo?.fill(0) }
            // One that never got out isn't sent after its day either.
            val ids = gone.mapTo(HashSet()) { it.id }
            waiting.removeAll { it.messageId in ids }
        }
        return left.minOfOrNull(::due)
    }

    private fun due(message: VanishMessage) = message.goesAt ?: (message.since + UNREAD_MS)

    /** All of it, now. */
    @Synchronized
    fun clear() {
        _messages.value.forEach { it.photo?.fill(0) }
        _messages.value = emptyList()
        waiting.forEach { it.sealed.fill(0) }
        waiting.clear()
    }

    companion object {
        const val DEFAULT_SECONDS = 60
        /** Ten seconds, a minute, five minutes, an hour. */
        val CHOICES = listOf(10, 60, 300, 3_600)
        const val UNREAD_MS = 24 * 60 * 60_000L
        private const val MOST = 100
    }
}
