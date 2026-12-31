package app.pocketcalc.call

import android.util.Log
import app.pocketcalc.BuildConfig
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** Numbers about a live call for the test build's log: how much went and came, never what, nor any address. */
internal object CallMeter {
    val voiceOut = AtomicInteger()
    val voicePlayed = AtomicInteger()
    val picturesOut = AtomicInteger()
    val picturesShown = AtomicInteger()
    @Volatile private var loudestOut = 0
    @Volatile private var loudestIn = 0

    fun heard(pcm: ByteArray, mine: Boolean) {
        if (!BuildConfig.DEBUG) return
        var most = 0
        for (i in 0 until pcm.size - 1 step 2) most = maxOf(most, abs((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)))
        if (mine) loudestOut = maxOf(loudestOut, most) else loudestIn = maxOf(loudestIn, most)
    }

    fun report(direct: Boolean, rttMs: Int) {
        if (!BuildConfig.DEBUG) return
        Log.i("PocketcalcCall", "${if (direct) "direct" else "tor"}, round trip $rttMs ms; voice packets out ${voiceOut.getAndSet(0)}, played ${voicePlayed.getAndSet(0)}; " +
            "loudest out $loudestOut, in $loudestIn; pictures out ${picturesOut.getAndSet(0)}, shown ${picturesShown.getAndSet(0)}")
        loudestOut = 0
        loudestIn = 0
    }
}
