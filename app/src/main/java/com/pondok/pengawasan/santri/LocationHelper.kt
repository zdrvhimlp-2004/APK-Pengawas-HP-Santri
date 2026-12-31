package com.pondok.pengawasan.santri

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Lokasi HP santri. Keberadaannya disebutkan di notifikasi dan layar utama santri. */
object LocationHelper {
    private const val FRESH_MS = 5 * 60_000L // ambil posisi baru paling sering tiap 5 menit

    fun hasPermission(context: Context) =
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackgroundPermission(context: Context) = hasPermission(context) && (
        Build.VERSION.SDK_INT < 29 ||
            context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        )

    /** Memblokir sampai 15 detik: jangan panggil dari thread utama. */
    fun current(context: Context, force: Boolean = false): JSONObject? {
        if (!hasPermission(context)) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        val location = runCatching { find(context, manager, force) }.getOrNull() ?: return null
        return toJson(location)
    }

    fun toJson(location: Location): JSONObject =
        JSONObject()
            .put("lat", location.latitude)
            .put("lng", location.longitude)
            .put("accuracy", location.accuracy.toDouble())
            .put("time", location.time)

    @SuppressLint("MissingPermission")
    private fun find(context: Context, manager: LocationManager, force: Boolean): Location? {
        val last = manager.getProviders(true)
            .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
        if (!force && last != null && System.currentTimeMillis() - last.time < FRESH_MS) return last

        // Jaringan lebih cepat dan bisa di dalam ruangan; GPS sebagai cadangan.
        val provider = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .firstOrNull { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
            ?: return last
        val done = CountDownLatch(1)
        var found: Location? = null
        if (Build.VERSION.SDK_INT >= 30) {
            val cancel = CancellationSignal()
            manager.getCurrentLocation(provider, cancel, { it.run() }) {
                found = it
                done.countDown()
            }
            if (!done.await(15, TimeUnit.SECONDS)) cancel.cancel()
        } else {
            val listener = LocationListener {
                found = it
                done.countDown()
            }
            @Suppress("DEPRECATION")
            manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            done.await(15, TimeUnit.SECONDS)
            manager.removeUpdates(listener)
        }
        return found ?: last
    }
}
