package app.pocketcalc.disguise

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.pocketcalc.R

/**
 * Each disguise is an `<activity-alias>` in the manifest with its own icon and label.
 * Exactly one is enabled; switching changes the launcher icon without reinstalling.
 */
enum class Disguise(private val aliasName: String, @StringRes val label: Int, @DrawableRes val statusIcon: Int, @DrawableRes val icon: Int) {
    CALCULATOR("Calculator", R.string.disguise_calculator, R.drawable.ic_stat_calculator, R.mipmap.ic_calculator),
    NOTES("Notes", R.string.disguise_notes, R.drawable.ic_stat_notes, R.mipmap.ic_notes),
    SATELLA("Satella", R.string.disguise_satella, R.drawable.ic_stat_satella, R.mipmap.ic_satella);

    fun component(context: Context) = ComponentName(context.packageName, "$NAMESPACE.$aliasName")

    companion object {
        private const val NAMESPACE = "app.pocketcalc"
        private val DEFAULT = CALCULATOR

        fun current(context: Context): Disguise {
            val pm = context.packageManager
            return entries.firstOrNull { pm.getComponentEnabledSetting(it.component(context)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED }
                ?: DEFAULT
        }

        /** Some launchers (Vivo's included) take a few seconds to show the new icon. */
        fun switchTo(context: Context, target: Disguise) {
            val pm = context.packageManager
            // Enable the new alias first so there is never a moment with no launcher entry.
            pm.setComponentEnabledSetting(target.component(context), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            for (other in entries) {
                if (other != target) {
                    pm.setComponentEnabledSetting(other.component(context), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                }
            }
        }
    }
}
