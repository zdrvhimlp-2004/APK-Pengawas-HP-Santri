package com.pondok.pengawasan.santri

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Surface
import com.pondok.pengawasan.R
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.RulesStore
import java.io.File
import kotlin.concurrent.thread

/** Mengambil layar SATU kali setelah santri mengizinkan, lalu berhenti. */
class CaptureService : Service() {
    private var busy = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Perekaman layar", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Layar sedang diambil untuk ustadz")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(2, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(2, notification)
        }

        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("data")
        if (intent == null || data == null || busy) {
            if (!busy) stopSelf()
            return START_NOT_STICKY
        }
        busy = true
        val id = intent.getLongExtra("id", 0)
        val video = intent.getStringExtra("kind") == "video"
        val code = intent.getIntExtra("code", Activity.RESULT_CANCELED)

        thread(name = "capture") {
            val store = RulesStore(this)
            val api = ApiClient(store.serverUrl, store.deviceToken)
            val file = File(cacheDir, if (video) "layar.mp4" else "layar.jpg")
            var projection: MediaProjection? = null
            try {
                projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)!!
                projection.registerCallback(object : MediaProjection.Callback() {}, Handler(Looper.getMainLooper()))
                Thread.sleep(1000) // tunggu layar persetujuan tertutup
                if (video) record(projection!!, file) else screenshot(projection!!, file)
                projection.stop()
                projection = null
                api.uploadCapture(id, file, if (video) "video/mp4" else "image/jpeg")
            } catch (_: Exception) {
                runCatching { api.refuseCapture(id, "gagal") }
            } finally {
                runCatching { projection?.stop() }
                file.delete()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /** Lebar 720 piksel, tinggi mengikuti; keduanya kelipatan 16 supaya bisa direkam. */
    private fun size(): Pair<Int, Int> {
        val metrics = resources.displayMetrics
        val width = minOf(720, metrics.widthPixels) / 16 * 16
        val height = width * metrics.heightPixels / metrics.widthPixels / 16 * 16
        return width to height
    }

    private fun mirror(projection: MediaProjection, width: Int, height: Int, surface: Surface) =
        projection.createVirtualDisplay(
            "pengawasan", width, height, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null,
        )

    private fun screenshot(projection: MediaProjection, file: File) {
        val (width, height) = size()
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        val display = mirror(projection, width, height, reader.surface) ?: error("Layar tidak bisa diambil")
        try {
            Thread.sleep(1500)
            val image = reader.acquireLatestImage() ?: error("Tidak ada gambar")
            image.use {
                val plane = it.planes[0]
                val padded = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, height, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(plane.buffer)
                file.outputStream().use { out ->
                    Bitmap.createBitmap(padded, 0, 0, width, height).compress(Bitmap.CompressFormat.JPEG, 75, out)
                }
            }
        } finally {
            display.release()
            reader.close()
        }
    }

    private fun record(projection: MediaProjection, file: File) {
        val (width, height) = size()
        @Suppress("DEPRECATION")
        val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
        try {
            // Tanpa sumber audio: suara tidak pernah direkam.
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            recorder.setVideoSize(width, height)
            recorder.setVideoFrameRate(15)
            recorder.setVideoEncodingBitRate(1_200_000)
            recorder.setOutputFile(file.absolutePath)
            recorder.prepare()
            val display = mirror(projection, width, height, recorder.surface) ?: error("Layar tidak bisa diambil")
            try {
                recorder.start()
                Thread.sleep(15_000)
                recorder.stop()
            } finally {
                display.release()
            }
        } finally {
            recorder.release()
        }
    }

    private companion object {
        const val CHANNEL = "rekam"
    }
}
