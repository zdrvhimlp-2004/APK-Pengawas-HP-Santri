package com.pondok.pengawasan.ustadz

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.pondok.pengawasan.MainActivity
import com.pondok.pengawasan.R
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.ApiException
import com.pondok.pengawasan.data.RulesStore
import com.pondok.pengawasan.data.objects
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Di HP ustadz: cek peringatan baru tiap 15 menit (batas minimum Android). */
class AlertWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val store = RulesStore(applicationContext)
        if (store.alertToken.isEmpty()) return Result.success()
        try {
            val reply = ApiClient(store.serverUrl, store.alertToken).alerts(store.lastAlertId)
            reply.getJSONArray("alerts").objects().reversed().forEach {
                notify(it.getLong("id").toInt(), it.getString("message"))
            }
            store.lastAlertId = reply.getLong("lastId")
        } catch (e: ApiException) {
            // Token dicabut (misalnya akun direset): berhenti.
            if (e.status == 401) disable(applicationContext)
        } catch (_: Exception) {
            // Tidak ada internet: coba lagi di jadwal berikutnya.
        }
        return Result.success()
    }

    private fun notify(id: Int, message: String) {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Peringatan santri", NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            applicationContext, 0,
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(
            1000 + id,
            Notification.Builder(applicationContext, CHANNEL)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(if (FROM_SANTRI.containsMatchIn(message)) "Pesan dari santri" else "Peringatan santri")
                .setContentText(message)
                .setStyle(Notification.BigTextStyle().bigText(message))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    companion object {
        private const val CHANNEL = "peringatan"
        private val FROM_SANTRI = Regex(" (mengirim pesan|membalas): ")
        private const val WORK = "peringatan"

        /** Memblokir: panggil dari thread latar. */
        fun enable(context: Context, api: ApiClient) {
            val store = RulesStore(context)
            val lastId = api.alerts().getLong("lastId") // peringatan lama tidak diulang
            store.alertToken = api.createAlertToken()
            store.lastAlertId = lastId
            val request = PeriodicWorkRequestBuilder<AlertWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun disable(context: Context) {
            RulesStore(context).alertToken = ""
            WorkManager.getInstance(context).cancelUniqueWork(WORK)
        }
    }
}

@Composable
fun NotificationSwitch(api: ApiClient) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { RulesStore(context) }
    var on by remember { mutableStateOf(store.alertToken.isNotEmpty()) }
    var error by remember { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!it) error = "Izin notifikasi ditolak. Nyalakan di Info aplikasi."
    }

    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Notifikasi di HP ini", Modifier.weight(1f))
            Switch(checked = on, onCheckedChange = { wanted ->
                error = ""
                if (wanted && Build.VERSION.SDK_INT >= 33 &&
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            if (wanted) {
                                AlertWorker.enable(context, api)
                            } else {
                                val old = store.alertToken
                                AlertWorker.disable(context)
                                runCatching { ApiClient(store.serverUrl, old).revokeAlertToken() }
                            }
                        }
                    }
                    result.onSuccess { on = wanted }.onFailure { error = "Gagal: ${it.message}" }
                }
            })
        }
        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
    }
}
