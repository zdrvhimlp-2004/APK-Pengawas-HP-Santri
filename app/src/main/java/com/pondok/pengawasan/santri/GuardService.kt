package com.pondok.pengawasan.santri

import android.app.ActivityManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import com.pondok.pengawasan.data.RulesStore
import java.util.concurrent.Executors

/**
 * Layanan latar depan dengan notifikasi "HP ini dipantau", supaya Android tidak gampang mematikan aplikasi.
 * Kalau Aksesibilitas dimatikan, layanan ini tetap melapor sehingga ustadz cepat tahu.
 */
class GuardService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val network = Executors.newSingleThreadExecutor()

    private val tick = object : Runnable {
        override fun run() {
            BlockerService.refreshStatus(this@GuardService)
            // Kalau BlockerService hidup, dia yang sinkron; tidak perlu dobel.
            if (BlockerService.instance == null && Sync.due(this@GuardService)) {
                network.execute { Sync.run(this@GuardService) }
            }
            handler.postDelayed(this, 60_000)
        }
    }

    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (RulesStore(context).syncOnWake && !network.isShutdown) network.execute { Sync.run(context) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Hanya bisa didaftarkan dari kode, tidak lewat manifest.
        registerReceiver(screenOn, IntentFilter(Intent.ACTION_SCREEN_ON))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (RulesStore(this).mode != RulesStore.MODE_SANTRI) {
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = BlockerService.notification(this)
        // Android 12+ bisa menolak kalau dihidupkan lagi dari latar belakang: jangan sampai aplikasinya mati.
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(BlockerService.NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(BlockerService.NOTIF_ID, notification)
            }
        }
        handler.removeCallbacks(tick)
        handler.post(tick)
        Alarms.update(this)
        return START_STICKY // dihidupkan lagi oleh Android kalau sempat dimatikan
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        unregisterReceiver(screenOn)
        network.shutdown()
        super.onDestroy()
    }

    companion object {
        /** Aman dipanggil berkali-kali. Android bisa menolak kalau dipanggil dari latar belakang. */
        fun start(context: Context) {
            if (RulesStore(context).mode != RulesStore.MODE_SANTRI) return
            runCatching { context.startForegroundService(Intent(context, GuardService::class.java)) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GuardService::class.java))
        }

        /** Di HP santri, aplikasi tidak muncul di daftar "terbaru" sehingga tidak ikut tergeser. Ikon tetap ada. */
        fun hideFromRecents(context: Context) {
            val hide = RulesStore(context).mode == RulesStore.MODE_SANTRI
            context.getSystemService(ActivityManager::class.java).appTasks.forEach { it.setExcludeFromRecents(hide) }
        }
    }
}

/** Nyalakan lagi setelah HP restart atau aplikasi diperbarui. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val store = RulesStore(context)
        if (store.mode != RulesStore.MODE_SANTRI) return
        GuardService.start(context)
        SiteVpnService.sync(context)
        Alarms.update(context)
        if (store.deviceToken.isNotEmpty()) Sync.schedule(context)
    }
}
