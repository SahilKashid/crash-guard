package dev.sahilkashid.crashguard.driving

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import dev.sahilkashid.crashguard.trip.TripCoordinator
import dev.sahilkashid.crashguard.trip.TripEvent
import dev.sahilkashid.crashguard.trip.TripLog

/** The car's Bluetooth link: only the device you picked counts, and a saved "connected" is re-checked. */
object CarLink {
    /** Earbuds, watches and every other device are ignored. */
    fun isCar(pickedAddress: String, deviceAddress: String?): Boolean =
        pickedAddress.isNotBlank() && deviceAddress != null && deviceAddress.equals(pickedAddress, ignoreCase = true)

    /**
     * Trip detection's saved state says the car is connected: check with Android (audio and call profiles).
     * A missed disconnect (Bluetooth turned off, a reboot, a different car picked) would otherwise keep
     * Driving mode on for the long "car connected" grace and switch off the walking and still rules.
     */
    fun verify(context: Context, pickedAddress: String, why: String) {
        val app = context.applicationContext
        if (!TripCoordinator.current(app).carBt) return
        if (pickedAddress.isBlank()) {
            clear(app, "no car picked ($why)")
            return
        }
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) return
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        if (!adapter.isEnabled) {
            clear(app, "Bluetooth is off ($why)")
            return
        }
        val profiles = listOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP)
        var pending = profiles.size
        var seen = false
        val lock = Any()
        for (p in profiles) {
            val ok = try {
                adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                        val here = try {
                            @Suppress("MissingPermission")
                            proxy.connectedDevices.any { isCar(pickedAddress, it.address) }
                        } catch (_: SecurityException) {
                            true // can't tell: leave it
                        }
                        try { adapter.closeProfileProxy(profile, proxy) } catch (_: Exception) {}
                        done(here)
                    }

                    override fun onServiceDisconnected(profile: Int) = Unit

                    fun done(here: Boolean) {
                        val last = synchronized(lock) {
                            seen = seen || here
                            pending--
                            pending == 0
                        }
                        if (last && !seen) clear(app, "not connected any more ($why)")
                    }
                }, p)
            } catch (_: Exception) {
                false
            }
            if (!ok) return // a profile we can't query: don't guess
        }
    }

    private fun clear(app: Context, reason: String) {
        if (!TripCoordinator.current(app).carBt) return
        TripLog.log(app, "BT", "Saved state said your car was connected, but it's $reason. Fixed.")
        TripCoordinator.send(app, TripEvent.CarBluetooth(System.currentTimeMillis(), false))
    }
}
