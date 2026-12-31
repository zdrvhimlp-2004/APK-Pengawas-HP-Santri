package com.pondok.pengawasan.santri

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.R
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.RulesStore
import com.pondok.pengawasan.ui.AppTheme
import com.pondok.pengawasan.ui.Mascot
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import kotlin.concurrent.thread

/** Santri memutuskan: izinkan atau tolak. Tanpa "Izinkan", layar tidak pernah diambil. */
class CaptureActivity : ComponentActivity() {
    private var requestId = 0L
    private var kind = ""

    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            startForegroundService(
                Intent(this, CaptureService::class.java)
                    .putExtra("id", requestId)
                    .putExtra("kind", kind)
                    .putExtra("code", result.resultCode)
                    .putExtra("data", data)
            )
            finish()
        } else {
            refuse()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestId = intent.getLongExtra("id", 0)
        kind = intent.getStringExtra("kind").orEmpty()
        getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        val what = if (kind == "video") "video layar 15 detik (tanpa suara)" else "screenshot layar"

        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Mascot(120.dp)
                        Text("Ustadz meminta $what", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            "Kalau diizinkan, yang tampil di layar akan dikirim ke pondok. " +
                                "Tutup dulu hal yang pribadi. Kamu boleh menolak; penolakan tercatat."
                        )
                        NeoButton(onClick = ::allowOnce, color = Neo.Green, modifier = Modifier.fillMaxWidth()) {
                            Text("Izinkan")
                        }
                        if (kind == "shot" && canShootDirectly()) {
                            NeoButton(onClick = ::allowAlways, modifier = Modifier.fillMaxWidth()) {
                                Text("Izinkan untuk selanjutnya")
                            }
                            Text(
                                "\"Selanjutnya\" berarti screenshot berikutnya diambil tanpa bertanya lagi. " +
                                    "Kamu tetap diberi tahu, dan bisa mencabutnya di aplikasi ini.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        NeoButton(onClick = ::refuse, color = Neo.Pink, modifier = Modifier.fillMaxWidth()) {
                            Text("Tolak")
                        }
                    }
                }
            }
        }
    }

    /** Android 11+ dengan Aksesibilitas aktif: tidak perlu dialog Android tambahan. */
    private fun canShootDirectly() = Build.VERSION.SDK_INT >= 30 && BlockerService.instance != null

    private fun allowOnce() {
        val service = BlockerService.instance
        if (kind == "shot" && Build.VERSION.SDK_INT >= 30 && service != null) {
            service.screenshot(requestId, auto = false)
            finish()
        } else {
            askAndroid() // video, atau Android lama
        }
    }

    private fun allowAlways() {
        RulesStore(this).autoScreenshot = true
        allowOnce()
    }

    private fun askAndroid() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        consent.launch(
            if (Build.VERSION.SDK_INT >= 34) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                manager.createScreenCaptureIntent()
            }
        )
    }

    private fun refuse() {
        val app = applicationContext
        val id = requestId
        thread {
            val store = RulesStore(app)
            runCatching { ApiClient(store.serverUrl, store.deviceToken).refuseCapture(id, "ditolak") }
        }
        finish()
    }

    companion object {
        private const val NOTIF_ID = 3
        private const val CHANNEL = "permintaan"

        /** Tampilkan permintaan sekali saja: notifikasi, dan coba buka layarnya. */
        fun show(context: Context, id: Long, kind: String) {
            val store = RulesStore(context)
            if (store.handledRequest == id) return
            store.handledRequest = id

            val service = BlockerService.instance
            if (kind == "shot" && store.autoScreenshot && Build.VERSION.SDK_INT >= 30 && service != null) {
                service.screenshot(id, auto = true)
                return
            }

            val intent = Intent(context, CaptureActivity::class.java)
                .putExtra("id", id)
                .putExtra("kind", kind)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Permintaan ustadz", NotificationManager.IMPORTANCE_HIGH)
            )
            val open = PendingIntent.getActivity(
                context, 0, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            manager.notify(
                NOTIF_ID,
                Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notif)
                    .setContentTitle("Ustadz meminta tampilan layar")
                    .setContentText("Ketuk untuk mengizinkan atau menolak")
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .setTimeoutAfter(10 * 60_000L)
                    .build(),
            )
            runCatching { context.startActivity(intent) }
        }
    }
}
