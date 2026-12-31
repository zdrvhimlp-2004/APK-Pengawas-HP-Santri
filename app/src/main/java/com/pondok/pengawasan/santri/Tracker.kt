package com.pondok.pengawasan.santri

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.ApiException
import com.pondok.pengawasan.data.RulesStore
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Kirim lokasi tiap 10 detik selama waktu dari server. Notifikasi pantau menyebutkannya. */
object Tracker {
    private const val EVERY_MS = 10_000L
    private val running = AtomicBoolean(false)

    @Volatile
    private var until = 0L

    val active get() = running.get()

    fun start(context: Context, leftMs: Long) {
        val app = context.applicationContext
        if (leftMs <= 0 || !LocationHelper.hasPermission(app)) return
        until = SystemClock.elapsedRealtime() + leftMs
        if (!running.compareAndSet(false, true)) return
        thread(name = "lacak") {
            refreshNotification(app)
            try {
                runCatching { loop(app) }
            } finally {
                running.set(false)
                refreshNotification(app)
            }
        }
    }

    private fun refreshNotification(app: Context) {
        if (RulesStore(app).mode != RulesStore.MODE_SANTRI) return
        app.getSystemService(NotificationManager::class.java).notify(BlockerService.NOTIF_ID, BlockerService.notification(app))
    }

    @SuppressLint("MissingPermission") // sudah dicek di start()
    private fun loop(app: Context) {
        val store = RulesStore(app)
        val manager = app.getSystemService(LocationManager::class.java)
        val lock = app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pengawasan:lacak").apply { setReferenceCounted(false) }
        var best: Location? = null
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                val old = best
                // GPS lebih tepat: posisi jaringan hanya dipakai kalau GPS sudah lama diam.
                val keep = old != null && old.provider == LocationManager.GPS_PROVIDER &&
                    location.provider != LocationManager.GPS_PROVIDER &&
                    location.elapsedRealtimeNanos - old.elapsedRealtimeNanos < 30_000_000_000L
                if (!keep) best = location
            }

            // Wajib ada di Android 10 ke bawah.
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            runCatching { manager.requestLocationUpdates(provider, 5000L, 0f, listener, Looper.getMainLooper()) }
        }
        try {
            while (SystemClock.elapsedRealtime() < until) {
                lock.acquire(60_000L)
                if (store.disabledRemainingMs() > 0 || store.deviceToken.isEmpty()) return
                val body = JSONObject()
                best?.let { body.put("location", LocationHelper.toJson(it)) }
                try {
                    val left = ApiClient(store.serverUrl, store.deviceToken).track(body)
                    if (left <= 0) return // selesai atau dihentikan ustadz
                    until = SystemClock.elapsedRealtime() + left
                } catch (e: ApiException) {
                    if (e.status == 401 || e.status == 404) return
                } catch (_: java.io.IOException) {
                    // Internet putus sebentar: coba lagi di putaran berikutnya.
                }
                Thread.sleep(EVERY_MS)
            }
        } finally {
            manager.removeUpdates(listener)
            runCatching { lock.release() }
        }
    }
}
