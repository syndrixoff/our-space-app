package app.pocketcalc.disguise

import android.content.Context
import android.util.Base64
import androidx.compose.ui.graphics.Color
import app.pocketcalc.crypto.DeviceKey

/** Where the bunny sleeps in the solar system cover. Finding her only opens the lookup; the secret code still opens the space. */
enum class SecretPlanet(val id: String, val displayName: String, val color: Color) {
    MOON("moon", "Moon", Color(0xFFD8DDE6)),
    MERCURY("mercury", "Mercury", Color(0xFFB8B2A6)),
    VENUS("venus", "Venus", Color(0xFFE8C488)),
    EARTH("earth", "Earth", Color(0xFF5FA8FF)),
    MARS("mars", "Mars", Color(0xFFE0724A)),
    JUPITER("jupiter", "Jupiter", Color(0xFFE0B384)),
    SATURN("saturn", "Saturn", Color(0xFFEBD39E)),
    URANUS("uranus", "Uranus", Color(0xFF8CE3EC)),
    NEPTUNE("neptune", "Neptune", Color(0xFF4E7DFF));

    companion object {
        // Neutral names, and sealed by the phone's own key: whoever reads the app's files learns neither the planet nor that there is one.
        private const val PREFS = "settings"
        private const val KEY = "v"
        private const val AAD = "sky-v1"
        private val key by lazy { DeviceKey("settings-view") }

        /** The phone's security chip can be slow: call off the main thread. */
        fun current(context: Context): SecretPlanet = runCatching {
            val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return MOON
            entries[key.open(Base64.decode(saved, Base64.NO_WRAP), AAD).single().toInt()]
        }.getOrDefault(MOON)

        /** Off the main thread too. */
        fun set(context: Context, planet: SecretPlanet) {
            // One byte whichever it is, so its length says nothing.
            val sealed = key.seal(byteArrayOf(planet.ordinal.toByte()), AAD)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
        }
    }
}
