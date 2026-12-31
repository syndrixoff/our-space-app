package app.pocketcalc.pet

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import app.pocketcalc.background.FetchService
import app.pocketcalc.background.Wake
import app.pocketcalc.data.Session
import app.pocketcalc.mind.Got
import app.pocketcalc.mind.Kit
import app.pocketcalc.mind.Piece
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.Closeable
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Where her brain's download stands, for the offer on her screen. [got] is how much of it all is here. */
sealed interface BrainState {
    /** Nothing to show: she has it all, this phone can't hold it, or "Skip". */
    data object Hidden : BrainState

    /** It can be had. Some may be here from an earlier go; [mobileData]: the phone is on a metered network. */
    data class Offer(val got: Got, val mobileData: Boolean) : BrainState

    /** Coming in, now the model for [forWhat]; [connecting] while no bytes flow yet (Tor starting, or reconnecting after a drop). */
    data class Downloading(val got: Got, val forWhat: String, val connecting: Boolean) : BrainState

    /** A model is whole: its SHA-256 is being checked. */
    data object Checking : BrainState

    /** All of it checked and kept. */
    data object Ready : BrainState

    /** Stopped, for [why]; what came is kept for another go. For no space: [needed] and [free] bytes. */
    data class Failed(val why: Why, val got: Got, val needed: Long = 0, val free: Long = 0) : BrainState
}

/** Why the download stopped. The first three are pauses that carry on by themselves when the reason goes. */
enum class Why { LOCKED, MOBILE_DATA, TIME_LIMIT, NO_SPACE, NO_CONNECTION, UNAVAILABLE, WRONG_FILE, DAMAGED, NOT_STARTED }

/**
 * Her models, the ones that suit this phone ([Kit]), downloaded one after another, straight from Hugging Face and not
 * through Tor (owner's decision, 31 December 2026: over Tor 1.6 GB took hours). So Hugging Face, and whoever runs the
 * network, can see that this phone fetches these files; nothing else goes along, not even the app's name. It runs in [FetchService] (a data-sync foreground service), so it keeps going when her screen is left,
 * and stops with a full lock; what came stays, and it carries on from there (an HTTP Range request)
 * the next time her screen opens. Whole, each is checked against its pinned SHA-256; the one she talks with is used at once.
 */
object BrainDownload {
    private val now = MutableStateFlow<BrainState>(BrainState.Hidden)
    val state: StateFlow<BrainState> = now

    private val lock = Object()
    @Volatile private var running = false
    @Volatile private var cancelled = false
    @Volatile private var pausedFor: Why? = null
    @Volatile private var overMobileData = false
    @Volatile private var dismissed = false
    @Volatile private var open: Closeable? = null

    private val PAUSES = setOf(Why.LOCKED, Why.MOBILE_DATA, Why.TIME_LIMIT)
    private const val CONNECT_MS = 20_000
    private const val READ_MS = 30_000
    /** Tries in a row that brought nothing before it gives up; the waits between them grow from 5 s to a minute. */
    private const val MAX_FAILURES = 8
    private const val SHOW_EVERY_MS = 500L
    private const val LEASE_MS = 60_000L

    /**
     * Her screen opened: what to offer. A download that stopped with the app, a lock or a move to mobile data carries on
     * by itself, if the phone is off mobile data. Reads files: off the main thread.
     */
    fun refresh(context: Context) {
        val app = context.applicationContext
        val shown = now.value
        // "She has her brain" stays until its card goes by itself.
        if (running || shown == BrainState.Ready) return
        if (Kit.missing(app).isEmpty()) {
            now.value = BrainState.Hidden
            return
        }
        val got = Kit.got(app)
        val metered = metered(app)
        if (got.part > 0 && !metered && (shown is BrainState.Hidden || shown is BrainState.Offer || (shown is BrainState.Failed && shown.why in PAUSES))) {
            start(app, overMobileData = false)
            return
        }
        // A real failure keeps its reason on screen until "Try again".
        if (shown is BrainState.Failed && shown.why !in PAUSES) return
        now.value = if (dismissed && got.part == 0L) BrainState.Hidden else BrainState.Offer(got, metered)
    }

    /**
     * "Get it", "Continue" or "Try again". On mobile data it only asks (the offer says so) unless [overMobileData]; with
     * too little space it says how much is needed. Reads files: off the main thread.
     */
    fun start(context: Context, overMobileData: Boolean) {
        val app = context.applicationContext
        val got: Got
        synchronized(lock) {
            if (running) return
            got = Kit.got(app)
            val free = PetModelFile.dir(app).usableSpace
            when (BrainOffer.before(free, got.have, metered(app), overMobileData, got.total)) {
                BrainOffer.Before.NO_SPACE -> {
                    now.value = BrainState.Failed(Why.NO_SPACE, got, needed = BrainOffer.needed(got.have, got.total), free = free)
                    return
                }
                BrainOffer.Before.ASK_MOBILE_DATA -> {
                    now.value = BrainState.Offer(got, mobileData = true)
                    return
                }
                BrainOffer.Before.GO -> Unit
            }
            running = true
            cancelled = false
            pausedFor = null
            dismissed = false
            this.overMobileData = overMobileData
            now.value = BrainState.Downloading(got, Kit.missing(app).firstOrNull()?.forWhat.orEmpty(), connecting = true)
        }
        if (!FetchService.start(app)) ended(BrainState.Failed(Why.NOT_STARTED, got))
    }

    /** Stops it and deletes the model that was coming in, freeing the space. Whole ones stay. */
    fun cancel(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            if (running) {
                // The download deletes what came as it ends.
                cancelled = true
                open?.close()
                lock.notifyAll()
                return
            }
        }
        dropParts(app)
        now.value = BrainState.Offer(Kit.got(app), metered(app))
    }

    /** "Skip": the offer goes until the app starts again (a half-done download stays on screen, to finish or cancel). */
    fun dismiss() {
        dismissed = true
        if (!running) now.value = BrainState.Hidden
    }

    /** Android ended the service's time (data sync gets 6 hours a day on Android 15): stops, keeping what came. */
    fun pause(why: Why) {
        synchronized(lock) {
            if (!running) return
            pausedFor = why
            open?.close()
            lock.notifyAll()
        }
    }

    /** True from "Get it" until it's done, failed, paused or cancelled. */
    internal val isRunning: Boolean get() = running

    /** The service couldn't start or go foreground. */
    internal fun couldntStart(context: Context) = ended(BrainState.Failed(Why.NOT_STARTED, Kit.got(context)))

    /** The download, on [FetchService]'s thread, until everything is whole and checked, fails, pauses or is cancelled. */
    internal fun work(context: Context, shown: (percent: Int) -> Unit) {
        val app = context.applicationContext
        val end = try {
            fetchAll(app, shown)
        } catch (failed: Exception) {
            BrainState.Failed(Why.NO_CONNECTION, Kit.got(app))
        }
        ended(end)
    }

    private fun fetchAll(app: Context, shown: (percent: Int) -> Unit): BrainState {
        // Earlier versions fetched Omni on bigger phones: a half-done one would never be finished.
        LfmFile.part(app, Lfm.OMNI).delete()
        // The untuned model she talked with before.
        for (old in listOf("", ".ok", ".down")) File(PetModelFile.dir(app), "LFM2.5-VL-450M_int4_fixB_v0200.litertlm$old").delete()
        while (true) {
            val piece = Kit.missing(app).firstOrNull() ?: return BrainState.Ready
            fetch(app, piece, shown)?.let { return it }
            if (piece.file is Lfm) PetModelHost.arrived(app)
        }
    }

    /** Null once [piece] is here and checked; otherwise why not. */
    private fun fetch(app: Context, piece: Piece, shown: (percent: Int) -> Unit): BrainState? {
        val part = LfmFile.part(app, piece.file)
        val whole = Kit.got(app).let { it.copy(have = it.have - part.length()) }
        fun got() = part.length().let { Got(whole.have + it, whole.total, it) }
        val download = PetModelDownload(part, piece.file.size, direct)
        var failures = 0
        var lastShown = 0L
        fun stop() = cancelled || pausedFor != null
        while (true) {
            if (!Session.isUnlocked) pausedFor = Why.LOCKED
            if (stop()) return stopped(app)
            val before = part.length()
            Wake.lease(app, LEASE_MS)
            val all = try {
                download.run(piece.url, ::stop) { have ->
                    val at = SystemClock.elapsedRealtime()
                    if (at - lastShown >= SHOW_EVERY_MS) {
                        lastShown = at
                        now.value = BrainState.Downloading(Got(whole.have + have, whole.total, have), piece.forWhat, connecting = false)
                        shown(percent(whole.have + have, whole.total))
                        // Short wake leases, renewed while bytes come: never held open-ended.
                        Wake.lease(app, LEASE_MS)
                        if (!overMobileData && metered(app)) pausedFor = Why.MOBILE_DATA
                    }
                }
            } catch (gone: PetModelDownload.Unavailable) {
                return BrainState.Failed(Why.UNAVAILABLE, got())
            } catch (wrong: PetModelDownload.WrongFile) {
                part.delete()
                return BrainState.Failed(Why.WRONG_FILE, got())
            } catch (dropped: Exception) {
                // A drop, a timeout, a lock, or the connection closed by cancel or a pause.
                if (!Session.isUnlocked) pausedFor = Why.LOCKED
                if (stop()) return stopped(app)
                if (part.length() > before) failures = 0
                if (++failures > MAX_FAILURES) return BrainState.Failed(Why.NO_CONNECTION, got())
                now.value = BrainState.Downloading(got(), piece.forWhat, connecting = true)
                synchronized(lock) { if (!stop()) lock.wait(backoff(failures)) }
                continue
            }
            if (!all) return stopped(app)
            now.value = BrainState.Checking
            return if (LfmFile.install(app, piece.file)) null else BrainState.Failed(Why.DAMAGED, got())
        }
    }

    private fun ended(end: BrainState) {
        synchronized(lock) {
            running = false
            open = null
            now.value = end
        }
    }

    private fun dropParts(app: Context) = Kit.pieces().forEach { LfmFile.part(app, it.file).delete() }

    /** Cancelled: what came goes. Paused: it stays, for later. */
    private fun stopped(app: Context): BrainState {
        if (cancelled) {
            dropParts(app)
            return BrainState.Offer(Kit.got(app), metered(app))
        }
        return BrainState.Failed(pausedFor ?: Why.NO_CONNECTION, Kit.got(app))
    }

    /** 5 s, 10 s, 20 s, 40 s, then a minute. */
    private fun backoff(failures: Int): Long = (5_000L shl (failures - 1).coerceIn(0, 4)).coerceAtMost(60_000L)

    private fun percent(have: Long, total: Long): Int = (have * 100 / total).toInt().coerceIn(0, 100)

    /**
     * Each GET over the phone's own internet, HTTPS only (PetModelDownload checks every address, redirects too). The open
     * one is kept so cancel can close it at once.
     */
    private val direct = PetModelDownload.Fetcher { url, from ->
        if (!Session.isUnlocked) throw IOException("locked")
        val connection = URL(url).openConnection() as HttpsURLConnection
        connection.connectTimeout = CONNECT_MS
        connection.readTimeout = READ_MS
        connection.useCaches = false
        connection.instanceFollowRedirects = false
        // Says nothing about the app or the phone, and asks for the file as it is.
        connection.setRequestProperty("User-Agent", "Android")
        connection.setRequestProperty("Accept-Encoding", "identity")
        if (from > 0) connection.setRequestProperty("Range", "bytes=$from-")
        val status = try {
            connection.responseCode
        } catch (failed: IOException) {
            connection.disconnect()
            throw failed
        }
        val headers = connection.headerFields.entries.mapNotNull { (name, values) -> name?.let { it.lowercase() to values.last() } }.toMap()
        val body = (if (status >= 400) connection.errorStream else connection.inputStream) ?: ByteArray(0).inputStream()
        PetModelDownload.Reply(status, headers, body) { connection.disconnect() }.also { r ->
            open = r
            // Cancelled or paused while it connected: let go now.
            if (cancelled || pausedFor != null) r.close()
        }
    }

    /** On mobile data, or another network that counts what's used (a hotspot); not when offline. */
    private fun metered(context: Context): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            !(Build.VERSION.SDK_INT >= 30 && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED))
    }
}
