package dev.sahilkashid.crashguard.alert

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/** Newest location the app has seen, from Driving mode or the system's last known fixes. */
object LocationCache {
    @Volatile
    private var latest: Location? = null

    fun update(location: Location) {
        val current = latest
        if (current == null || location.elapsedRealtimeNanos >= current.elapsedRealtimeNanos) latest = location
    }

    @SuppressLint("MissingPermission") // checked by hasPermission()
    fun best(context: Context): Fix? {
        val candidates = mutableListOf<Location>()
        latest?.let(candidates::add)
        if (hasPermission(context)) {
            val lm = context.getSystemService(LocationManager::class.java)
            for (p in listOf(LocationManager.GPS_PROVIDER, "fused", LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
                try {
                    lm?.getLastKnownLocation(p)?.let(candidates::add)
                } catch (_: Exception) {}
            }
        }
        val newest = candidates.maxByOrNull { it.elapsedRealtimeNanos } ?: return null
        val ageMs = (SystemClock.elapsedRealtimeNanos() - newest.elapsedRealtimeNanos) / 1_000_000
        return Fix(newest.latitude, newest.longitude, if (newest.hasAccuracy()) newest.accuracy else null, ageMs.coerceAtLeast(0))
    }

    /** Asks for one fresh fix in the background so the message carries a current position. */
    @SuppressLint("MissingPermission") // checked by hasPermission()
    fun refresh(context: Context) {
        if (!hasPermission(context) || Build.VERSION.SDK_INT < 30) return
        val lm = context.getSystemService(LocationManager::class.java) ?: return
        val provider = when {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> return
        }
        try {
            lm.getCurrentLocation(provider, null, Executors.newSingleThreadExecutor()) { loc -> loc?.let(::update) }
        } catch (_: Exception) {}
    }

    private fun hasPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
}
