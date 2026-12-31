package com.pondok.pengawasan.santri

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.MainActivity
import com.pondok.pengawasan.R
import com.pondok.pengawasan.data.RulesStore
import com.pondok.pengawasan.ui.AppTheme
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import kotlinx.coroutines.delay
import java.util.concurrent.Executors

/** Menjadwalkan dan membunyikan alarm suara. Tetap jalan tanpa internet. */
object Alarms {
    private const val NOTIF_ID = 5
    private const val MAX_MS = 30 * 60_000L // "sampai dimatikan" tetap berhenti setelah 30 menit
    private const val LATE_MS = 10 * 60_000L // terlambat lebih dari ini (HP mati): dilewati

    private val player = Executors.newSingleThreadExecutor()

    /** Alarm yang sedang berbunyi, atau null. */
    @Volatile
    var playing: VoiceAlarm? = null
        private set

    fun stop() {
        playing = null
    }

    /** Bunyikan yang sudah waktunya, lalu pasang alarm berikutnya. Aman dipanggil berkali-kali. */
    @Synchronized
    fun update(context: Context) {
        val app = context.applicationContext
        val store = RulesStore(app)
        val manager = app.getSystemService(AlarmManager::class.java)
        val fire = PendingIntent.getBroadcast(
            app, 0, Intent(app, AlarmReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (store.mode != RulesStore.MODE_SANTRI) {
            stop()
            store.nextAlarm = 0L
            manager.cancel(fire)
            return
        }
        val rules = store.rules
        // Alarm yang sedang berbunyi dihapus atau dinonaktifkan ustadz: berhenti.
        playing?.let { if (it !in rules.alarms) stop() }

        val now = store.now()
        val planned = store.nextAlarm
        val isDue = planned in 1..(now + 1000)
        if (isDue && now - planned < LATE_MS && store.disabledRemainingMs() == 0L) {
            val due = VoiceAlarm.dueAt(rules.alarms, planned, rules.utcOffsetMinutes)
            if (due.isNotEmpty()) play(app, due)
        }

        val next = VoiceAlarm.nextOf(rules.alarms, if (isDue) maxOf(now, planned) else now, rules.utcOffsetMinutes)
        store.nextAlarm = next ?: 0L
        if (next == null) {
            manager.cancel(fire)
            return
        }
        // Jadwal memakai jam server; AlarmManager memakai jam HP.
        val at = System.currentTimeMillis() + (next - now)
        val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val exact = Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()
        runCatching {
            if (exact) manager.setAlarmClock(AlarmManager.AlarmClockInfo(at, open), fire)
            else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, fire)
        }
    }

    private fun play(app: Context, due: List<VoiceAlarm>) {
        stop() // alarm baru menggantikan alarm lama yang masih berulang
        val lock = app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pengawasan:alarm")
        lock.acquire(MAX_MS + 60_000L)
        player.execute {
            try {
                due.forEach { runCatching { ring(app, it) } }
            } finally {
                runCatching { lock.release() }
            }
        }
    }

    private fun ring(app: Context, alarm: VoiceAlarm) {
        val audio = app.getSystemService(AudioManager::class.java)
        val manager = app.getSystemService(NotificationManager::class.java)
        val store = RulesStore(app)
        val started = SystemClock.elapsedRealtime()
        val stopped = {
            playing !== alarm || SystemClock.elapsedRealtime() - started > MAX_MS || store.disabledRemainingMs() > 0
        }
        playing = alarm
        manager.createNotificationChannel(
            NotificationChannel("alarm", "Alarm suara", NotificationManager.IMPORTANCE_HIGH)
                .apply { setSound(null, null) } // suaranya dibunyikan sendiri
        )
        manager.notify(NOTIF_ID, notification(app, alarm))
        try {
            var count = 0
            while (!stopped() && (alarm.repeat == 0 || count < alarm.repeat)) {
                // Sedang menelepon: tunggu sampai selesai.
                if (audio.mode != AudioManager.MODE_NORMAL) {
                    Thread.sleep(1000)
                    continue
                }
                Messenger.loud(app) {
                    if (count == 0) Messenger.bell(app, stopped)
                    // HP tanpa mesin suara: bel saja, pesannya tetap ada di notifikasi.
                    if (!stopped() && !Messenger.speak(app, alarm.text, stopped)) Messenger.bell(app, stopped)
                }
                count++
                for (i in 1..12) if (!stopped()) Thread.sleep(250)
            }
        } finally {
            if (playing === alarm) playing = null
            manager.cancel(NOTIF_ID)
        }
    }

    private fun notification(app: Context, alarm: VoiceAlarm): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(app, 5, Intent(app, AlarmActivity::class.java), flags)
        val off = PendingIntent.getBroadcast(app, 1, Intent(app, AlarmReceiver::class.java).setAction(AlarmReceiver.STOP), flags)
        return Notification.Builder(app, "alarm")
            .setSmallIcon(R.drawable.ic_notif)
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentTitle("Alarm ${alarm.time}")
            .setContentText(alarm.text)
            .setStyle(Notification.BigTextStyle().bigText(alarm.text))
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Matikan", off).build())
            .build()
    }
}

/** Waktunya alarm, jam HP diubah, atau tombol "Matikan" di notifikasi ditekan. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == STOP) {
            Alarms.stop()
            return
        }
        GuardService.start(context)
        Alarms.update(context)
    }

    companion object {
        const val STOP = "com.pondok.pengawasan.MATIKAN_ALARM"
    }
}

/** Layar alarm dengan tombol matikan, juga di atas layar kunci. */
class AlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    var alarm by remember { mutableStateOf(Alarms.playing) }
                    LaunchedEffect(Unit) {
                        while (true) {
                            alarm = Alarms.playing
                            if (alarm == null) finish()
                            delay(300)
                        }
                    }
                    Column(
                        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text("Alarm ${alarm?.time.orEmpty()}", style = MaterialTheme.typography.headlineMedium)
                        Text(alarm?.text.orEmpty(), style = MaterialTheme.typography.bodyLarge)
                        NeoButton(color = Neo.Red, modifier = Modifier.fillMaxWidth(), onClick = {
                            Alarms.stop()
                            finish()
                        }) { Text("Matikan alarm") }
                    }
                }
            }
        }
    }
}
