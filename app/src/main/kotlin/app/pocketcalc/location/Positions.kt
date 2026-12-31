package app.pocketcalc.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import java.util.concurrent.Executor

/**
 * The phone's own position, from Android's location service only: no Google Play services and no
 * network lookups by this app. Everything here needs the location permission, checked each time.
 */
object Positions {
    fun allowed(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Location is switched on for the whole phone. */
    fun switchedOn(context: Context): Boolean = LocationManagerCompat.isLocationEnabled(context.getSystemService(LocationManager::class.java))

    /** The fused provider where Android has one (it mixes GPS, Wi-Fi and cell); otherwise GPS and network. */
    private fun providers(manager: LocationManager): List<String> {
        if (Build.VERSION.SDK_INT >= 31 && manager.hasProvider(LocationManager.FUSED_PROVIDER)) return listOf(LocationManager.FUSED_PROVIDER)
        val all = manager.allProviders
        return listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { it in all }
    }

    /** Starts updates every [intervalMs] (or on moving [minMeters]); returns false without permission. */
    @SuppressLint("MissingPermission")
    fun listen(context: Context, intervalMs: Long, minMeters: Float, executor: Executor, listener: LocationListenerCompat): Boolean {
        if (!allowed(context)) return false
        val manager = context.getSystemService(LocationManager::class.java)
        val request = LocationRequestCompat.Builder(intervalMs)
            .setQuality(LocationRequestCompat.QUALITY_BALANCED_POWER_ACCURACY)
            .setMinUpdateDistanceMeters(minMeters)
            .build()
        val providers = providers(manager)
        for (provider in providers) LocationManagerCompat.requestLocationUpdates(manager, provider, request, executor, listener)
        return providers.isNotEmpty()
    }

    fun stop(context: Context, listener: LocationListenerCompat) {
        LocationManagerCompat.removeUpdates(context.getSystemService(LocationManager::class.java), listener)
    }

    /** The most recent position Android already knows, without waiting for a new fix. */
    @SuppressLint("MissingPermission")
    fun lastKnown(context: Context): Location? {
        if (!allowed(context)) return null
        val manager = context.getSystemService(LocationManager::class.java)
        return manager.allProviders.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    }

    /** Battery percentage, or -1 if unknown. */
    fun battery(context: Context): Int =
        context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 } ?: -1
}
