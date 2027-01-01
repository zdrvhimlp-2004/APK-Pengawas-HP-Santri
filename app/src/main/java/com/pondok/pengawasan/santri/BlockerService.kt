package com.pondok.pengawasan.santri

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.media.AudioManager
import android.view.Display
import androidx.annotation.RequiresApi
import com.pondok.pengawasan.data.ApiClient
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import com.pondok.pengawasan.MainActivity
import com.pondok.pengawasan.R
import com.pondok.pengawasan.data.EventLog
import com.pondok.pengawasan.data.RulesStore
import java.util.concurrent.Executors

/**
 * Menutup aplikasi terlarang berdasarkan nama paketnya, tanpa membaca teks di layar.
 * Juga mengambil screenshot, hanya kalau santri sudah mengizinkan.
 */
class BlockerService : AccessibilityService() {
    private lateinit var store: RulesStore
    private val handler = Handler(Looper.getMainLooper())
    private val network = Executors.newSingleThreadExecutor()

    /** Menulis catatan kejadian ke berkas, di luar main thread. Dipisah dari network supaya tidak antre sinkron. */
    private val logger = Executors.newSingleThreadExecutor()
    private var foreground = ""
    private var allowed: Set<String> = emptySet()
    private var installerSet: Set<String> = emptySet()
    private var listsLoadedAt = 0L
    private var promptedAt = 0L

    /** Aplikasi yang tampil, termasuk layar utama. Keyboard dan bilah status diabaikan. */
    private var onScreen = ""
    private var replyAskedAt = 0L

    /** Layar balasan sudah diminta tetapi belum terlihat. */
    private var replyWaiting = false
    private val replyCheck = Runnable { safely { if (!mustReply()) enforce(foreground) } }

    /** Setelah menutup aplikasi, pastikan aplikasinya benar-benar hilang dari layar. */
    private var closeTries = 0
    private val cover by lazy { BlockCover(this) }
    private val closeCheck = Runnable {
        safely {
            val pkg = onScreen
            if (closeTries < MAX_CLOSE_TRIES && getSystemService(PowerManager::class.java).isInteractive &&
                isForbidden(pkg)
            ) {
                closeTries++
                activeReason(pkg)?.let { close(pkg, it) }
            }
        }
    }

    /** Tiap 15 detik: jam terkunci bisa mulai saat aplikasi sudah terbuka. */
    private val tick = object : Runnable {
        override fun run() {
            safely { check() }
            handler.postDelayed(this, 15_000)
        }

        private fun check() {
            val screenOn = getSystemService(PowerManager::class.java).isInteractive
            refreshStatus(this@BlockerService)
            // Layar mati = izin buka dengan sandi berakhir.
            if (!screenOn) unlocked.clear()
            if (!mustReply()) enforce(foreground)
            // Jeda kirim diatur ustadz: beda untuk layar menyala dan mati.
            if (!network.isShutdown && Sync.due(this@BlockerService)) {
                network.execute { Sync.run(this@BlockerService) }
            }
        }
    }

    override fun onServiceConnected() {
        instance = this
        store = RulesStore(this)
        if (store.mode == RulesStore.MODE_SANTRI) {
            showNotification(this)
            GuardService.start(this)
            SiteVpnService.sync(this)
            if (store.deviceToken.isNotEmpty()) Sync.schedule(this)
        }
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onDestroy() {
        instance = null
        handler.removeCallbacksAndMessages(null)
        cover.hide()
        network.shutdown()
        logger.shutdown()
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    /**
     * Satu screenshot, hanya dipanggil setelah santri mengizinkan.
     * auto = izin "untuk selanjutnya": santri tetap diberi tahu setiap kali.
     */
    @RequiresApi(30)
    fun screenshot(id: Long, auto: Boolean) {
        handler.postDelayed({
            if (!getSystemService(PowerManager::class.java).isInteractive) {
                upload(id, null, auto)
                return@postDelayed
            }
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val bitmap = result.hardwareBuffer.use {
                        Bitmap.wrapHardwareBuffer(it, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    }
                    if (auto) tellSantri()
                    upload(id, bitmap, auto)
                }

                override fun onFailure(errorCode: Int) = upload(id, null, auto)
            })
        }, 1000) // tunggu popup tertutup
    }

    private fun upload(id: Long, bitmap: Bitmap?, auto: Boolean) {
        thread {
            val api = ApiClient(store.serverUrl, store.deviceToken)
            val file = File(cacheDir, "layar-$id.jpg")
            runCatching {
                val source = bitmap ?: error("Tidak ada gambar")
                val width = minOf(720, source.width)
                val small = Bitmap.createScaledBitmap(source, width, source.height * width / source.width, true)
                file.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 75, it) }
                api.uploadCapture(id, file, "image/jpeg", auto)
            }.onFailure { runCatching { api.refuseCapture(id, "gagal") } }
            file.delete()
        }
    }

    private fun tellSantri() {
        val text = "Ustadz mengambil screenshot layarmu"
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("screenshot", "Screenshot diambil", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val time = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        manager.notify(
            4,
            Notification.Builder(this, "screenshot")
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("$text ($time)")
                .setContentText("Ketuk untuk mencabut izin otomatis")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        safely { handle(event) }
    }

    /** Satu kesalahan tidak boleh mematikan layanan: dicatat di logcat, lalu lanjut. */
    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.e("BlockerService", "Gagal memproses", e)
        }
    }

    private fun logEvent(type: String, name: String) {
        logger.execute { safely { EventLog.add(this, type, name) } }
    }

    private fun handle(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (store.mode != RulesStore.MODE_SANTRI) return

        // Android 14 mengizinkan notifikasi digeser. Kalau hilang, tampilkan lagi.
        showNotification(this)
        if (store.disabledRemainingMs() > 0) {
            // Diingat di HP saja (tidak dicatat), supaya langsung ditutup saat pengawasan aktif lagi.
            if (pkg in homePackages(this)) foreground = ""
            else if (packageManager.getLaunchIntentForPackage(pkg) != null) foreground = pkg
            store.currentApp = ""
            return
        }
        trackForeground(pkg)
        if (pkg != "android" && pkg != "com.android.systemui" && pkg !in keyboards()) onScreen = pkg
        closeTries = 0
        // Layar sandi sudah tampil: buka penutupnya segera. Selain itu, beri waktu membaca alasannya.
        if (onScreen == packageName) cover.hideAfter(0) else if (!isForbidden(onScreen)) cover.hideAfter(1200)
        if (!mustReply()) enforce(pkg)
    }

    private fun keyboards() = getSystemService(InputMethodManager::class.java)
        ?.enabledInputMethodList?.map { it.packageName }.orEmpty()

    /** Dipanggil dari thread lain setelah aturan baru atau pesan wajib balas masuk. */
    fun recheck() {
        handler.post(replyCheck)
    }

    /**
     * Pesan wajib balas belum dijawab: layar balasan menutupi aplikasi lain.
     * Telepon, SMS, darurat, jam, dan aplikasi ini sendiri tetap bisa dibuka. true = HP sedang terkunci.
     */
    private fun mustReply(): Boolean {
        if (store.mode != RulesStore.MODE_SANTRI || store.mustReply == null) return false
        if (store.pauseRemainingMs() > 0 || store.disabledRemainingMs() > 0) return false
        if (store.setupAllowed() && isSetupScreen(onScreen)) return false
        refreshLists()
        val atHome = onScreen in homePackages(this)
        if (onScreen in allowed && !atHome) {
            if (ReplyActivity.showing) store.popupHeld = false
            replyWaiting = false
            return false
        }
        if (getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL) return false // sedang menelepon
        if (!getSystemService(PowerManager::class.java).isInteractive) return true
        val now = SystemClock.elapsedRealtime()
        handler.removeCallbacks(replyCheck)
        if (ReplyActivity.showing) {
            replyWaiting = false
            store.popupHeld = false
        } else if (now - replyAskedAt >= 1500) {
            // Sebagian HP (Xiaomi, Oppo, Vivo) menahan layar balasan: tutup aplikasinya lewat layar utama.
            if (replyWaiting) store.popupHeld = true
            if (replyWaiting && !atHome) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                Toast.makeText(this, "Balas pesan ustadz dulu di aplikasi Pengawasan Santri", Toast.LENGTH_LONG).show()
            }
            replyAskedAt = now
            replyWaiting = true
            runCatching { ReplyActivity.show(this) }
        }
        handler.postDelayed(replyCheck, 1600) // pastikan layarnya benar-benar muncul
        return true
    }

    /** Catat nama aplikasi yang dibuka. Keyboard, bilah status, dll. diabaikan. */
    private fun trackForeground(pkg: String) {
        val label = appLabel(pkg)
        if (label != null) {
            if (pkg != foreground) logEvent("app", label)
            foreground = pkg
            store.currentApp = label
        } else if (pkg in homePackages(this)) {
            foreground = ""
            store.currentApp = ""
        }
    }

    private fun appLabel(pkg: String): String? {
        if (packageManager.getLaunchIntentForPackage(pkg) == null) return null
        return runCatching {
            packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
        }.getOrNull()
    }

    /** Alasan aplikasi ini harus ditutup sekarang. null = boleh, termasuk saat dijeda atau dinonaktifkan. */
    private fun activeReason(pkg: String): String? {
        if (
            pkg.isEmpty() || store.mode != RulesStore.MODE_SANTRI || store.pauseRemainingMs() > 0 ||
            store.disabledRemainingMs() > 0
        ) return null
        return blockReason(pkg)
    }

    /** Terlarang, dan tidak sedang dibuka atau ditutupi dengan layar sandi. */
    private fun isForbidden(pkg: String) = activeReason(pkg) != null && !UnlockActivity.showing &&
        (store.rules.blockHash.isEmpty() || (unlocked[pkg] ?: 0L) <= SystemClock.elapsedRealtime())

    /** Tutupi dulu, kembali ke layar utama, lalu periksa lagi: sebagian HP mengabaikan perintah pertama. */
    private fun close(pkg: String, message: String) {
        if (!cover.show(message)) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        if (!performGlobalAction(GLOBAL_ACTION_HOME)) {
            runCatching {
                startActivity(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        if (onScreen == pkg) {
            handler.removeCallbacks(closeCheck)
            handler.postDelayed(closeCheck, 800)
        }
    }

    private fun enforce(pkg: String) {
        val message = activeReason(pkg) ?: return
        val withCode = store.rules.blockHash.isNotEmpty()
        if (withCode) {
            val now = SystemClock.elapsedRealtime()
            if ((unlocked[pkg] ?: 0L) > now) return
            if (UnlockActivity.showing || now - promptedAt < 1500) {
                // Layar sandi baru saja ditutup atau diminta: jangan tunggu putaran 15 detik.
                handler.removeCallbacks(closeCheck)
                handler.postDelayed(closeCheck, 1600)
                return
            }
            promptedAt = now
        }
        foreground = ""
        store.currentApp = ""
        logEvent("blocked", appLabel(pkg) ?: pkg)
        if (withCode) {
            cover.show("Membuka layar sandi...")
            runCatching { UnlockActivity.show(this, pkg, appLabel(pkg) ?: "Aplikasi ini") }
            // Layar sandi ditahan HP: aplikasinya tetap harus tertutup.
            handler.postDelayed({
                safely {
                    if (UnlockActivity.showing) {
                        store.popupHeld = false
                        cover.hide()
                    } else if (onScreen == pkg && (unlocked[pkg] ?: 0L) <= SystemClock.elapsedRealtime()) {
                        store.popupHeld = true
                        close(pkg, message)
                    }
                }
            }, 1500)
        } else {
            close(pkg, message)
        }
    }

    /** null = boleh dibuka. */
    private fun blockReason(pkg: String): String? {
        refreshLists()
        if (pkg in allowed) return null
        if (store.setupAllowed() && isSetupScreen(pkg)) return null

        val rules = store.rules
        val blocked = "Aplikasi ini diblokir oleh pondok"
        if (rules.blockInstallers && pkg in installerSet) return blocked
        if (rules.blockSettings && pkg in SETTINGS_APPS) return blocked
        if (pkg in rules.blockedApps) return blocked

        // Jam terkunci: semua aplikasi berikon ditutup. Jendela sistem tanpa ikon dibiarkan.
        val schedule = store.activeSchedule() ?: return null
        if (pkg in rules.lockAllowedApps) return null
        val isApp = packageManager.getLaunchIntentForPackage(pkg) != null || pkg in installerSet
        return if (isApp) "Jam terkunci: ${schedule.name} (sampai ${schedule.end})" else null
    }

    private fun refreshLists() {
        val now = SystemClock.elapsedRealtime()
        if (listsLoadedAt != 0L && now - listsLoadedAt < 60_000) return
        listsLoadedAt = now
        allowed = alwaysAllowed(this)
        installerSet = installers(this)
    }

    companion object {
        /** Layanan yang sedang berjalan, atau null kalau Aksesibilitas mati. */
        @Volatile
        var instance: BlockerService? = null
            private set

        /** Aplikasi yang dibuka dengan sandi: paket -> berlaku sampai (elapsedRealtime). */
        private val unlocked = java.util.concurrent.ConcurrentHashMap<String, Long>()

        fun unlock(pkg: String) {
            unlocked[pkg] = SystemClock.elapsedRealtime() + 5 * 60_000L
        }

        const val SETTINGS_PACKAGE = "com.android.settings"

        /** Pengaturan dan aplikasi "keamanan" bawaan merek HP, yang bisa mematikan izin atau menghentikan aplikasi ini. */
        private val SETTINGS_APPS = setOf(
            SETTINGS_PACKAGE,
            "com.samsung.accessibility",
            "com.samsung.android.lool",
            "com.samsung.android.sm",
            "com.miui.securitycenter",
            "com.miui.powerkeeper",
            "com.coloros.safecenter",
            "com.coloros.phonemanager",
            "com.oplus.battery",
            "com.oplus.safecenter",
            "com.vivo.permissionmanager",
            "com.vivo.abe",
            "com.iqoo.secure",
            "com.huawei.systemmanager",
            "com.hihonor.systemmanager",
            "com.transsion.phonemaster",
        )
        private const val MAX_CLOSE_TRIES = 3

        /** Pengaturan dan dialog izin Android (di Android 8-9 dialognya milik pemasang paket). */
        private fun isSetupScreen(pkg: String) = pkg in SETTINGS_APPS || pkg.endsWith(".packageinstaller") ||
            pkg.endsWith(".permissioncontroller") || pkg == "com.android.vpndialogs"

        private const val CHANNEL_ID = "pantau"
        const val NOTIF_ID = 1

        /** Layar utama (launcher). Pengaturan punya "FallbackHome", jangan dianggap launcher. */
        fun homePackages(context: Context): List<String> {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val pm = context.packageManager
            val current = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            // Aplikasi pasangan sendiri yang mengaku launcher tidak ikut kebal blokir, kecuali memang sedang dipakai.
            return pm.queryIntentActivities(home, 0)
                .filter {
                    it.activityInfo.packageName == current ||
                        it.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0
                }
                .map { it.activityInfo.packageName }
                .filter { it != SETTINGS_PACKAGE }
        }

        /** Telepon, SMS, darurat, layar utama, keyboard, dan aplikasi ini tidak pernah diblokir. */
        fun alwaysAllowed(context: Context): Set<String> {
            val pm = context.packageManager
            val set = mutableSetOf(
                context.packageName,
                "android",
                "com.android.systemui",
                "com.android.phone",
                "com.android.dialer",
                "com.google.android.dialer",
                "com.samsung.android.dialer",
                "com.android.incallui",
                "com.samsung.android.incallui",
                "com.android.server.telecom",
                "com.android.contacts",
                "com.android.mms",
                "com.google.android.apps.messaging",
                "com.samsung.android.messaging",
                "com.android.emergency",
                "com.google.android.apps.safetyhub",
                "com.android.cellbroadcastreceiver",
                "com.google.android.cellbroadcastreceiver",
                // Jam/alarm, supaya alarm subuh bisa dimatikan.
                "com.android.deskclock",
                "com.google.android.deskclock",
                "com.sec.android.app.clockpackage",
            )
            context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage?.let(set::add)
            Telephony.Sms.getDefaultSmsPackage(context)?.let(set::add)
            pm.resolveActivity(Intent(Intent.ACTION_DIAL), 0)?.activityInfo?.packageName?.let(set::add)
            set.addAll(homePackages(context))
            context.getSystemService(InputMethodManager::class.java)
                ?.enabledInputMethodList?.forEach { set.add(it.packageName) }
            return set
        }

        /** Play Store dan pemasang APK dari berbagai merek HP. */
        fun installers(context: Context): Set<String> {
            val set = mutableSetOf(
                "com.android.vending",
                "com.android.packageinstaller",
                "com.google.android.packageinstaller",
                "com.samsung.android.packageinstaller",
                "com.miui.packageinstaller",
                "com.miui.global.packageinstaller",
                "com.sec.android.app.samsungapps",
                "com.xiaomi.mipicks",
                "com.heytap.market",
                "com.oppo.market",
                "com.bbk.appstore",
                "com.vivo.appstore",
                "com.transsion.phoenix",
            )
            val apk = Intent(Intent.ACTION_VIEW).setDataAndType(
                Uri.parse("content://contoh/app.apk"),
                "application/vnd.android.package-archive",
            )
            context.packageManager.resolveActivity(apk, 0)?.activityInfo?.packageName
                ?.takeIf { it != "android" }
                ?.let(set::add)
            return set
        }

        /** Izin menyala DAN layanannya benar-benar jalan. Sebagian HP mematikan layanan walau izinnya tetap terlihat aktif. */
        fun isEnabled(context: Context): Boolean {
            val list = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val me = ComponentName(context, BlockerService::class.java)
            if (list.split(':').none { ComponentName.unflattenFromString(it) == me }) return false
            // Aplikasi baru saja hidup: beri waktu Android menyambungkan layanannya.
            val age = SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()
            return instance != null || age < 20_000
        }

        private var shownDisabled = false

        /** Saat dinonaktifkan/diaktifkan lagi: ganti tulisan notifikasi dan nyala-matikan VPN. */
        fun refreshStatus(context: Context) {
            val store = RulesStore(context)
            if (store.mode != RulesStore.MODE_SANTRI) return
            val disabled = store.disabledRemainingMs() > 0
            if (disabled == shownDisabled) return
            shownDisabled = disabled
            context.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(context))
            SiteVpnService.sync(context)
        }

        fun notification(context: Context): Notification {
            val disabled = RulesStore(context).disabledRemainingMs() > 0
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Status pengawasan", NotificationManager.IMPORTANCE_LOW)
            )
            val open = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
            return Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(if (disabled) "Pengawasan dinonaktifkan sementara" else "HP ini dipantau")
                .setContentText(
                    if (disabled) "Sementara tidak ada data yang dikirim"
                    else if (Tracker.active) "Lokasi sedang dikirim langsung tiap 10 detik"
                    else "Aktivitas dan lokasi HP dikirim ke pondok"
                )
                .setContentIntent(open)
                .setOngoing(true)
                .build()
        }

        fun showNotification(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.activeNotifications.any { it.id == NOTIF_ID }) return
            manager.notify(NOTIF_ID, notification(context))
        }

        fun hideNotification(context: Context) {
            context.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        }
    }
}
