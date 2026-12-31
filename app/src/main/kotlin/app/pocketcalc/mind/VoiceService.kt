package app.pocketcalc.mind

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import kotlinx.coroutines.runBlocking

/** Turns Mochi's words into sound with Phonon, in the same sealed process as [HearingService] and for the same reason. */
class VoiceService : Service() {
    private var voice: TextToSpeech? = null

    override fun onBind(intent: Intent): IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != OPEN && code != SAY || Build.VERSION.SDK_INT < HearingService.MIN_SDK) return super.onTransact(code, data, reply, flags)
            // Never the reason: a library's message could hold her words.
            val answer = runCatching {
                check(HearingService.sealed)
                if (code == OPEN) open(data.readString()!!) else say(data.readString()!!, ParcelFileDescriptor.CREATOR.createFromParcel(data))
            }.getOrNull()
            reply?.writeString(answer)
            return true
        }
    }

    @Synchronized
    private fun open(path: String): String {
        if (voice == null) voice = TextToSpeech.create(
            TextToSpeechOptions(
                baseOptions = BaseOptions.builder().setModelAssetPath(path).setDelegate(Delegate.CPU).build(),
                defaultVoiceId = VOICE,
                cacheDirectory = cacheDir.absolutePath,
            ),
        )
        return "ok"
    }

    /** Writes 16-bit mono sound to [out] as it is made. When nobody reads it any more, the writing fails and that ends it. */
    @Synchronized
    private fun say(words: String, out: ParcelFileDescriptor): String {
        ParcelFileDescriptor.AutoCloseOutputStream(out).use { sound ->
            val voice = checkNotNull(voice)
            runBlocking {
                voice.synthesizeStream(words).collect { chunk ->
                    check(chunk.sampleRateHz == RATE)
                    sound.write(Speech.pcm(chunk.samples))
                }
            }
        }
        return "ok"
    }

    override fun onDestroy() {
        voice?.close()
        voice = null
    }

    companion object {
        const val OPEN = IBinder.FIRST_CALL_TRANSACTION
        const val SAY = IBinder.FIRST_CALL_TRANSACTION + 1
        const val RATE = 24_000
        /** One of the voices inside the file. */
        private const val VOICE = "freya"
    }
}
