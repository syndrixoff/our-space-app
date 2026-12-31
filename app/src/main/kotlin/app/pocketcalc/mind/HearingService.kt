package app.pocketcalc.mind

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import com.google.mediapipe.tasks.audio.audiotranscriber.AudioTranscriber
import com.google.mediapipe.tasks.audio.audiotranscriber.AudioTranscriber.AudioTranscriberOptions
import com.google.mediapipe.tasks.audio.audiotranscriber.AudioTranscriberResult
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import java.io.InputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * Turns speech into text, in a process of its own that can't reach any network. That is on purpose: Google's speech library
 * holds code that reports usage to Google, and here it can't reach anyone, nor go around Tor. The part that sends is left out
 * of the build, and before the library is loaded the kernel is told to refuse this process every socket ([seal]).
 * (Android's own isolatedProcess would be stricter, but the library only takes a model by its path, which such a process
 * can't open.)
 */
class HearingService : Service() {
    private var ears: AudioTranscriber? = null

    override fun onBind(intent: Intent): IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != OPEN && code != HEAR || Build.VERSION.SDK_INT < MIN_SDK) return super.onTransact(code, data, reply, flags)
            // Never the reason: a library's message could hold something that was said.
            val answer = runCatching {
                check(sealed)
                if (code == OPEN) open(data.readString()!!, data.readString()!!) else ParcelFileDescriptor.CREATOR.createFromParcel(data).use { hear(it) }
            }.getOrNull()
            reply?.writeString(answer)
            return true
        }
    }

    @Synchronized
    private fun open(path: String, on: String): String {
        ears?.close()
        ears = null
        val base = BaseOptions.builder().setModelAssetPath(path).setDelegate(Delegate.valueOf(on))
        if (on == "NPU") base.setDelegateOptions(BaseOptions.DelegateOptions.NpuOptions.builder().setDispatchLibraryDirectory(applicationInfo.nativeLibraryDir).build())
        ears = AudioTranscriber.createFromOptions(
            this,
            AudioTranscriberOptions.builder()
                .setBaseOptions(base.build())
                .setSampleRateHz(RATE)
                .build(),
        )
        return "ok"
    }

    /** Reads 16-bit mono sound until it ends. */
    @Synchronized
    private fun hear(sound: ParcelFileDescriptor): String {
        val ears = checkNotNull(ears)
        val heard = JSONArray()
        fun keep(result: AudioTranscriberResult) = result.segments().filter { it.isFinal && it.transcript().isNotBlank() }.forEach {
            heard.put(JSONObject().put("from", it.fromTimestampMs()).put("to", it.toTimestampMs()).put("text", it.transcript().trim()))
        }
        ParcelFileDescriptor.AutoCloseInputStream(sound).use { input ->
            val bytes = ByteArray(RATE * 2 * CHUNK_SECONDS)
            while (true) {
                val n = input.fill(bytes)
                if (n >= 2) keep(ears.transcribe(FloatArray(n / 2) { ((bytes[it * 2 + 1].toInt() shl 8) or (bytes[it * 2].toInt() and 0xFF)) / 32768f }, false))
                if (n < bytes.size) break
            }
        }
        keep(ears.finishStream())
        return heard.toString()
    }

    private fun InputStream.fill(into: ByteArray): Int {
        var at = 0
        while (at < into.size) {
            val n = read(into, at, into.size - at)
            if (n < 0) break
            at += n
        }
        return at
    }

    override fun onDestroy() {
        ears?.close()
        ears = null
    }

    companion object {
        const val OPEN = IBinder.FIRST_CALL_TRANSACTION
        const val HEAR = IBinder.FIRST_CALL_TRANSACTION + 1
        const val RATE = 16_000
        const val MIN_SDK = 28
        private const val CHUNK_SECONDS = 10

        /** Without it nothing is ever loaded, heard or said ([VoiceService] runs in this process too). */
        internal val sealed by lazy { runCatching { System.loadLibrary("sealed"); seal() }.getOrDefault(false) }

        /** No sockets for this process from now on. False if the kernel wouldn't. */
        @JvmStatic
        private external fun seal(): Boolean
    }
}
