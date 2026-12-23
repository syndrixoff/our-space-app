package app.pocketcalc.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import java.util.Locale

/**
 * The SOS's backup: a plain SMS to the partner's number when the SOS hasn't arrived over Tor within a few seconds.
 * It needs no internet, only the SIM. The carrier can read it, so it says only what an emergency needs: that it's an
 * SOS and where you are. Nothing in it names this app.
 */
object SosSms {
    fun allowed(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    /** A phone number as typed, cleaned (digits and a leading +); null if it can't be one. */
    fun clean(number: String?): String? {
        val trimmed = number?.trim().orEmpty()
        val digits = trimmed.filter { it.isDigit() }
        if (digits.length !in 6..15) return null
        return (if (trimmed.startsWith("+")) "+" else "") + digits
    }

    fun text(lat: Double?, lon: Double?, accuracy: Float?): String = buildString {
        append("SOS: I need you now.")
        if (lat != null && lon != null) {
            append(" I'm here: https://maps.google.com/?q=%.5f,%.5f".format(Locale.US, lat, lon))
            if (accuracy != null && accuracy > 0f) append(" (within ${accuracy.toInt()} m)")
        } else {
            append(" My location isn't known.")
        }
    }

    /** Sends it; false if it couldn't be (no permission, no SIM, the number refused). */
    fun send(context: Context, number: String, lat: Double?, lon: Double?, accuracy: Float?): Boolean = runCatching {
        if (!allowed(context)) return false
        @Suppress("DEPRECATION")
        val sms = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
        val parts = sms.divideMessage(text(lat, lon, accuracy))
        sms.sendMultipartTextMessage(number, null, parts, null, null)
        true
    }.getOrDefault(false)
}
