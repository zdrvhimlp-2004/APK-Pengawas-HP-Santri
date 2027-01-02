package com.pondok.pengawasan.santri

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import com.pondok.pengawasan.data.objects
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.ApiException
import com.pondok.pengawasan.data.EventLog
import com.pondok.pengawasan.data.Rules
import com.pondok.pengawasan.data.RulesStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Kirim laporan ke server sekaligus ambil aturan terbaru. */
object Sync {
    @Volatile
    private var attemptedAt = 0L

    /** Sudah waktunya kirim lagi, sesuai jeda layar menyala/mati? */
    fun due(context: Context): Boolean {
        val store = RulesStore(context)
        val screenOn = context.getSystemService(PowerManager::class.java).isInteractive
        val minutes = if (screenOn) store.syncOnMinutes else store.syncOffMinutes
        // Kelonggaran 30 detik supaya tidak meleset satu putaran.
        return attemptedAt == 0L || SystemClock.elapsedRealtime() - attemptedAt >= minutes * 60_000L - 30_000L
    }

    /** Memblokir: jangan panggil dari thread utama. */
    @Synchronized
    fun run(context: Context): Boolean {
        val app = context.applicationContext
        val store = RulesStore(app)
        if (store.mode != RulesStore.MODE_SANTRI || store.deviceToken.isEmpty()) return false

        attemptedAt = SystemClock.elapsedRealtime()

        Outbox.flush(app) // pesan yang ditulis santri sendiri tetap dikirim walau pengawasan dinonaktifkan

        // Dinonaktifkan: hanya lapor "masih nonaktif" (tanpa data apa pun) supaya perintah admin bisa diterima.
        val disabled = store.disabledRemainingMs()
        if (disabled > 0) {
            return runCatching {
                val reply = ApiClient(store.serverUrl, store.deviceToken).report(
                    JSONObject().put("paused", if (disabled == Long.MAX_VALUE) -1L else disabled)
                        .put("accessibility", BlockerService.isEnabled(app)).put("cmdId", store.pauseCmdId)
                )
                store.saveServerTime(reply.getLong("serverTime"))
                store.lastSync = System.currentTimeMillis()
                // Selama nonaktif pesan ustadz hanya muncul sebagai notifikasi, tanpa dibacakan.
                reply.optJSONArray("messages")?.let { Messenger.receive(app, it.objects(), quiet = true) }
                applySettings(app, store, reply)
            }.isSuccess
        }

        return runCatching {
            sendPendingReply(store)
            val lines = EventLog.peek(app)
            val screenOn = app.getSystemService(PowerManager::class.java).isInteractive
            val body = JSONObject()
                .put("accessibility", BlockerService.isEnabled(app))
                .put("vpn", SiteVpnService.running)
                .put("currentApp", if (screenOn) store.currentApp else "")
                .put("cmdId", store.pauseCmdId)
                .put("hwid", PhoneInfo.id(app))
                .put("info", PhoneInfo.details(app))
                .put("events", JSONArray(lines.mapNotNull { runCatching { JSONObject(it) }.getOrNull() }))

            LocationHelper.current(app)?.let { body.put("location", it) }

            val apps = JSONArray(
                InstalledApps.load(app).take(600).map {
                    JSONObject().put("package", it.packageName).put("label", it.label.take(100))
                }
            )
            val hash = apps.toString().hashCode()
            if (hash != store.sentAppsHash) body.put("apps", apps)

            val api = ApiClient(store.serverUrl, store.deviceToken)
            val reply = try {
                api.report(body)
            } catch (e: ApiException) {
                // Laporan ditolak server: aturan blokir terbaru tetap harus masuk.
                store.rules = api.ownRules()
                BlockerService.instance?.recheck()
                throw e
            }

            EventLog.remove(app, lines)
            Intruder.send(app)
            store.sentAppsHash = hash
            store.saveServerTime(reply.getLong("serverTime"))
            store.lastSync = System.currentTimeMillis()
            store.rules = Rules.fromJson(reply.getJSONObject("rules"))
            SiteVpnService.sync(app)
            Alarms.update(app)
            store.saveMustReply(reply.optJSONObject("must"))
            BlockerService.instance?.recheck() // aturan baru berlaku untuk aplikasi yang sedang terbuka
            Tracker.start(app, reply.optLong("track"))
            reply.optJSONArray("messages")?.let { Messenger.receive(app, it.objects()) }
            if (reply.optBoolean("locate")) {
                // Ustadz meminta lokasi sekarang: ambil posisi baru, lalu lapor lagi.
                val again = JSONObject()
                    .put("accessibility", body.getBoolean("accessibility"))
                    .put("vpn", body.getBoolean("vpn"))
                    .put("currentApp", body.getString("currentApp"))
                    .put("located", true)
                LocationHelper.current(app, force = true)?.let { again.put("location", it) }
                ApiClient(store.serverUrl, store.deviceToken).report(again)
            }
            reply.optJSONObject("request")?.let { CaptureActivity.show(app, it.getLong("id"), it.getString("kind")) }
            applySettings(app, store, reply)
        }.isSuccess
    }

    /** Balasan wajib yang dibuat saat tidak ada internet. */
    private fun sendPendingReply(store: RulesStore) {
        val pending = store.pendingReply ?: return
        try {
            ApiClient(store.serverUrl, store.deviceToken).sendReply(pending.getString("text"), pending.getLong("id"))
        } catch (e: ApiException) {
            if (e.status !in 400..499) throw e // ditolak server: tidak perlu diulang terus
        }
        store.clearPendingReply()
    }

    /** Jeda kirim dan perintah nonaktif/aktif dari server. */
    private fun applySettings(app: Context, store: RulesStore, reply: JSONObject) {
        reply.optJSONObject("sync")?.let {
            store.syncOnMinutes = it.optInt("on", 1)
            store.syncOffMinutes = it.optInt("off", 15)
        }
        val command = reply.optJSONObject("pause") ?: return
        val id = command.getLong("id")
        if (id == store.pauseCmdId) return
        val duration = command.getLong("ms")
        if (duration == 0L) store.enable() else store.disable(duration)
        store.pauseCmdId = id
        BlockerService.refreshStatus(app)
        run(app) // langsung laporkan keadaan baru
    }

    /**
     * WorkManager paling cepat 15 menit dan bisa ditunda Android saat hemat baterai (Doze).
     * Saat layar menyala, BlockerService juga memanggil run() tiap 1 menit.
     * Worker ini tetap jalan walau Aksesibilitas dimatikan, jadi ustadz tahu perlindungan mati.
     */
    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<ReportWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork("laporan", ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork("laporan")
    }
}

class ReportWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        GuardService.start(applicationContext) // hidupkan lagi kalau sempat dimatikan
        // Kalau jeda layar mati lebih dari 15 menit, lewati putaran yang terlalu cepat.
        val screenOn = applicationContext.getSystemService(PowerManager::class.java).isInteractive
        if (screenOn || Sync.due(applicationContext)) Sync.run(applicationContext)
        return Result.success()
    }
}

data class AppItem(val label: String, val packageName: String)

object InstalledApps {
    /** Aplikasi yang punya ikon, kecuali yang tidak boleh diblokir. */
    fun load(context: Context): List<AppItem> {
        val pm = context.packageManager
        // Play Store, pemasang, dan Pengaturan sudah punya sakelar sendiri.
        val hidden = BlockerService.alwaysAllowed(context) +
            BlockerService.installers(context) +
            BlockerService.SETTINGS_PACKAGE
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0)
            .map {
                // Nama kosong ditolak server, dan membuat seluruh laporan gagal.
                val name = it.activityInfo.packageName
                AppItem(it.loadLabel(pm).toString().trim().ifEmpty { name }, name)
            }
            .filter { it.packageName !in hidden }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }
}
