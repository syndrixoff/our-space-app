package app.pocketcalc.pet

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import app.pocketcalc.background.FetchService
import app.pocketcalc.background.Wake
import app.pocketcalc.data.Session
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.URI

/** Where her brain's download stands, for the offer on her screen. Sizes in bytes, of [PetModelFile.SIZE]. */
sealed interface BrainState {
    /** Nothing to show: she has it, it's on its way another way, this phone can't hold it, or "not now". */
    data object Hidden : BrainState

    /** It can be had. [have] bytes are here from an earlier go; [mobileData]: the phone is on a metered network. */
    data class Offer(val have: Long, val mobileData: Boolean) : BrainState

    /** Coming in; [connecting] while no bytes flow yet (Tor starting, or reconnecting after a drop). */
    data class Downloading(val have: Long, val connecting: Boolean) : BrainState

    /** Whole: its SHA-256 is being checked. */
    data object Checking : BrainState

    /** Checked and kept: she talks with it now. */
    data object Ready : BrainState

    /** Stopped, for [why]; [have] bytes are kept for another go. For no space: [needed] and [free] bytes. */
    data class Failed(val why: Why, val have: Long, val needed: Long = 0, val free: Long = 0) : BrainState
}

/** Why the download stopped. The first three are pauses that carry on by themselves when the reason goes. */
enum class Why { LOCKED, MOBILE_DATA, TIME_LIMIT, NO_SPACE, NO_CONNECTION, UNAVAILABLE, WRONG_FILE, DAMAGED, NOT_STARTED }

/**
 * Her brain, downloaded in the app when the APK didn't bring it: through the app's own Tor, like every other byte it
 * sends or fetches, so neither GitHub nor the network learns which phone has this app. Slower than a direct download,
 * on purpose. It runs in [FetchService] (a data-sync foreground service), so it keeps going when her screen is left,
 * and stops with a full lock (Tor stops then); the .part stays, and it carries on from there (an HTTP Range request)
 * the next time her screen opens. Whole, it's checked against [PetModelFile.SHA256] and loaded at once.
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
    private const val USER_AGENT = "PocketCalc (Android)"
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
        if (!BrainOffer.shows(PetModelHost.totalRam(app), PetModelFile.has(app), PetModelFile.comesAnotherWay(app))) {
            now.value = BrainState.Hidden
            return
        }
        val have = PetModelFile.part(app).length()
        val metered = metered(app)
        if (have > 0 && !metered && (shown is BrainState.Hidden || shown is BrainState.Offer || (shown is BrainState.Failed && shown.why in PAUSES))) {
            start(app, overMobileData = false)
            return
        }
        // A real failure keeps its reason on screen until "Try again".
        if (shown is BrainState.Failed && shown.why !in PAUSES) return
        now.value = if (dismissed && have == 0L) BrainState.Hidden else BrainState.Offer(have, metered)
    }

    /**
     * "Get it", "Continue" or "Try again". On mobile data it only asks (the offer says so) unless [overMobileData]; with
     * too little space it says how much is needed. Reads files: off the main thread.
     */
    fun start(context: Context, overMobileData: Boolean) {
        val app = context.applicationContext
        val have: Long
        synchronized(lock) {
            if (running) return
            have = PetModelFile.part(app).length()
            val free = PetModelFile.dir(app).usableSpace
            when (BrainOffer.before(free, have, metered(app), overMobileData)) {
                BrainOffer.Before.NO_SPACE -> {
                    now.value = BrainState.Failed(Why.NO_SPACE, have, needed = BrainOffer.needed(have), free = free)
                    return
                }
                BrainOffer.Before.ASK_MOBILE_DATA -> {
                    now.value = BrainState.Offer(have, mobileData = true)
                    return
                }
                BrainOffer.Before.GO -> Unit
            }
            running = true
            cancelled = false
            pausedFor = null
            dismissed = false
            this.overMobileData = overMobileData
            // From here the .part is the download's (PetModelFile.ready leaves it alone).
            PetModelFile.downloading = true
            now.value = BrainState.Downloading(have, connecting = true)
        }
        if (!FetchService.start(app)) ended(BrainState.Failed(Why.NOT_STARTED, have))
    }

    /** Stops it and deletes what came, freeing the space. */
    fun cancel(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            if (running) {
                // The download deletes the part as it ends.
                cancelled = true
                open?.close()
                lock.notifyAll()
                return
            }
        }
        PetModelFile.part(app).delete()
        now.value = BrainState.Offer(0, metered(app))
    }

    /** "Not now": the offer goes until the app starts again (a half-done download stays on screen, to finish or cancel). */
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
    internal fun couldntStart() = ended(BrainState.Failed(Why.NOT_STARTED, 0))

    /** The download, on [FetchService]'s thread, until it's whole and checked, fails, pauses or is cancelled. */
    internal fun work(context: Context, shown: (percent: Int) -> Unit) {
        val app = context.applicationContext
        val end = try {
            fetch(app, shown)
        } catch (failed: Exception) {
            BrainState.Failed(Why.NO_CONNECTION, PetModelFile.part(app).length())
        }
        ended(end)
        if (end == BrainState.Ready) PetModelHost.arrived(app)
    }

    private fun fetch(app: Context, shown: (percent: Int) -> Unit): BrainState {
        val part = PetModelFile.part(app)
        val download = PetModelDownload(part, PetModelFile.SIZE, tor(app))
        var failures = 0
        var lastShown = 0L
        fun stop() = cancelled || pausedFor != null
        while (true) {
            if (!Session.isUnlocked) pausedFor = Why.LOCKED
            if (stop()) return stopped(app, part)
            val before = part.length()
            Wake.lease(app, LEASE_MS)
            val whole = try {
                download.run(PetModelFile.URL, ::stop) { have ->
                    val at = SystemClock.elapsedRealtime()
                    if (at - lastShown >= SHOW_EVERY_MS) {
                        lastShown = at
                        now.value = BrainState.Downloading(have, connecting = false)
                        shown(percent(have))
                        // Short wake leases, renewed while bytes come: never held open-ended.
                        Wake.lease(app, LEASE_MS)
                        if (!overMobileData && metered(app)) pausedFor = Why.MOBILE_DATA
                    }
                }
            } catch (gone: PetModelDownload.Unavailable) {
                return BrainState.Failed(Why.UNAVAILABLE, part.length())
            } catch (wrong: PetModelDownload.WrongFile) {
                part.delete()
                return BrainState.Failed(Why.WRONG_FILE, 0)
            } catch (dropped: Exception) {
                // A drop, a timeout, Tor not up yet, a lock (Tor stops with it), or the socket closed by cancel or a pause.
                if (!Session.isUnlocked) pausedFor = Why.LOCKED
                if (stop()) return stopped(app, part)
                if (part.length() > before) failures = 0
                if (++failures > MAX_FAILURES) return BrainState.Failed(Why.NO_CONNECTION, part.length())
                now.value = BrainState.Downloading(part.length(), connecting = true)
                synchronized(lock) { if (!stop()) lock.wait(backoff(failures)) }
                continue
            }
            if (!whole) return stopped(app, part)
            now.value = BrainState.Checking
            shown(100)
            return if (PetModelFile.install(app) != null) BrainState.Ready else BrainState.Failed(Why.DAMAGED, 0)
        }
    }

    private fun ended(end: BrainState) {
        synchronized(lock) {
            running = false
            open = null
            PetModelFile.downloading = false
            now.value = end
        }
    }

    /** Cancelled: the part goes. Paused: it stays, for later. */
    private fun stopped(app: Context, part: File): BrainState {
        if (cancelled) {
            part.delete()
            return BrainState.Offer(0, metered(app))
        }
        return BrainState.Failed(pausedFor ?: Why.NO_CONNECTION, part.length())
    }

    /** 5 s, 10 s, 20 s, 40 s, then a minute. */
    private fun backoff(failures: Int): Long = (5_000L shl (failures - 1).coerceIn(0, 4)).coerceAtMost(60_000L)

    private fun percent(have: Long): Int = (have * 100 / PetModelFile.SIZE).toInt().coerceIn(0, 100)

    /** Each GET through the app's Tor; the open one is kept so cancel can close it at once. */
    private fun tor(app: Context) = PetModelDownload.Fetcher { url, from ->
        val uri = URI(url)
        val path = uri.rawPath.ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
        if (!Session.isUnlocked) throw IOException("locked")
        val reply = Session.messenger(app).get(uri.host, path, USER_AGENT, from)
        PetModelDownload.Reply(reply.status, reply.headers, reply.body) { reply.close() }.also { r ->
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
