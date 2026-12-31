/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.webaccess

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import me.zhanghai.android.files.app.wifiManager

/**
 * A Wi-Fi network of this phone, without internet, to reach it where there is no other (#46).
 * Android picks its name and password. To be used from the main thread.
 */
@RequiresApi(Build.VERSION_CODES.O)
class WebAccessHotspot(private val onChange: (State) -> Unit) {
    enum class Phase { OFF, STARTING, ON, FAILED }

    data class State(val phase: Phase = Phase.OFF, val name: String = "", val password: String? = null)

    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var isWanted = false

    @SuppressLint("MissingPermission")
    fun start() {
        if (isWanted) return
        isWanted = true
        onChange(State(Phase.STARTING))
        try {
            wifiManager.startLocalOnlyHotspot(Callback(), Handler(Looper.getMainLooper()))
        } catch (_: SecurityException) {
            // Without the permission, or with the location off.
            fail()
        } catch (_: IllegalStateException) {
            // One asked for before has not answered yet.
            fail()
        }
    }

    fun stop() {
        isWanted = false
        reservation?.close()
        reservation = null
        onChange(State())
    }

    private fun fail() {
        isWanted = false
        reservation = null
        onChange(State(Phase.FAILED))
    }

    private inner class Callback : WifiManager.LocalOnlyHotspotCallback() {
        override fun onStarted(started: WifiManager.LocalOnlyHotspotReservation) {
            if (!isWanted) {
                // Stopped while it was starting.
                started.close()
                return
            }
            reservation = started
            onChange(stateOf(started))
        }

        override fun onStopped() {
            // By Android, for example when the user turns on the phone's own hotspot.
            reservation = null
            if (!isWanted) return
            isWanted = false
            onChange(State())
        }

        override fun onFailed(reason: Int) {
            if (isWanted) fail()
        }
    }

    @Suppress("DEPRECATION")
    private fun stateOf(reservation: WifiManager.LocalOnlyHotspotReservation): State =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val configuration = reservation.softApConfiguration
            State(Phase.ON, configuration.ssid.orEmpty(), configuration.passphrase)
        } else {
            val configuration = reservation.wifiConfiguration
            State(Phase.ON, configuration?.SSID.orEmpty(), configuration?.preSharedKey)
        }
}

/** What the hotspot needs, to be asked before it is there. */
object WebAccessHotspotSupport {
    val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    /** What Android asks for: until 12 the location, although it is not used for that. */
    val permissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            // From 12 on the precise one is only granted when asked for together with the other.
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        }

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, permissions.first()) == PackageManager.PERMISSION_GRANTED

    /** Until Android 12 the location must also be on. */
    fun needsLocationOn(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
        !LocationManagerCompat.isLocationEnabled(
            context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        )
}
