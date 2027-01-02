package com.pondok.pengawasan.santri

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.pondok.pengawasan.R
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.RulesStore
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Pesan dari ustadz: bel, teks yang dibacakan, atau rekaman suara.
 * Dibunyikan lewat volume alarm supaya terdengar walau HP disenyapkan, lalu volumenya dikembalikan.
 */
object Messenger {
    private val queue = Executors.newSingleThreadExecutor()
    private val soundLock = Any()
    private val waiting = ConcurrentHashMap.newKeySet<Long>()

    private val sound = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** quiet = pengawasan sedang dinonaktifkan: notifikasi saja. */
    fun receive(context: Context, messages: List<JSONObject>, quiet: Boolean = false) {
        val app = context.applicationContext
        messages.forEach { message ->
            val id = message.getLong("id")
            if (waiting.add(id)) queue.execute {
                runCatching { play(app, id, message.getString("kind"), message.optString("text"),
                    message.optInt("reply") == 1, message.optInt("must") == 1, message.optInt("volume", 100), quiet) }
                waiting.remove(id)
            }
        }
    }

    private fun play(context: Context, id: Long, kind: String, text: String, reply: Boolean, must: Boolean, volume: Int, quiet: Boolean) {
        val audio = context.getSystemService(AudioManager::class.java)
        val store = RulesStore(context)
        val api = ApiClient(store.serverUrl, store.deviceToken)
        if (quiet) {
            // Rekaman tidak diambil dulu, supaya diputar setelah pengawasan aktif lagi.
            if (kind == "voice") return notify(context, id, "Pesan suara, diputar setelah pengawasan aktif lagi", reply)
            notify(context, id, if (kind == "text") text else "Bel", reply)
            // Wajib balas baru mengunci setelah aktif lagi (server mengirimnya di laporan berikutnya).
            api.messageDone(id)
            return
        }
        // Sedang menelepon: jangan diganggu, coba lagi di kiriman berikutnya.
        if (audio.mode != AudioManager.MODE_NORMAL) return
        val file = File(context.cacheDir, "pesan-$id")
        if (kind == "voice") file.writeBytes(api.messageFile(id))

        notify(context, id, if (kind == "text") text else if (kind == "voice") "Pesan suara" else "Bel", reply)

        val saved = savedVoice(context)
        if (must) saved.delete()
        try {
            // Volume 0 = tanpa suara: cukup notifikasinya.
            if (volume > 0) loud(context, volume) {
                when (kind) {
                    "bell" -> bell(context)
                    "voice" -> playFile(file)
                    else -> speak(context, text)
                }
            }
            if (must && kind == "voice") file.copyTo(saved, overwrite = true)
        } catch (e: Exception) {
            if (!must) throw e // wajib balas tetap berlaku walau bunyinya gagal
        } finally {
            file.delete()
        }
        val must = api.messageDone(id).optJSONObject("must") ?: return
        store.saveMustReply(must)
        BlockerService.instance?.recheck()
    }

    /** Rekaman pesan wajib balas disimpan sampai pesan wajib berikutnya, supaya bisa diputar lagi. */
    private fun savedVoice(context: Context) = File(context.filesDir, "wajib-balas")

    /** Putar lagi pesan wajib balas dari layar balasan. */
    fun replay(context: Context, text: String) {
        val app = context.applicationContext
        thread {
            runCatching {
                val volume = RulesStore(app).mustReply?.optInt("volume", 100) ?: 100
                if (volume > 0) loud(app, volume) { if (savedVoice(app).exists()) playFile(savedVoice(app)) else speak(app, text) }
            }
        }
    }

    /** Bunyikan dengan volume alarm sekian persen (alarm suara: penuh), lalu kembalikan. Bergantian: pesan dan alarm tidak bertumpuk. */
    fun loud(context: Context, percent: Int = 100, play: () -> Unit) = synchronized(soundLock) {
        val audio = context.getSystemService(AudioManager::class.java)
        val old = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        try {
            runCatching {
                val level = Math.round(audio.getStreamMaxVolume(AudioManager.STREAM_ALARM) * percent / 100f)
                audio.setStreamVolume(AudioManager.STREAM_ALARM, level.coerceAtLeast(1), 0)
            }
            play()
        } finally {
            runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, old, 0) }
        }
    }

    /** Bel sekitar 6 detik, makin lama makin keras. */
    fun bell(context: Context, stopped: () -> Boolean = { false }) {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(sound)
            player.setDataSource(context, uri)
            player.isLooping = true
            player.prepare()
            player.setVolume(0.1f, 0.1f)
            player.start()
            for (step in 1..24) {
                if (stopped()) break
                Thread.sleep(250)
                val volume = (0.1f + step * 0.06f).coerceAtMost(1f)
                player.setVolume(volume, volume)
            }
        } finally {
            player.release()
        }
    }

    private fun playFile(file: File) {
        val player = MediaPlayer()
        val done = CountDownLatch(1)
        try {
            player.setAudioAttributes(sound)
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener { done.countDown() }
            player.prepare()
            player.start()
            done.await(40, TimeUnit.SECONDS)
        } finally {
            player.release()
        }
    }

    /** Memakai suara bawaan HP. false = HP tidak punya mesin suara (santri tetap melihat notifikasinya). */
    fun speak(context: Context, text: String, stopped: () -> Boolean = { false }): Boolean {
        val ready = CountDownLatch(1)
        var status = TextToSpeech.ERROR
        val speech = TextToSpeech(context) {
            status = it
            ready.countDown()
        }
        try {
            if (!ready.await(10, TimeUnit.SECONDS) || status != TextToSpeech.SUCCESS) return false
            speech.language = Locale("id", "ID")
            speech.setAudioAttributes(sound)
            val done = CountDownLatch(1)
            speech.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) = done.countDown()

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = done.countDown()
            })
            if (speech.speak(text, TextToSpeech.QUEUE_FLUSH, null, "pesan") != TextToSpeech.SUCCESS) return false
            for (i in 1..240) if (stopped() || done.await(250, TimeUnit.MILLISECONDS)) break
            return true
        } finally {
            speech.shutdown()
        }
    }

    private fun notify(context: Context, id: Long, text: String, reply: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("pesan", "Pesan dari ustadz", NotificationManager.IMPORTANCE_HIGH)
                .apply { setSound(null, null) } // suaranya dibunyikan sendiri
        )
        val open = if (!reply) null else PendingIntent.getActivity(
            context, id.toInt(), Intent(context, ReplyActivity::class.java).putExtra("text", text),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            1000 + (id % 1000).toInt(),
            Notification.Builder(context, "pesan")
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(if (reply) "Pesan dari ustadz (ketuk untuk membalas)" else "Pesan dari ustadz")
                .setContentIntent(open)
                .setOnlyAlertOnce(true) // rekaman yang menunggu tidak berulang-ulang memberi tahu
                .setAutoCancel(true)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .build(),
        )
    }
}
