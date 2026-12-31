package app.pocketcalc.disguise

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import app.pocketcalc.data.PutDown

/**
 * Back to the cover when the phone is put down (PutDown decides). Listens only while the app is on screen, and needs
 * no permission. [busy]: nothing to hide, or something it mustn't interrupt (a call, a voice message, a video).
 * [slow]: you may be typing or reading a dialog, so it waits longer.
 */
class PutDownLock(
    private val context: Context,
    private val busy: () -> Boolean,
    private val slow: () -> Boolean,
    private val onPutDown: () -> Unit,
) : SensorEventListener {
    private val sensors by lazy { context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager }
    private val down = PutDown()
    private var on = false

    fun start() {
        on = isOn(context)
        waitAsChosen()
        sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    /** The wait may just have been changed in Settings. */
    fun waitAsChosen() {
        down.still = PutDownAfter.of(context).millis
        down.reset()
    }

    fun stop() {
        sensors?.unregisterListener(this)
    }

    fun touched() = down.touched(SystemClock.elapsedRealtime())

    fun turn(on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ON, on).apply()
        this.on = on
        down.reset()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!on || busy()) return down.reset()
        val v = event.values
        if (down.moved(v[0], v[1], v[2], SystemClock.elapsedRealtime(), slow())) onPutDown()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        private const val PREFS = "settings"
        private const val ON = "pd"

        /** On unless turned off. */
        fun isOn(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ON, true)
    }
}
