package app.pocketcalc.chat

import app.pocketcalc.together.DailyQuestion
import app.pocketcalc.together.Kinds
import app.pocketcalc.together.LookBack
import app.pocketcalc.together.Moment
import app.pocketcalc.together.OnThisDay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import app.pocketcalc.location.SosSms
import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import app.pocketcalc.BuildConfig
import app.pocketcalc.background.Wake
import app.pocketcalc.call.CallSignal
import kotlin.math.abs
import app.pocketcalc.data.MessageStore
import app.pocketcalc.pairing.Invite
import app.pocketcalc.pairing.PairCode
import app.pocketcalc.activation.Activation
import app.pocketcalc.activation.ApkCode
import app.pocketcalc.activation.PhoneKey
import app.pocketcalc.pairing.PairRequest
import app.pocketcalc.transport.NonceJournal
import app.pocketcalc.transport.PeerAuth
import app.pocketcalc.transport.TorTransport
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import app.pocketcalc.pet.Care
import app.pocketcalc.together.SharedItem
import app.pocketcalc.pet.PetEvent
import app.pocketcalc.pet.Species
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair

/** The partner, exactly as pinned from their signed invite. */
data class Partner(
    val deviceId: UUID,
    val onion: String,
    val authKey: ByteArray,
    val identityKey: ByteArray,
    val verified: Boolean,
    val identityChanged: Boolean,
)

/** Where the partner is, while they share their location. Times are the partner's clock, in ms. */
data class Place(val lat: Double, val lon: Double, val accuracy: Float, val battery: Int, val at: Long, val until: Long)

/** A voice message or photo: what kind, its bytes, and what the bubble needs to draw it. */
class Attachment(val kind: String, val data: ByteArray, val durationMs: Long = 0, val width: Int = 0, val height: Int = 0, val wave: String = "")

/** A photo in your shared album: which message it came with, when, and who sent it. */
data class PhotoRef(val uid: String, val at: Long, val fromMe: Boolean)

/** What the chat screen shows about the connection. */
data class ChatStatus(
    val partner: Partner?,
    val torProgress: Int,
    val online: Boolean,
    val pending: Int,
    val partnerOnline: Boolean = false,
    val partnerTyping: Boolean = false,
    /** When this phone last reached the partner's (or heard from it), ms; 0 if never since the app started. */
    val lastContact: Long = 0L,
    /** When the oldest message still waiting was written, ms; 0 if nothing waits. */
    val waitingSince: Long = 0L,
) {
    val canSend: Boolean get() = partner != null && partner.verified && !partner.identityChanged
}

/**
 * The secure chat with the one partner, as Crypto Pigeon does it:
 *
 *  - Sending: the Signal ratchet step and the outgoing ciphertext commit in one database transaction,
 *    and the ciphertext waits in the outbox, retried byte-for-byte until the partner acknowledges it.
 *  - Receiving: only requests signed by the pinned partner reach here (see [TorTransport]); each
 *    envelope is decrypted, stored and marked seen in one transaction before it is acknowledged, so a
 *    resent envelope is acknowledged again but never shown twice.
 *  - Sending is refused until the safety number has been confirmed, and blocked again if the
 *    partner's identity key ever changes.
 */
private data class Outgoing(val envelopeId: String, val messageId: String?, val createdAt: Long, val vanishing: VanishRoom.Waiting? = null, val later: Boolean = false)

class Messenger(private val context: Context, store: MessageStore) : TorTransport.Host {
    private val db = store.db
    private val signal = SignalStore(db)
    private val identity: Identity = loadOrCreateIdentity()
    private val worker = Executors.newSingleThreadScheduledExecutor()
    // Pings run apart from sending, so a ping to a phone that's offline never holds up a message.
    private val pinger = Executors.newSingleThreadScheduledExecutor()
    private var failures = 0
    private val outboxOrder = OutboxOrder()

    /** Disappearing messages: in memory only, on both phones. */
    val vanish = VanishRoom { SystemClock.elapsedRealtime() }
    // This run's disappearing room, told to the partner in every ping: a new one means what was in the old one is gone.
    private val room = UUID.randomUUID().toString()
    @Volatile private var partnerRoom: String? = null
    private val sweeper = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var pinging = false
    private val answering = AtomicBoolean(false)

    // Live signals: online, typing, seen. Never stored, and shared only while both partners allow it.
    @Volatile private var active = false
    @Volatile private var typingSentAt = 0L
    @Volatile private var seenUid: String? = null
    @Volatile private var partnerActive = false
    @Volatile private var partnerHeardAt = 0L
    /** Last time anything got through to or from the partner's phone (shown when messages wait). */
    @Volatile private var lastContactAt = 0L
    @Volatile private var partnerTypingUntil = 0L
    private val signals = Executors.newSingleThreadExecutor()
    private val signalPending = AtomicBoolean(false)
    private val _live = MutableStateFlow(0L)
    /** Bumps when the partner's online or typing state changes, so the chat header updates at once. */
    val live: StateFlow<Long> = _live
    private var retry: ScheduledFuture<*>? = null
    @Volatile private var tor: TorTransport? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var closed = false

    private val _changes = MutableStateFlow(0L)
    /** Bumps whenever messages or pairing change, so screens reload. */
    val changes: StateFlow<Long> = _changes

    /** Called after a message from the partner is stored, for the disguised alert. */
    @Volatile var onReceived: (() -> Unit)? = null

    /** Called when the partner sends a "thinking of you" touch. */
    @Volatile var onTouch: (() -> Unit)? = null

    /** Called when the partner sends an SOS. */
    @Volatile var onSos: (() -> Unit)? = null

    /** Called with the partner's call offers and hang-ups. */
    @Volatile var onCall: ((CallSignal) -> Unit)? = null

    /** Called when the partner, having accepted our call, opens its stream; runs the call. */
    @Volatile var onCallStream: ((String, TorTransport.Stream) -> Boolean)? = null

    /** Called with our call's id once the partner's phone has it (it rings there now). */
    @Volatile var onCallReached: ((String) -> Unit)? = null

    private val _pet = MutableStateFlow(0L)
    /** Bumps whenever the shared pet changes, whoever did it. */
    val pet: StateFlow<Long> = _pet
    private val _partnerPet = MutableSharedFlow<PetEvent>(extraBufferCapacity = 16)
    /** The partner's care for the pet as it arrives, so the pet can react live while you're both looking. */
    val partnerPet: SharedFlow<PetEvent> = _partnerPet
    // Post-commit care notifications only. No message contents or pet memory cross the wire here.
    @Volatile var onStoredCare: ((PetEvent) -> Unit)? = null
    private val _petMessage = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val petMessage: SharedFlow<Unit> = _petMessage

    // Pairing with one scan (PairRequest): a request that arrived while the Pair screen was open, and our own waiting.
    @Volatile private var openToRequests = false
    // The owner lets requests in without the Pair screen ([takesRequests]); null until it has been looked up.
    @Volatile private var takes: Boolean? = null
    @Volatile private var asking: Invite? = null
    @Volatile private var askingName: String? = null
    /** Someone who scanned this phone's code, asking to pair: by the name they sent (null if they sent none). */
    class PairAsk(val name: String?)
    private val _pairingAsk = MutableStateFlow<PairAsk?>(null)
    /** Someone asking to pair, until it's answered ([answerPairing]) or the Pair screen closes. */
    val pairingAsk: StateFlow<PairAsk?> = _pairingAsk
    private val _pairNotice = MutableStateFlow<String?>(null)
    /** Why a phone that just asked to pair was turned away, to show on the Pair screen; null if none was. */
    val pairNotice: StateFlow<String?> = _pairNotice
    @Volatile private var awaitingAnswer = false
    // Bumped by each request and by cancelling, so a request still retrying knows to stop.
    @Volatile private var pairAttempt = 0
    private val _pairAnswer = MutableStateFlow<Boolean?>(null)
    /** After asking to pair ([requestPairing]): true once they accept, false if they decline. */
    val pairAnswer: StateFlow<Boolean?> = _pairAnswer

    private val _places = MutableStateFlow(0L)
    /** Bumps when the partner's shared location changes or stops. */
    val places: StateFlow<Long> = _places

    private fun changed() {
        _changes.value = _changes.value + 1
    }

    /** Starts Tor and this phone's onion service. Call off the main thread. */
    fun start() {
        val dir = context.noBackupFilesDir
        val savedKey = db.rawQuery("SELECT onion_key FROM account WHERE singleton = 1", arrayOf<String>()).use { if (it.moveToFirst()) it.getString(0) else null }
        val transport = TorTransport(
            context, File(dir, "tor"), identity.deviceId.toString(), identity.authSeed, savedKey,
            NonceJournal(File(dir, "n.bin"), System.currentTimeMillis()), this,
        )
        partner()?.let { transport.pin(it.deviceId.toString(), it.authKey) }
        tor = transport
        transport.start()
        watchNetwork()
    }

    /**
     * Tells Tor whenever the phone moves to another network (Wi-Fi to mobile data, or back) or loses it, so it rebuilds
     * its connections at once; when they're back, [onReady] sends anything waiting.
     */
    private fun watchNetwork() {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null
            private var lost = false

            override fun onAvailable(network: Network) {
                // The first call is the network it starts on: nothing has changed yet.
                if ((current != null && current != network) || lost) tor?.networkChanged(true)
                current = network
                lost = false
            }

            override fun onLost(network: Network) {
                if (network != current) return
                current = null
                lost = true
                tor?.networkChanged(false)
            }
        }
        runCatching {
            connectivity.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        }
    }

    /** Retries the outbox now, e.g. when the phone wakes from deep sleep. */
    fun nudge() = flushSoon(0)

    /** Opens the connection to the partner now (the chat just came on screen), so the first message is quick. */
    fun warmUp() {
        val partner = partner() ?: return
        if (tor?.hasLink(partner.onion) != true) runCatching { pinger.execute(::ping) }
    }

    // Location and SOS

    // "Us": daily answers, moods and dates

    private val _shared = MutableStateFlow(0L)
    /** Bumps whenever something in "Us" changes, on either phone. */
    val shared: StateFlow<Long> = _shared

    /** Oldest first; the same order on both phones (two at the same millisecond go by id). */
    fun sharedItems(kind: String): List<SharedItem> =
        db.rawQuery("SELECT id, at, by_me, data FROM shared WHERE kind = ? ORDER BY at, id", arrayOf(kind)).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val data = runCatching { JSONObject(c.getString(3)) }.getOrNull() ?: continue
                    add(SharedItem(c.getString(0), c.getLong(1), c.getInt(2) == 1, kind, data))
                }
            }
        }

    /** Shares something in "Us" with the partner, end-to-end encrypted like a message. */
    fun share(kind: String, data: JSONObject): SharedItem {
        val partner = partner()
        require(partner != null && partner.verified && !partner.identityChanged) { "Confirm the safety number first." }
        // The newest one counts (a tick or un-tick, today's mood, the day it began), going by its time. So it's never
        // older than anything of its kind this phone has already seen: with this phone's clock behind the partner's, an
        // un-tick would otherwise lose to the tick it undoes, on both phones.
        val newest = db.rawQuery("SELECT MAX(at) FROM shared WHERE kind = ?", arrayOf(kind)).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L }
        val item = SharedItem(UUID.randomUUID().toString(), maxOf(System.currentTimeMillis(), newest + 1), true, kind, data)
        db.beginTransaction()
        try {
            storeShared(item)
            // Under its id, so the screens can tell what hasn't reached the partner yet (sharedWaiting).
            enqueue(partner, WirePayload.Shared(item.id, item.at, kind, data.toString()), item.id)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _shared.value = _shared.value + 1
        flushSoon(0)
        return item
    }

    /** Deletes these shared items of [kind] from this phone only (the partner keeps theirs). */
    fun forgetShared(kind: String, ids: Collection<String>) {
        if (ids.isEmpty()) return
        db.beginTransaction()
        try {
            for (id in ids) db.delete("shared", "kind = ? AND id = ?", arrayOf(kind, id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _shared.value = _shared.value + 1
    }

    /** Ids of the things shared from here that haven't reached the partner's phone yet. */
    fun sharedWaiting(): Set<String> =
        db.rawQuery("SELECT message_uid FROM outbox WHERE message_uid IN (SELECT id FROM shared WHERE by_me = 1)", arrayOf<String>())
            .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    private fun storeShared(item: SharedItem) {
        db.insertWithOnConflict("shared", null, ContentValues().apply {
            put("id", item.id)
            put("at", item.at)
            put("by_me", if (item.byMe) 1 else 0)
            put("kind", item.kind)
            put("data", item.data.toString())
        }, net.zetetic.database.sqlcipher.SQLiteDatabase.CONFLICT_IGNORE)
    }

    // The shared pet

    fun petEvents(): List<PetEvent> = db.rawQuery("SELECT id, at, by_me, care, species, name FROM pet_events", arrayOf<String>()).use { c ->
        buildList {
            while (c.moveToNext()) {
                val care = Care.of(c.getString(3)) ?: continue
                add(PetEvent(c.getString(0), c.getLong(1), c.getInt(2) == 1, care, Species.of(c.getString(4)), c.getString(5)))
            }
        }
    }

    /** Does something for the pet; your partner's phone gets the same event, end-to-end encrypted. */
    fun sendPet(care: Care, species: Species? = null, name: String? = null): PetEvent {
        val partner = partner()
        require(partner != null && partner.verified && !partner.identityChanged) { "Confirm the safety number first." }
        val event = PetEvent(UUID.randomUUID().toString(), System.currentTimeMillis(), true, care, species, name)
        db.beginTransaction()
        try {
            storePet(event)
            enqueue(partner, WirePayload.Pet(event.id, event.at, care.id, species?.id, name), null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        onStoredCare?.invoke(event)
        _pet.value = _pet.value + 1
        flushSoon(0)
        return event
    }

    private fun storePet(event: PetEvent) {
        db.insertWithOnConflict("pet_events", null, ContentValues().apply {
            put("id", event.id)
            put("at", event.at)
            put("by_me", if (event.byMe) 1 else 0)
            put("care", event.care.id)
            put("species", event.species?.id)
            put("name", event.name)
        }, net.zetetic.database.sqlcipher.SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** The partner's live location, if they are sharing it right now. */
    fun partnerPlace(): Place? {
        db.execSQL("DELETE FROM places WHERE until < ?", arrayOf<Any>(System.currentTimeMillis()))
        return db.rawQuery("SELECT lat, lon, accuracy, battery, at, until FROM places WHERE who = 'partner'", arrayOf<String>()).use { c ->
            if (c.moveToFirst()) Place(c.getDouble(0), c.getDouble(1), c.getFloat(2), c.getInt(3), c.getLong(4), c.getLong(5)) else null
        }
    }

    /** When the partner last sent an SOS, or null. */
    fun partnerSosAt(): Long? = db.rawQuery(
        "SELECT MAX(sent_at) FROM messages WHERE from_me = 0 AND body = ?", arrayOf(SOS_TEXT),
    ).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }

    /** Sends this phone's position while sharing. */
    fun sendLocation(lat: Double, lon: Double, accuracy: Float, battery: Int, until: Long) {
        replaceLocation(WirePayload.Location(UUID.randomUUID().toString(), System.currentTimeMillis(), lat, lon, accuracy, battery, until))
    }

    /** Tells the partner this phone stopped sharing, so their phone forgets the location. */
    fun stopLocation() {
        replaceLocation(WirePayload.LocationStop(UUID.randomUUID().toString(), System.currentTimeMillis()))
    }

    /** Only the newest location update waits in the outbox: an older position is never worth delivering late. */
    private fun replaceLocation(payload: WirePayload) = replaceSlot(LOCATION_SLOT, payload)

    // Calls

    // Our ringing call's offer (envelope id to call id): its delivery means it's ringing at the partner's.
    @Volatile private var offering: Pair<String, String>? = null

    /** Rings the partner. Only the newest call signal waits in the outbox: an old one is never worth delivering. */
    /** Calls you both agreed to record. */
    val recordings = app.pocketcalc.data.Recordings(db) { payload ->
        partner()?.takeIf { it.verified && !it.identityChanged }?.let { enqueue(it, payload, null) }
        flushSoon(0)
    }

    fun sendCallOffer(id: String, key: ByteArray) {
        // Known before the flush that replaceSlot starts can deliver it.
        val envelopeId = UUID.randomUUID().toString()
        offering = envelopeId to id
        replaceSlot(CALL_SLOT, WirePayload.CallOffer(id, System.currentTimeMillis(), java.util.Base64.getEncoder().encodeToString(key)), envelopeId)
    }

    fun sendCallEnd(id: String, reason: String) {
        offering = null
        replaceSlot(CALL_SLOT, WirePayload.CallEnd(id, System.currentTimeMillis(), reason))
    }

    /**
     * A call from the partner is ringing here: checks the connection to them now (a quiet one may have died while the
     * phone slept), so answering doesn't wait for Tor to build a new one.
     */
    fun warmForCall() {
        Thread({ ping() }, "call-warm").apply { isDaemon = true }.start()
    }

    /** After accepting a call: opens the call's stream to the caller's phone. */
    fun openCallStream(id: String): TorTransport.Stream {
        val transport = tor ?: throw java.io.IOException("tor not running")
        val partner = partner() ?: throw java.io.IOException("not paired")
        return transport.openStream(partner.onion, PeerAuth.CALL_PATH, JSONObject().put("call", id).toString().encodeToByteArray(), CALL_CONNECT_TIMEOUT_MS)
    }

    override fun onStream(sender: String, body: ByteArray, stream: TorTransport.Stream): Boolean {
        val partner = partner() ?: return false
        if (sender != partner.deviceId.toString()) return false
        val id = runCatching { JSONObject(body.decodeToString()).getString("call") }.getOrNull() ?: return false
        if (!ENVELOPE_ID.matches(id)) return false
        return onCallStream?.invoke(id, stream) ?: false
    }

    private fun replaceSlot(slot: String, payload: WirePayload, envelopeId: String = UUID.randomUUID().toString()) {
        val partner = partner() ?: return
        if (!partner.verified || partner.identityChanged) return
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM outbox WHERE message_uid = ?", arrayOf<Any>(slot))
            enqueue(partner, payload, slot, envelopeId)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        flushSoon(0)
    }

    /** An emergency alert, shown in the chat on both phones. [lat]/[lon] are null without a location fix. */
    fun sendSos(lat: Double?, lon: Double?, accuracy: Float?) {
        val partner = partner()
        require(partner != null && partner.verified && !partner.identityChanged) { "Confirm the safety number first." }
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            db.insertOrThrow("messages", null, ContentValues().apply {
                put("sent_at", now)
                put("from_me", 1)
                put("body", SOS_TEXT)
                put("media", 0)
                put("fingerprint", id)
                put("uid", id)
                put("status", "queued")
            })
            enqueue(partner, WirePayload.Sos(id, now, lat, lon, accuracy), id)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        changed()
        flushSoon(0)
        _sosBackup.value = null
        // Not arrived over Tor in a few seconds (their phone asleep, Tor slow): an SMS too, if there's a number.
        // Its own thread: the outbox's may be busy trying to reach them for a while.
        Thread({
            Thread.sleep(SOS_SMS_AFTER_MS)
            runCatching { sosBackup(id, lat, lon, accuracy) }
        }, "sos-backup").apply { isDaemon = true }.start()
    }

    /**
     * Direct calls: straight between the phones when both of you allow it and the networks do too (fast; the partner's
     * phone learns this phone's address), else over Tor. On unless turned off (owner's decision). Kept in the vault.
     */
    fun directCalls(): Boolean = meta(DIRECT_CALLS) != "0"

    fun setDirectCalls(on: Boolean) = setMeta(DIRECT_CALLS, if (on) "1" else "0")

    /** Your partner's number for an SOS by SMS when Tor is slow; null if none. Kept in the vault. */
    fun sosNumber(): String? = meta(SOS_NUMBER)

    fun setSosNumber(number: String?) = setMeta(SOS_NUMBER, SosSms.clean(number))

    private val _sosBackup = MutableStateFlow<String?>(null)
    /** What happened to the last SOS's SMS backup, for the map; null until there's something to say. */
    val sosBackup: StateFlow<String?> = _sosBackup

    private fun sosBackup(id: String, lat: Double?, lon: Double?, accuracy: Float?) {
        if (closed) return
        val delivered = db.rawQuery("SELECT status FROM messages WHERE uid = ?", arrayOf(id)).use { it.moveToFirst() && it.getString(0) == "delivered" }
        if (delivered) return
        val number = sosNumber()
        _sosBackup.value = when {
            number == null -> "Your SOS hasn't arrived yet and there's no number for an SMS backup. In danger, call $EMERGENCY."
            SosSms.send(context, number, lat, lon, accuracy) -> "Your SOS hasn't arrived over the internet yet: it was also sent by SMS."
            else -> "Your SOS hasn't arrived yet and the SMS backup couldn't be sent. In danger, call $EMERGENCY."
        }
        if (BuildConfig.DEBUG) Log.i(TAG, "SOS not delivered after ${SOS_SMS_AFTER_MS / 1000} s: SMS backup ${if (number == null) "has no number" else "tried"}")
    }

    /** Stores a position from the partner unless a newer one is already there (envelopes can arrive out of order). */
    private fun storePlace(lat: Double, lon: Double, accuracy: Float, battery: Int, at: Long, until: Long) {
        db.execSQL(
            "INSERT INTO places(who, lat, lon, accuracy, battery, at, until) VALUES('partner', ?, ?, ?, ?, ?, ?) " +
                "ON CONFLICT(who) DO UPDATE SET lat = excluded.lat, lon = excluded.lon, accuracy = excluded.accuracy, " +
                "battery = excluded.battery, at = excluded.at, until = excluded.until WHERE excluded.at > places.at",
            arrayOf<Any>(lat, lon, accuracy.toDouble(), battery, at, until),
        )
    }

    /** The chat came on screen (true) or left it (false). */
    fun setActive(on: Boolean) {
        active = on
        if (!on) typingSentAt = 0L
        sendLive()
    }

    /** Called as the user types; tells the partner at most every few seconds. */
    fun typing() {
        val now = SystemClock.elapsedRealtime()
        if (now - typingSentAt < TYPING_REFRESH_MS) return
        typingSentAt = now
        sendLive()
    }

    fun stoppedTyping() {
        if (typingSentAt == 0L) return
        typingSentAt = 0L
        sendLive()
    }

    /** [uid] is the newest message from the partner that is on screen. */
    fun seen(uid: String) {
        if (!active || uid == seenUid) return
        seenUid = uid
        sendLive()
    }

    private fun liveBody(): ByteArray {
        // What this version can do, and this run's disappearing room, go along even when "online" isn't shared.
        val body = JSONObject().put(CAN, CAN_VANISH).put(ROOM, room)
        if (!LiveSignals.enabled(context)) return body.toString().encodeToByteArray()
        val typing = typingSentAt != 0L && SystemClock.elapsedRealtime() - typingSentAt < TYPING_SHOW_MS
        return body.put("active", active).put("typing", typing).apply { seenUid?.let { put("seen", it) } }
            .toString().encodeToByteArray()
    }

    /** Only the newest state matters: at most one send waits, and it carries the latest values when it goes. */
    private fun sendLive() {
        if (closed || !LiveSignals.enabled(context) || !signalPending.compareAndSet(false, true)) return
        runCatching {
            signals.execute {
                signalPending.set(false)
                val transport = tor
                val partner = partner()
                if (transport != null && partner != null && transport.ready) {
                    runCatching { transport.post(partner.onion, PeerAuth.PING_PATH, liveBody(), PING_TIMEOUT_MS) }
                }
            }
        }.onFailure { signalPending.set(false) }
    }

    private fun hearLive(body: ByteArray) {
        val json = runCatching { JSONObject(body.decodeToString()) }.getOrNull() ?: return
        if (json.optString(CAN) == CAN_VANISH && !partnerCanVanish) setMeta(PARTNER_CAN, CAN_VANISH)
        json.optString(ROOM).takeIf { ENVELOPE_ID.matches(it) }?.let { theirs ->
            val before = partnerRoom
            partnerRoom = theirs
            // A new room: their app restarted (or locked fully), and the disappearing messages it held went with it.
            if (before != null && before != theirs) resendUnreadVanishing()
        }
        if (!LiveSignals.enabled(context)) return
        val now = SystemClock.elapsedRealtime()
        partnerHeardAt = now
        partnerActive = json.optBoolean("active")
        partnerTypingUntil = if (json.optBoolean("typing")) now + TYPING_SHOW_MS else 0L
        json.optString("seen").takeIf { ENVELOPE_ID.matches(it) }?.let(::markSeen)
        _live.value = _live.value + 1
    }

    /** The partner has seen everything we sent up to and including message [uid]. */
    private fun markSeen(uid: String) {
        val updated = db.compileStatement(
            "UPDATE messages SET status = 'seen' WHERE from_me = 1 AND status = 'delivered' " +
                "AND sent_at <= (SELECT sent_at FROM messages WHERE uid = ? AND from_me = 1)",
        ).use { statement ->
            statement.bindString(1, uid)
            statement.executeUpdateDelete()
        }
        if (updated > 0) changed()
    }

    /** HTTPS GET of a public file through Tor (map tiles). */
    fun fetch(host: String, path: String, maxBytes: Int, userAgent: String): ByteArray =
        (tor ?: throw java.io.IOException("tor not running")).fetch(host, path, maxBytes, userAgent)

    /** HTTPS GET of a big public file through Tor, streamed from byte [from] on (the pet's brain). */
    fun get(host: String, path: String, userAgent: String, from: Long): TorTransport.Reply =
        (tor ?: throw java.io.IOException("tor not running")).get(host, path, userAgent, "application/octet-stream", from)

    /** A public web page through Tor, for what a link leads to ([LinkPreview]). */
    fun page(host: String, path: String, agent: String): TorTransport.Reply =
        (tor ?: throw java.io.IOException("tor not running")).get(host, path, agent, "text/html")

    fun close() {
        closed = true
        networkCallback?.let { callback -> runCatching { context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) } }
        networkCallback = null
        worker.shutdownNow()
        pinger.shutdownNow()
        signals.shutdownNow()
        sweeper.shutdownNow()
        vanish.clear()
        tor?.close()
        tor = null
    }

    fun status(): ChatStatus {
        val transport = tor
        val stored = db.rawQuery("SELECT COUNT(*) FROM outbox", arrayOf<String>()).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        val vanishing = vanish.line()
        val pending = stored + vanishing.size
        val waitingSince = if (stored == 0) vanishing.firstOrNull()?.createdAt ?: 0L else db.rawQuery("SELECT MIN(created_at) FROM outbox", arrayOf<String>()).use { if (it.moveToFirst()) it.getLong(0) else 0L }
        val now = SystemClock.elapsedRealtime()
        val sharing = LiveSignals.enabled(context)
        return ChatStatus(
            partner(), transport?.bootstrap ?: 0, transport?.ready == true, pending,
            partnerOnline = sharing && partnerActive && now - partnerHeardAt < ONLINE_FOR_MS,
            partnerTyping = sharing && now < partnerTypingUntil,
            lastContact = lastContactAt,
            waitingSince = waitingSince,
        )
    }

    // Activation: one download, one phone (Activation)

    private fun receipt(): ByteArray? = meta(RECEIPT)?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }

    private fun activated(): Boolean = !Activation.current.enabled || receipt()?.let { Activation.current.fits(it, PhoneKey.public()) } == true

    /** Whether this copy must be activated before the space opens. A phone that is already paired is never held up. */
    fun needsActivation(): Boolean = partner() == null && !activated()

    /**
     * Sends this download's code to the website over Tor and keeps the receipt. Asking again is harmless: the same
     * phone gets the same answer, so a reply lost on the way costs nothing. Takes up to a few minutes: call off the
     * main thread. Throws [IOException] if the website couldn't be asked.
     */
    fun activate(): Activation.Result {
        if (activated()) return Activation.Result.DONE
        val code = ApkCode.read(File(context.applicationInfo.sourceDir)) ?: return Activation.Result.NO_CODE
        val phoneKey = PhoneKey.public()
        var failed = IOException("no answer")
        repeat(ACTIVATE_TRIES) { attempt ->
            if (closed) throw IOException("closed")
            // Some websites turn some Tor exits away: each new try leaves Tor somewhere else.
            if (attempt > 0) {
                tor?.newPath()
                Thread.sleep(3_000L * attempt)
            }
            try {
                val (status, reply) = readyTor().postTo(Activation.HOST, Activation.PATH, Activation.request(code, phoneKey), MAX_RECEIPT_BYTES, "PocketCalc/0.1 (Android)")
                val receipt = Activation.receiptIn(reply)
                if (status == 200 && receipt != null && Activation.current.fits(receipt, phoneKey)) {
                    setMeta(RECEIPT, Base64.encodeToString(receipt, Base64.NO_WRAP))
                    return Activation.Result.DONE
                }
                // Only the website's own answer counts, not a page put in between.
                if (status == 409 && runCatching { JSONObject(reply.decodeToString()).optString("error") }.getOrNull() == "used") return Activation.Result.USED
                failed = IOException("website answered $status")
            } catch (unreachable: IOException) {
                failed = unreachable
            }
        }
        throw failed
    }

    /** The proof that goes with this phone's invite to the phone [to]; null if there's nothing to prove or no receipt. */
    private fun myProof(signedInvite: ByteArray, to: UUID): String? {
        if (!Activation.current.enabled) return null
        val receipt = receipt() ?: return null
        return Activation.current.proof(receipt, PhoneKey.public(), signedInvite, to, PhoneKey::sign)
    }

    private fun requireActivated() =
        require(activated()) { "This copy isn't activated yet. Lock the app, open it again and let it finish." }

    // Pairing

    /** This phone's pairing code as text (shown as a QR code), or null until Tor has an onion address. */
    fun myCode(): String? {
        val signed = myInviteBytes() ?: return null
        return PairCode.of(Invite.parse(signed), signed).encode()
    }

    private fun myInviteBytes(): ByteArray? {
        val onion = tor?.onion?.takeIf { it.isNotEmpty() } ?: return null
        return Protocol.invite(signal, identity, onion).sign(identity.authSeed)
    }

    // Names, in the vault: the one you go by (sent when pairing), and what you call your partner here.

    fun myName(): String? = meta(MY_NAME)

    fun setMyName(name: String?) = setMeta(MY_NAME, PairRequest.cleanName(name))

    /** What you call your partner on this phone: the name they sent when you paired, until you change it. */
    fun contactName(): String? = meta(CONTACT_NAME)

    fun setContactName(name: String?) {
        setMeta(CONTACT_NAME, PairRequest.cleanName(name))
        changed()
    }

    /** Your partner's name to show: what you call them, else the name from an imported chat; null if neither. */
    fun partnerName(): String? = contactName() ?: meta(IMPORTED_NAME)

    private fun meta(key: String): String? = db.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun setMeta(key: String, value: String?) {
        if (value == null) {
            db.delete("meta", "key = ?", arrayOf(key))
        } else {
            db.insertWithOnConflict("meta", null, ContentValues().apply {
                put("key", key)
                put("value", value)
            }, net.zetetic.database.sqlcipher.SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    /** Checks the partner's full invite (an older, long code) and starts the session. Throws [IllegalArgumentException] with a user-facing reason. */
    @Synchronized
    fun pair(text: String) {
        val bytes = try {
            Base64.decode(text.filterNot(Char::isWhitespace), Base64.URL_SAFE)
        } catch (malformed: IllegalArgumentException) {
            throw IllegalArgumentException("That isn't a pairing code.")
        }
        val invite = try {
            Invite.parse(bytes)
        } catch (invalid: Exception) {
            throw IllegalArgumentException("That code is damaged or was tampered with.")
        }
        pairWith(invite)
    }

    @Synchronized
    private fun pairWith(invite: Invite) {
        require(invite.deviceId != identity.deviceId) { "That's your own code. Scan your partner's." }
        val existing = partner()
        require(existing == null || existing.deviceId == invite.deviceId) { "This app is already paired with someone." }
        if (existing != null && existing.identityKey.contentEquals(invite.identityKey)) return // already paired with them

        db.beginTransaction()
        try {
            db.insertWithOnConflict("partner", null, ContentValues().apply {
                put("singleton", 1)
                put("device_id", invite.deviceId.toString())
                put("registration_id", invite.registrationId)
                put("onion", invite.onionHost)
                put("auth_key", invite.deviceAuthKey)
                put("identity_key", invite.identityKey)
                put("verified", 0)
                put("identity_changed", 0)
                put("paired_at", System.currentTimeMillis())
            }, net.zetetic.database.sqlcipher.SQLiteDatabase.CONFLICT_REPLACE)
            Protocol.establish(signal, identity.deviceId, invite)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        tor?.pin(invite.deviceId.toString(), invite.deviceAuthKey)
        changed()
    }

    /** While the Pair screen is open, someone who scans this phone's code may ask to pair. Closing it drops any request. */
    fun openForPairing(open: Boolean) {
        openToRequests = open
        _pairNotice.value = null
        if (!open && !takesRequests()) dropRequest()
    }

    /**
     * Whether a phone that has this phone's code may ask to pair while the Pair screen is closed. Off unless turned on.
     * The request waits in memory only, and nothing is stored until it's accepted.
     */
    fun takesRequests(): Boolean = takes ?: (meta(TAKES_REQUESTS) == "1").also { takes = it }

    fun setTakesRequests(on: Boolean) {
        setMeta(TAKES_REQUESTS, if (on) "1" else null)
        takes = on
        if (!on && !openToRequests) dropRequest()
    }

    private fun dropRequest() {
        asking = null
        askingName = null
        _pairingAsk.value = null
    }

    /**
     * Pairs with one scan: asks their phone to pair, with this phone's invite and name. Their reply carries their full
     * invite, used only if it matches the code's fingerprint; then they're pinned here. Returns true if they had
     * scanned this phone's code too, so it's done; otherwise [pairAnswer] says when they answer. Throws
     * [IllegalArgumentException] for a bad code or reply, or [IOException] if their phone couldn't be asked, and then
     * nothing is kept. Takes up to a couple of minutes over Tor: call off the main thread.
     */
    fun requestPairing(text: String): Boolean {
        val code = PairCode.decode(text) ?: return requestWithInvite(text)
        require(code.deviceId != identity.deviceId) { "That's your own code. Scan your partner's." }
        val existing = partner()
        require(existing == null || existing.deviceId == code.deviceId) { "This app is already paired with someone." }
        if (existing == null) requireActivated()
        var paired = false
        val attempt = ++pairAttempt
        try {
            readyTor()
            val mine = myInviteBytes() ?: throw IOException("no address yet")
            _pairAnswer.value = null
            awaitingAnswer = true
            val reply = askTheirPhone(code.onionHost, PairRequest.body(code.deviceId, mine, myName(), myProof(mine, code.deviceId)), attempt)
            // Their full invite, which must be the very one their code was made from.
            val theirs = PairRequest.inviteIn(reply) ?: throw IOException("no invite in the reply")
            require(code.matches(theirs)) { "Their phone answered with different keys from its code. Pair again, face to face." }
            val invite = runCatching { Invite.parse(theirs) }.getOrNull()?.takeIf { it.deviceId == code.deviceId && it.onionHost == code.onionHost }
                ?: throw IllegalArgumentException("Their phone's answer was damaged. Try again.")
            require(existing != null || Activation.current.check(PairRequest.proofIn(reply), theirs, identity.deviceId)) { NOT_ACTIVATED }
            pairWith(invite)
            paired = existing == null
            PairRequest.nameIn(reply)?.let { if (contactName() == null) setContactName(it) }
            return finish(reply)
        } catch (failed: Exception) {
            awaitingAnswer = false
            if (paired) unpair()
            throw failed
        }
    }

    /** An older code that carries the whole invite: pinned straight from it, then asked the same way. */
    private fun requestWithInvite(text: String): Boolean {
        val existing = partner()
        if (existing == null) requireActivated()
        pair(text)
        val partner = partner() ?: throw IOException("not paired")
        val theirs = Base64.decode(text.filterNot(Char::isWhitespace), Base64.URL_SAFE)
        val attempt = ++pairAttempt
        try {
            readyTor()
            val mine = myInviteBytes() ?: throw IOException("no address yet")
            _pairAnswer.value = null
            awaitingAnswer = true
            val reply = askTheirPhone(partner.onion, PairRequest.body(partner.deviceId, mine, myName(), myProof(mine, partner.deviceId)), attempt)
            require(existing != null || Activation.current.check(PairRequest.proofIn(reply), theirs, identity.deviceId)) { NOT_ACTIVATED }
            PairRequest.nameIn(reply)?.let { if (contactName() == null) setContactName(it) }
            return finish(reply)
        } catch (failed: Exception) {
            awaitingAnswer = false
            unpair()
            throw failed
        }
    }

    /**
     * Sends the request to their phone, trying again for a few minutes: a phone that has only just started (a fresh
     * install, or a new network) takes a minute or two to be reachable over Tor. Stops if pairing is cancelled. A
     * refusal ends it at once, with the likely reason.
     */
    private fun askTheirPhone(onion: String, body: ByteArray, attempt: Int): ByteArray {
        val deadline = SystemClock.elapsedRealtime() + PAIR_RETRY_MS
        var wait = 3_000L
        while (true) {
            if (attempt != pairAttempt) throw IOException("cancelled")
            try {
                return readyTor().post(onion, PeerAuth.PAIR_PATH, body, PAIR_TIMEOUT_MS)
            } catch (failed: IOException) {
                if (failed.message?.startsWith("partner refused") == true) {
                    throw IllegalArgumentException("Their phone turned the request away. Make sure its Pair screen is open, and it isn't paired already.")
                }
                if (SystemClock.elapsedRealtime() + wait > deadline) throw failed
                Thread.sleep(wait)
                wait = minOf(wait * 2, 15_000L)
            }
        }
    }

    /** Done if they'd already scanned us too; otherwise waiting for their answer. */
    private fun finish(reply: ByteArray): Boolean {
        if (PairRequest.parseAnswer(reply) == true) {
            awaitingAnswer = false
            return true
        }
        if (!PairRequest.isWaiting(reply)) throw IOException("unexpected reply")
        return false
    }

    /** Stops asking, or waiting for their answer: forgets them, as if their code had never been scanned. */
    fun cancelPairing() {
        pairAttempt++
        if (!awaitingAnswer) return
        awaitingAnswer = false
        unpair()
    }

    /**
     * Answers the request to pair ([pairingAsk]). Accepting pins them exactly as if their code had been scanned here,
     * and saves them as [saveAs] (or the name they sent); either way they're told, with this phone's name. Throws
     * [IllegalArgumentException] if this phone can't pair with them. Call off the main thread.
     */
    fun answerPairing(accept: Boolean, saveAs: String? = null) {
        val (invite, name) = synchronized(this) {
            val asked = asking to askingName
            asking = null
            askingName = null
            _pairingAsk.value = null
            asked
        }
        if (invite == null) return
        if (accept) {
            pairWith(invite)
            setContactName(PairRequest.cleanName(saveAs) ?: name)
        }
        val answer = PairRequest.answer(accept, if (accept) myName() else null)
        // They pinned this phone when they asked, so they take the answer. In the background: over Tor it can take a
        // while, and if it's lost, any message from this phone tells them just the same.
        Thread({ runCatching { readyTor().post(invite.onionHost, PeerAuth.PAIR_PATH, answer, PAIR_TIMEOUT_MS) } }, "pair-answer")
            .apply { isDaemon = true }
            .start()
    }

    /** Tor, once it can reach the other phone; it may still be starting, so this waits up to a minute. */
    private fun readyTor(): TorTransport {
        val deadline = SystemClock.elapsedRealtime() + TOR_WAIT_MS
        while (true) {
            val transport = tor ?: throw IOException("tor stopped")
            if (transport.ready) return transport
            if (SystemClock.elapsedRealtime() > deadline) throw IOException("tor not ready")
            Thread.sleep(500)
        }
    }

    override fun openToPairing(): Boolean = (openToRequests || takesRequests()) && partner() == null

    override fun pairingKey(sender: String, body: ByteArray): ByteArray? =
        if (openToPairing()) PairRequest.parse(body, sender, identity.deviceId)?.deviceAuthKey else null

    /** A request to pair, or the answer to ours ([PairRequest]). */
    private fun pairingRequest(sender: String, body: ByteArray): ByteArray? {
        val partner = partner()
        if (partner != null) {
            if (sender != partner.deviceId.toString()) return null
            PairRequest.parseAnswer(body)?.let { accepted ->
                if (awaitingAnswer) {
                    if (accepted) PairRequest.nameIn(body)?.let { if (contactName() == null) setContactName(it) }
                    heardBack(accepted)
                }
                return PONG
            }
            // They scanned this phone's code as well: already paired both ways.
            if (PairRequest.parse(body, sender, identity.deviceId) == null) return null
            val mine = myInviteBytes()
            return PairRequest.answer(true, myName(), mine, mine?.let { myProof(it, partner.deviceId) })
        }
        if (!openToPairing()) return null
        val invite = PairRequest.parse(body, sender, identity.deviceId) ?: return null
        // One at a time: a second phone can't slip in over the first.
        val waiting = asking
        if (waiting != null && waiting.deviceId != invite.deviceId) return null
        val mine = myInviteBytes() ?: return null
        val theirs = PairRequest.inviteIn(body) ?: return null
        if (!activated() || !Activation.current.check(PairRequest.proofIn(body), theirs, identity.deviceId)) {
            _pairNotice.value = "A phone asked to pair and was turned away. $NOT_ACTIVATED"
            return null
        }
        _pairNotice.value = null
        asking = invite
        askingName = PairRequest.nameIn(body)
        _pairingAsk.value = PairAsk(askingName)
        if (waiting == null && !openToRequests) onReceived?.invoke()
        return PairRequest.waiting(mine, myName(), myProof(mine, invite.deviceId))
    }

    private fun heardBack(accepted: Boolean) {
        awaitingAnswer = false
        if (!accepted) unpair()
        _pairAnswer.value = accepted
    }

    fun safetyNumber(): String? {
        val partner = partner() ?: return null
        return Protocol.safetyNumber(identity.deviceId, identity.keyPair.publicKey, partner.deviceId, IdentityKey(partner.identityKey, 0))
    }

    /** The user compared the safety number with their partner in person and it matched. */
    fun confirmVerified() {
        db.execSQL("UPDATE partner SET verified = 1, identity_changed = 0")
        changed()
        flushSoon(0)
    }

    /** Forgets the partner, their session and anything still waiting to be sent. Messages stay. */
    @Synchronized
    fun unpair() {
        partner()?.let { tor?.unpin(it.deviceId.toString()) }
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM partner")
            db.execSQL("DELETE FROM signal_sessions")
            db.execSQL("DELETE FROM signal_identities")
            db.execSQL("DELETE FROM outbox")
            db.delete("meta", "key = ?", arrayOf(CONTACT_NAME))
            db.delete("meta", "key = ?", arrayOf(PARTNER_CAN))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        vanish.clear()
        changed()
    }

    fun partner(): Partner? = db.rawQuery(
        "SELECT device_id, onion, auth_key, identity_key, verified, identity_changed FROM partner WHERE singleton = 1", arrayOf<String>(),
    ).use { c ->
        if (!c.moveToFirst()) null else Partner(UUID.fromString(c.getString(0)), c.getString(1), c.getBlob(2), c.getBlob(3), c.getInt(4) == 1, c.getInt(5) == 1)
    }

    // Sending

    /** Returns the message's id. */
    @Synchronized
    fun send(text: String, replyTo: String? = null): String {
        val partner = partner()
        require(partner != null && partner.verified && !partner.identityChanged) { "Confirm the safety number first." }
        require(text.isNotBlank()) { "empty message" }
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            db.insertOrThrow("messages", null, ContentValues().apply {
                put("sent_at", now)
                put("from_me", 1)
                put("body", text)
                put("media", 0)
                put("fingerprint", id)
                put("uid", id)
                put("status", "queued")
                put("reply_to", replyTo)
            })
            enqueue(partner, WirePayload.Text(id, now, text, replyTo), id)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        changed()
        flushSoon(0)
        return id
    }

    /**
     * Sends a voice message or a photo. Its bytes go only into the encrypted database and, inside
     * Signal encryption, to the partner. Returns the message's id.
     */
    @Synchronized
    fun sendMedia(attachment: Attachment): String {
        val partner = partner()
        require(partner != null && partner.verified && !partner.identityChanged) { "Confirm the safety number first." }
        require(attachment.kind in WirePayload.MEDIA_KINDS && attachment.data.isNotEmpty()) { "nothing to send" }
        val encoded = java.util.Base64.getEncoder().encodeToString(attachment.data)
        require(encoded.length <= WirePayload.MAX_MEDIA_CHARS) { "too large" }
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            storeMedia(id, now, fromMe = true, attachment, status = "queued")
            enqueue(
                partner,
                WirePayload.Media(id, now, attachment.kind, attachment.durationMs, attachment.width, attachment.height, attachment.wave, encoded),
                id,
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        changed()
        flushSoon(0)
        return id
    }

    /** The partner's version has disappearing mode (their phone says so whenever it's online). */
    val partnerCanVanish: Boolean get() = meta(PARTNER_CAN) == CAN_VANISH

    /** Sends a disappearing message: words, or a photo. Nothing of it is written to this phone, waiting or sent. */
    @Synchronized
    fun sendVanishing(body: String, photo: app.pocketcalc.media.PreparedPhoto? = null) {
        val partner = partner()
        require(partner != null && partner.verified && !partner.identityChanged) { "Confirm the safety number first." }
        require(partnerCanVanish) { "their version can't" }
        require(body.isNotBlank() || photo != null) { "empty message" }
        val encoded = photo?.let { java.util.Base64.getEncoder().encodeToString(it.jpeg) }
        require(encoded == null || encoded.length <= WirePayload.MAX_MEDIA_CHARS) { "too large" }
        val now = System.currentTimeMillis()
        val payload = WirePayload.Vanish(UUID.randomUUID().toString(), now, vanish.seconds, body, encoded, photo?.width ?: 0, photo?.height ?: 0)
        vanish.sent(payload, photo?.jpeg, sealInMemory(partner, payload, payload.id, now))
        sweepVanished()
        changed()
        flushSoon(0)
    }

    /** You've read one of theirs: its time starts, here and on their phone. */
    @Synchronized
    fun vanishRead(id: String) {
        if (!active || !vanish.read(id)) return
        sweepVanished()
        val partner = partner() ?: return
        val now = System.currentTimeMillis()
        vanish.queue(sealInMemory(partner, WirePayload.VanishRead(UUID.randomUUID().toString(), now, listOf(id)), null, now))
        flushSoon(0)
    }

    /**
     * Their phone lost ours that it hadn't read yet (its app restarted): sends them again, from memory, so they don't
     * just vanish unread on their side while this phone says "not read yet" for a day.
     */
    @Synchronized
    private fun resendUnreadVanishing() {
        val partner = partner() ?: return
        if (!partnerCanVanish || !partner.verified || partner.identityChanged) return
        val lost = vanish.unreadByThem()
        if (lost.isEmpty()) return
        for (message in lost) {
            val now = System.currentTimeMillis()
            val encoded = message.photo?.let { java.util.Base64.getEncoder().encodeToString(it) }
            val payload = WirePayload.Vanish(message.id, now, message.seconds, message.body, encoded, message.width, message.height)
            vanish.resend(message.id, sealInMemory(partner, payload, payload.id, now))
        }
        flushSoon(0)
    }

    /** Encrypts for the partner without storing the result: only the ratchet's own step is saved. */
    private fun sealInMemory(partner: Partner, payload: WirePayload, messageId: String?, at: Long): VanishRoom.Waiting {
        db.beginTransaction()
        try {
            val sealed = Protocol.encrypt(signal, identity.deviceId, partner.deviceId, payload.encode())
            db.setTransactionSuccessful()
            return VanishRoom.Waiting(UUID.randomUUID().toString(), messageId, sealed, at)
        } finally {
            db.endTransaction()
        }
    }

    /** Takes away the disappearing messages that are due, and comes back when the next one is. */
    private fun sweepVanished() {
        val next = vanish.sweep() ?: return
        runCatching { sweeper.schedule(::sweepVanished, (next - SystemClock.elapsedRealtime()).coerceAtLeast(20L), TimeUnit.MILLISECONDS) }
    }

    /** A media message's bytes, or null if it has none (or they're gone). */
    fun attachment(uid: String): Attachment? = db.rawQuery(
        "SELECT kind, data, duration_ms, width, height, wave FROM attachments WHERE uid = ?", arrayOf(uid),
    ).use { c -> if (c.moveToFirst()) Attachment(c.getString(0), c.getBlob(1), c.getLong(2), c.getInt(3), c.getInt(4), c.getString(5)) else null }

    /** The text of the messages you sent between [from] and [to], for your own mood insights. Never leaves the phone. */
    fun myTexts(from: Long, to: Long): List<String> = db.rawQuery(
        "SELECT substr(body, 1, 2000) FROM messages WHERE from_me = 1 AND kind IS NULL AND sent_at >= ? AND sent_at < ?",
        arrayOf(from.toString(), to.toString()),
    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    /** The same day in an earlier year, or months ago, if there was something kind in it ([OnThisDay]). Slow: off the main thread. */
    fun lookBack(today: LocalDate, zone: ZoneId): LookBack? {
        val first = db.rawQuery("SELECT MIN(sent_at) FROM messages WHERE sent_at > 0", arrayOf<String>()).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else return null }
        val answers = sharedItems(Kinds.ANSWER)
        for ((ago, day) in OnThisDay.days(today, Instant.ofEpochMilli(first).atZone(zone).toLocalDate())) {
            val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val to = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val moments = db.rawQuery(
                "SELECT sent_at, from_me, kind, uid, substr(body, 1, 400) FROM messages WHERE sent_at >= ? AND sent_at < ? AND media = 0 " +
                    "AND (kind IS NULL OR kind = 'photo') ORDER BY sent_at LIMIT 2000",
                arrayOf(from.toString(), to.toString()),
            ).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val photo = if (c.isNull(2)) null else c.getString(3) ?: continue
                        add(Moment(c.getLong(0), c.getInt(1) == 1, if (photo == null) c.getString(4) else null, photo))
                    }
                }
            }
            val then = answers.filter { it.data.optString("day") == day.toString() }
            val mine = then.lastOrNull { it.byMe }
            val theirs = then.lastOrNull { !it.byMe }
            val question = mine?.data?.optInt("q", -1)?.let(DailyQuestion::question)
            // As on the day itself: neither is shown alone.
            val answered = if (question != null && mine != null && theirs != null) Triple(question, mine.data.optString("text"), theirs.data.optString("text")) else null
            OnThisDay.of(ago, day, moments, answered)?.let { return it }
        }
        return null
    }

    /** Every photo either of you sent, newest first: the shared album. */
    fun photos(): List<PhotoRef> = db.rawQuery(
        "SELECT uid, sent_at, from_me FROM messages WHERE kind = 'photo' ORDER BY sent_at DESC", arrayOf<String>(),
    ).use { c -> buildList { while (c.moveToNext()) add(PhotoRef(c.getString(0), c.getLong(1), c.getInt(2) == 1)) } }

    /** Must run inside the caller's transaction. */
    private fun storeMedia(id: String, at: Long, fromMe: Boolean, attachment: Attachment, status: String) {
        db.insertWithOnConflict("messages", null, ContentValues().apply {
            put("sent_at", at)
            if (!fromMe) put("received_at", System.currentTimeMillis())
            put("from_me", if (fromMe) 1 else 0)
            put("body", if (attachment.kind == "voice") VOICE_TEXT else PHOTO_TEXT)
            put("media", 0)
            put("kind", attachment.kind)
            put("fingerprint", id)
            put("uid", id)
            put("status", status)
        }, net.zetetic.database.sqlcipher.SQLiteDatabase.CONFLICT_IGNORE)
        db.insertWithOnConflict("attachments", null, ContentValues().apply {
            put("uid", id)
            put("kind", attachment.kind)
            put("duration_ms", attachment.durationMs)
            put("width", attachment.width)
            put("height", attachment.height)
            put("wave", attachment.wave)
            put("data", attachment.data)
        }, net.zetetic.database.sqlcipher.SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** Encrypts into the outbox. Must run inside the caller's transaction, with the ratchet step. */
    private fun enqueue(partner: Partner, payload: WirePayload, messageId: String?, envelopeId: String = UUID.randomUUID().toString()) {
        val ciphertext = Protocol.encrypt(signal, identity.deviceId, partner.deviceId, payload.encode())
        db.insertOrThrow("outbox", null, ContentValues().apply {
            put("envelope_id", envelopeId)
            put("message_uid", messageId)
            put("ciphertext", ciphertext)
            put("created_at", System.currentTimeMillis())
            put("later", if (payload is WirePayload.CallTrack) 1 else 0)
        })
    }

    /** Schedules a delivery attempt, unless one is already due at least as soon. */
    private fun flushSoon(delaySeconds: Long) {
        if (closed) return
        synchronized(worker) {
            val pending = retry
            if (pending != null && !pending.isDone && pending.getDelay(TimeUnit.SECONDS) <= delaySeconds) return
            pending?.cancel(false)
            retry = runCatching { worker.schedule(::flush, delaySeconds, TimeUnit.SECONDS) }.getOrNull()
        }
    }

    /** Delivers everything waiting, oldest first; stops at the first failure and tries again later. */
    private fun flush() {
        // This run is no longer "pending", so a retry it asks for gets scheduled.
        synchronized(worker) { retry = null }
        val transport = tor ?: return
        val partner = partner() ?: return
        if (!transport.ready) return flushSoon(NOT_READY_RETRY_SECONDS)
        // One at a time, looking again each time: an SOS sent meanwhile goes next, not after the whole backlog, and a
        // pile of photos is never in memory at once.
        val refusedNow = HashSet<String>()
        while (!closed) {
            val (envelopeId, messageId, createdAt, vanishing) = nextWaiting(refusedNow) ?: break
            // Gone meanwhile: replaced by a newer location or call signal.
            val ciphertext = vanishing?.sealed ?: db.rawQuery("SELECT ciphertext FROM outbox WHERE envelope_id = ?", arrayOf(envelopeId))
                .use { if (it.moveToFirst()) it.getBlob(0) else null } ?: continue
            val body = JSONObject().put("envelopeId", envelopeId).put("ciphertext", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                .toString().encodeToByteArray()
            val accepted = try {
                JSONObject(transport.post(partner.onion, PeerAuth.ENVELOPE_PATH, body, SEND_TIMEOUT_MS).decodeToString()).optBoolean("accepted")
            } catch (no: TorTransport.Refused) {
                // Their phone is there but won't take this one: it steps back, and the rest go on.
                lastContactAt = System.currentTimeMillis()
                outboxOrder.refused(envelopeId)
                refusedNow += envelopeId
                if (refusedNow.size >= OutboxOrder.PAUSE_AFTER) break
                continue
            } catch (unreachable: Exception) {
                false
            }
            if (!accepted) {
                failures++
                return flushSoon(RETRY_STEPS[minOf(failures, RETRY_STEPS.size) - 1])
            }
            failures = 0
            lastContactAt = System.currentTimeMillis()
            if (BuildConfig.DEBUG) Log.d(TAG, "delivered ${System.currentTimeMillis() - createdAt} ms after send")
            offering?.takeIf { it.first == envelopeId }?.let { (_, call) ->
                offering = null
                onCallReached?.invoke(call)
            }
            if (vanishing != null) {
                vanish.delivered(envelopeId)
                changed()
                continue
            }
            val wasShared: Boolean
            db.beginTransaction()
            try {
                db.execSQL("DELETE FROM outbox WHERE envelope_id = ?", arrayOf<Any>(envelopeId))
                // The partner's phone answers only after storing the message, so this answer is the delivery receipt.
                if (messageId != null) db.execSQL("UPDATE messages SET status = 'delivered' WHERE uid = ? AND status IN ('queued', 'sent')", arrayOf<Any>(messageId))
                wasShared = messageId != null && db.rawQuery("SELECT 1 FROM shared WHERE id = ?", arrayOf(messageId)).use { it.moveToFirst() }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            changed()
            // "Us" shows what's still on its way: it has arrived now.
            if (wasShared) _shared.value = _shared.value + 1
        }
        // Tried again now and then, and whenever they come online (their app may have been updated).
        if (refusedNow.isNotEmpty()) flushSoon(REFUSED_RETRY_SECONDS)
    }

    /**
     * Whose turn it is, leaving out [skip]: first in, first out (rowid: a message and its photo can share a
     * millisecond), an SOS before all (OutboxOrder), and recorded calls after everything else.
     */
    private fun nextWaiting(skip: Set<String>): Outgoing? {
        val oldestFirst = db.rawQuery("SELECT envelope_id, message_uid, created_at, later FROM outbox ORDER BY created_at, rowid", arrayOf<String>())
            .use { c -> buildList { while (c.moveToNext()) add(Outgoing(c.getString(0), c.getString(1), c.getLong(2), later = c.getInt(3) == 1)) } }
        val sos = db.rawQuery("SELECT uid FROM messages WHERE uid IN (SELECT message_uid FROM outbox) AND from_me = 1 AND body = ?", arrayOf(SOS_TEXT))
            .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
        // Disappearing ones wait in memory, in the same line.
        val all = oldestFirst + vanish.line().map { Outgoing(it.envelopeId, it.messageId, it.createdAt, it) }
        return outboxOrder.line(all.sortedWith(compareBy({ it.later }, { it.createdAt })), { it.envelopeId }) { it.messageId in sos }.firstOrNull { it.envelopeId !in skip }
    }

    // Receiving

    override fun onRequest(sender: String, path: String, body: ByteArray): ByteArray? = synchronized(this) {
        lastContactAt = System.currentTimeMillis()
        // Long enough to store the message and send the delivery receipt, even in deep sleep.
        Wake.lease(context, 20_000L)
        if (path == PeerAuth.PAIR_PATH) return pairingRequest(sender, body)
        val partner = partner() ?: return null
        if (sender != partner.deviceId.toString()) return null
        // Hearing from them at all means they accepted our request to pair, even if their answer got lost on the way.
        if (awaitingAnswer) heardBack(true)
        if (path == PeerAuth.PING_PATH) {
            hearLive(body)
            partnerOnline(partner)
            return PONG
        }
        val json = runCatching { JSONObject(body.decodeToString()) }.getOrNull() ?: return null
        val envelopeId = json.optString("envelopeId")
        if (!ENVELOPE_ID.matches(envelopeId)) return null
        val ciphertext = runCatching { Base64.decode(json.getString("ciphertext"), Base64.NO_WRAP) }.getOrNull() ?: return null

        var receivedText = false
        var sentAt = 0L
        var placeChanged = false
        var sos = false
        var petEvent: PetEvent? = null
        var call: CallSignal? = null
        var sharedChanged = false
        var touched = false
        var vanishing: WirePayload? = null
        var refused: Exception? = null
        db.beginTransaction()
        try {
            val seen = db.rawQuery("SELECT 1 FROM seen_envelopes WHERE envelope_id = ?", arrayOf(envelopeId)).use { it.moveToFirst() }
            if (!seen) {
                val payload = WirePayload.decode(Protocol.decrypt(signal, identity.deviceId, partner.deviceId, ciphertext))
                when (payload) {
                    is WirePayload.Text -> {
                        db.insertWithOnConflict("messages", null, ContentValues().apply {
                            put("sent_at", payload.sentAt) // the partner's original send time
                            put("received_at", System.currentTimeMillis())
                            put("from_me", 0)
                            put("body", payload.body)
                            put("media", 0)
                            put("fingerprint", payload.id)
                            put("uid", payload.id)
                            put("status", "received")
                            put("reply_to", payload.replyTo)
                        }, net.zetetic.database.sqlcipher.SQLiteDatabase.CONFLICT_IGNORE)
                        receivedText = true
                        sentAt = payload.sentAt
                    }
                    is WirePayload.Media -> {
                        val bytes = java.util.Base64.getDecoder().decode(payload.data)
                        storeMedia(
                            payload.id, payload.at, fromMe = false,
                            Attachment(payload.kind, bytes, payload.durationMs, payload.width, payload.height, payload.wave),
                            status = "received",
                        )
                        receivedText = true
                        sentAt = payload.at
                    }
                    is WirePayload.Location -> {
                        storePlace(payload.lat, payload.lon, payload.accuracy, payload.battery, payload.at, payload.until)
                        placeChanged = true
                    }
                    is WirePayload.LocationStop -> {
                        db.execSQL("DELETE FROM places WHERE who = 'partner' AND at < ?", arrayOf<Any>(payload.at))
                        placeChanged = true
                    }
                    is WirePayload.Sos -> {
                        db.insertWithOnConflict("messages", null, ContentValues().apply {
                            put("sent_at", payload.at)
                            put("received_at", System.currentTimeMillis())
                            put("from_me", 0)
                            put("body", SOS_TEXT)
                            put("media", 0)
                            put("fingerprint", payload.id)
                            put("uid", payload.id)
                            put("status", "received")
                        }, net.zetetic.database.sqlcipher.SQLiteDatabase.CONFLICT_IGNORE)
                        if (payload.lat != null && payload.lon != null) {
                            storePlace(payload.lat, payload.lon, payload.accuracy ?: 0f, -1, payload.at, payload.at + SOS_SHARE_MS)
                            placeChanged = true
                        }
                        sos = true
                    }
                    is WirePayload.Pet -> {
                        // Care this version doesn't know is skipped, but still acknowledged.
                        val care = Care.of(payload.care)
                        if (care != null) {
                            val event = PetEvent(payload.id, payload.at, false, care, Species.of(payload.species), payload.name)
                            storePet(event)
                            petEvent = event
                        }
                    }
                    is WirePayload.Shared -> {
                        storeShared(SharedItem(payload.id, payload.at, false, payload.kind, JSONObject(payload.data)))
                        sharedChanged = true
                        // A touch that waited hours in the outbox is no longer a heartbeat: store it, but don't buzz.
                        if (payload.kind == app.pocketcalc.together.Kinds.TOUCH && abs(System.currentTimeMillis() - payload.at) < TOUCH_FRESH_MS) touched = true
                    }
                    is WirePayload.CallOffer -> {
                        // A ring that arrives late (the partner's phone was offline) is stale: ignore it.
                        if (abs(System.currentTimeMillis() - payload.at) < CALL_OFFER_TTL_MS) {
                            val key = runCatching { java.util.Base64.getDecoder().decode(payload.key) }.getOrNull()
                            if (key != null && key.size == 32) call = CallSignal.Offer(payload.id, key, payload.at)
                        }
                    }
                    is WirePayload.CallEnd -> call = CallSignal.End(payload.id, payload.reason)
                    // Never stored: into memory once the envelope counts as received.
                    is WirePayload.Vanish, is WirePayload.VanishRead -> vanishing = payload
                    is WirePayload.CallTrack -> recordings.received(payload)
                    // Words that can't be read are dropped, not a reason to hold up everything behind them.
                    is WirePayload.CallWords -> runCatching { recordings.received(payload) }
                    is WirePayload.CallForget -> recordings.forget(payload.of)
                    is WirePayload.Unknown -> Unit
                    is WirePayload.Delivered ->
                        db.execSQL("UPDATE messages SET status = 'delivered' WHERE uid = ? AND from_me = 1", arrayOf<Any>(payload.id))
                }
                db.execSQL("INSERT INTO seen_envelopes(envelope_id, seen_at) VALUES(?, ?)", arrayOf<Any>(envelopeId, System.currentTimeMillis()))
                if (Protocol.isFromSession(ciphertext)) renewPrekeys()
            }
            db.setTransactionSuccessful()
        } catch (undecryptable: Exception) {
            // Not acknowledged: nothing was stored, and a changed identity stays blocked.
            refused = undecryptable
        } finally {
            db.endTransaction()
        }
        refused?.let { why ->
            if (Protocol.isChangedIdentity(why)) {
                signal.markChanged()
                changed()
            }
            return null
        }
        when (val payload = vanishing) {
            is WirePayload.Vanish -> {
                vanish.received(payload, payload.data?.let { java.util.Base64.getDecoder().decode(it) })
                sweepVanished()
                onReceived?.invoke()
            }
            is WirePayload.VanishRead -> {
                vanish.readByThem(payload.of.toSet())
                sweepVanished()
            }
            else -> Unit
        }
        changed()
        if (receivedText) {
            onReceived?.invoke()
            _petMessage.tryEmit(Unit)
        }
        if (placeChanged) _places.value = _places.value + 1
        petEvent?.let {
            onStoredCare?.invoke(it)
            _pet.value = _pet.value + 1
            _partnerPet.tryEmit(it)
        }
        if (sos) onSos?.invoke()
        call?.let { onCall?.invoke(it) }
        if (sharedChanged) _shared.value = _shared.value + 1
        if (touched) onTouch?.invoke()
        if (BuildConfig.DEBUG && receivedText) Log.d(TAG, "message stored, ${System.currentTimeMillis() - sentAt} ms after the partner sent it")
        return JSONObject().put("accepted", true).toString().encodeToByteArray()
    }

    override fun onNewIdentity(key: String, onion: String) {
        db.execSQL("UPDATE account SET onion_key = ?, onion = ? WHERE singleton = 1", arrayOf<Any>(key, onion))
    }

    /** The partner just reached us: send anything waiting, and open our own connection back if there isn't one. */
    private fun partnerOnline(partner: Partner) {
        flushSoon(0)
        if (tor?.hasLink(partner.onion) == true || closed || !answering.compareAndSet(false, true)) return
        // Its own thread: the pinger may still be stuck trying to reach the partner from before they came online.
        Thread({ try { ping() } finally { answering.set(false) } }, "answer-online").apply { isDaemon = true }.start()
    }

    private fun ping() {
        val transport = tor ?: return
        val partner = partner() ?: return
        if (!transport.ready) return
        runCatching { transport.post(partner.onion, PeerAuth.PING_PATH, liveBody(), PING_TIMEOUT_MS) }
            .onSuccess { lastContactAt = System.currentTimeMillis() }
    }

    /**
     * Keeps the connection to the partner warm, always (screen off and battery saver too): over a warm connection a
     * message arrives in a second or two, over a new one Tor takes 20-60 s. A ping is a few hundred bytes.
     */
    private fun keepWarm() = ping()

    override fun onReady() {
        changed()
        flushSoon(0)
        // Tell the partner we're online (they send anything waiting), then keep the connection warm.
        runCatching { pinger.execute(::ping) }
        if (!pinging) {
            pinging = true
            runCatching { pinger.scheduleWithFixedDelay(::keepWarm, PING_SECONDS, PING_SECONDS, TimeUnit.SECONDS) }
        }
    }

    /** The keys a pairing was made with are replaced once it works both ways, and deleted a week later ([Protocol.oldPrekeys]). */
    private fun renewPrekeys() {
        val pairedAt = db.rawQuery("SELECT paired_at FROM partner WHERE singleton = 1", arrayOf<String>()).use { if (it.moveToFirst()) it.getLong(0) else return }
        if (Protocol.prekeysAreUsed(signal, pairedAt)) Protocol.installPrekeys(signal)
        Protocol.oldPrekeys(signal).forEach(signal::removePrekeys)
    }

    private fun loadOrCreateIdentity(): Identity {
        db.rawQuery("SELECT identity_key_pair, registration_id, device_id, auth_seed FROM account WHERE singleton = 1", arrayOf<String>()).use { c ->
            if (c.moveToFirst()) return Identity(IdentityKeyPair(c.getBlob(0)), c.getInt(1), UUID.fromString(c.getString(2)), c.getBlob(3))
        }
        val created = Protocol.newIdentity()
        db.beginTransaction()
        try {
            db.insertOrThrow("account", null, ContentValues().apply {
                put("singleton", 1)
                put("identity_key_pair", created.keyPair.serialize())
                put("registration_id", created.registrationId)
                put("device_id", created.deviceId.toString())
                put("auth_seed", created.authSeed)
            })
            Protocol.installPrekeys(signal)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return created
    }

    companion object {
        private const val TAG = "PocketcalcChat"
        /** Outbox slot for location updates: a newer position replaces one not yet delivered. */
        private const val LOCATION_SLOT = "location"
        private const val CALL_SLOT = "call"
        private const val CALL_OFFER_TTL_MS = 60_000L
        // Opening the call's stream may need a new Tor circuit.
        // Reaching the caller's phone can take a while over a cold Tor connection; ringing lasts a minute anyway.
        private const val CALL_CONNECT_TIMEOUT_MS = 60_000
        private const val SOS_TEXT = "\uD83C\uDD98 SOS: I need you now."
        private const val VOICE_TEXT = "Voice message"
        // A touch still buzzes if Tor took a while to bring it (a slow first connection can take minutes).
        private const val TOUCH_FRESH_MS = 10 * 60_000L
        private const val PHOTO_TEXT = "Photo"
        /** An SOS not delivered over Tor by then also goes by SMS (if there's a number). */
        private const val SOS_SMS_AFTER_MS = 15_000L
        private const val SOS_NUMBER = "sos_sms_number"
        private const val DIRECT_CALLS = "direct_calls"
        private const val TAKES_REQUESTS = "takes_requests"
        private const val EMERGENCY = "112"
        /** After an SOS, the location stays shared for an hour. */
        const val SOS_SHARE_MS = 60 * 60_000L
        // Retries start fast and back off; the partner's "I'm online" ping also triggers an immediate retry.
        private val RETRY_STEPS = longArrayOf(1, 2, 4, 8, 15, 30)
        private const val NOT_READY_RETRY_SECONDS = 2L
        private const val REFUSED_RETRY_SECONDS = 60L
        /** Well inside the partner's idle timeout (TorTransport), so the connection never goes cold. */
        private const val PING_SECONDS = 75L
        // An unreachable partner shouldn't tie up the pinger for long; they ping us when they're back.
        private const val PING_TIMEOUT_MS = 30_000
        // "typing…" is refreshed every 3 s while typing and fades 6 s after the last refresh.
        private const val TYPING_REFRESH_MS = 3_000L
        private const val TYPING_SHOW_MS = 6_000L
        // "online" lasts through two missed pings (they come every 75 s).
        private const val ONLINE_FOR_MS = 150_000L
        /** What a version can do, said along with every ping. */
        private const val CAN = "can"
        private const val CAN_VANISH = "vanish"
        private const val PARTNER_CAN = "partner_can"
        /** This run's disappearing room, in pings. */
        private const val ROOM = "room"
        private val PONG = """{"online":true}""".encodeToByteArray()
        private const val SEND_TIMEOUT_MS = 90_000
        // Reaching a phone for the first time over Tor can take a while.
        private const val PAIR_TIMEOUT_MS = 90_000
        private const val MY_NAME = "my_name"
        /** The website's receipt for this phone. Not in backups: it's worth nothing on another phone. */
        private const val RECEIPT = "activation"
        private const val ACTIVATE_TRIES = 4
        private const val MAX_RECEIPT_BYTES = 64 * 1024
        private const val NOT_ACTIVATED = "Their copy of the app isn't activated, or it's an older version. You each need your own download of the current version from syndrix.tech."
        private const val CONTACT_NAME = "contact_name"
        /** The partner's name from an imported chat (MessageStore). */
        private const val IMPORTED_NAME = "partner_name"
        private const val TOR_WAIT_MS = 60_000L
        private const val PAIR_RETRY_MS = 180_000L
        private val ENVELOPE_ID = Regex("[0-9a-f-]{36}")
    }
}
