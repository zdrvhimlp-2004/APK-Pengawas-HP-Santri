package com.pondok.pengawasan.santri

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.RulesStore
import java.io.File
import kotlin.concurrent.thread

/**
 * Satu foto kamera depan setelah sandi blokir salah 2 kali.
 * Hanya dipanggil dari UnlockActivity, yang sudah memberi tahu santri di layar.
 */
object Intruder {
    fun allowed(context: Context) =
        context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** Kamera diizinkan dan ada server tujuan. Dipakai juga untuk memutuskan perlu tidaknya peringatan. */
    fun canTake(context: Context) = allowed(context) && RulesStore(context).deviceToken.isNotEmpty()

    private fun folder(context: Context) = File(context.filesDir, "intruder")

    @SuppressLint("MissingPermission") // dicek lewat allowed()
    @Suppress("DEPRECATION") // createCaptureSession lama masih jalan di semua versi yang didukung
    fun take(context: Context, appName: String, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        val main = Handler(app.mainLooper)
        if (!allowed(app)) return done(false)

        val worker = HandlerThread("kamera").apply { start() }
        val handler = Handler(worker.looper)
        var camera: CameraDevice? = null
        var reader: ImageReader? = null
        val texture = SurfaceTexture(0)
        var finished = false

        fun finish(ok: Boolean) = handler.post {
            if (finished) return@post
            finished = true
            runCatching { camera?.close() }
            runCatching { reader?.close() }
            texture.release()
            worker.quitSafely()
            main.post { done(ok) }
        }

        runCatching {
            val manager = app.getSystemService(CameraManager::class.java)
            val id = manager.cameraIdList.first {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_FRONT
            }
            val info = manager.getCameraCharacteristics(id)
            val sizes = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
                .getOutputSizes(ImageFormat.JPEG)
            // Cukup sekitar 1 megapiksel.
            val size = sizes.filter { it.width <= 1280 }.maxByOrNull { it.width * it.height }
                ?: sizes.minBy { it.width * it.height }

            val output = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 1)
            reader = output
            output.setOnImageAvailableListener({ source ->
                val ok = runCatching {
                    source.acquireLatestImage().use { image ->
                        val buffer = image.planes[0].buffer
                        val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
                        save(app, appName, bytes)
                    }
                }.isSuccess
                finish(ok)
            }, handler)

            texture.setDefaultBufferSize(640, 480)
            val preview = Surface(texture)

            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    runCatching {
                        device.createCaptureSession(listOf(preview, output.surface), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                runCatching {
                                    // Pratinjau tak terlihat sebentar supaya terang-gelapnya pas.
                                    val warm = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                    warm.addTarget(preview)
                                    session.setRepeatingRequest(warm.build(), null, handler)
                                    handler.postDelayed({
                                        runCatching {
                                            val still = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                                            still.addTarget(output.surface)
                                            still.set(
                                                CaptureRequest.JPEG_ORIENTATION,
                                                info.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 270,
                                            )
                                            session.capture(still.build(), null, handler)
                                        }.onFailure { finish(false) }
                                    }, 900)
                                }.onFailure { finish(false) }
                            }

                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                finish(false)
                            }
                        }, handler)
                    }.onFailure { finish(false) }
                }

                override fun onDisconnected(device: CameraDevice) {
                    finish(false)
                }

                override fun onError(device: CameraDevice, error: Int) {
                    finish(false)
                }
            }, handler)
            handler.postDelayed({ finish(false) }, 8_000)
        }.onFailure { finish(false) }
    }

    private fun save(context: Context, appName: String, bytes: ByteArray) {
        val store = RulesStore(context)
        if (store.deviceToken.isEmpty()) return
        val dir = folder(context).apply { mkdirs() }
        // Nama file: waktu_namaaplikasi.jpg
        val safe = appName.replace(Regex("[^A-Za-z0-9 ]"), "").take(40)
        File(dir, "${store.now()}_$safe.jpg").writeBytes(bytes)
        dir.listFiles()?.sortedByDescending { it.name }?.drop(10)?.forEach { it.delete() }
        thread { send(context) }
    }

    /** Kirim foto yang tertunda (misalnya tadi tidak ada internet). Memblokir. */
    @Synchronized
    fun send(context: Context) {
        val store = RulesStore(context)
        if (store.deviceToken.isEmpty()) return
        val api = ApiClient(store.serverUrl, store.deviceToken)
        folder(context).listFiles()?.forEach { file ->
            val time = file.name.substringBefore('_').toLongOrNull() ?: 0L
            val name = file.name.substringAfter('_').removeSuffix(".jpg")
            if (runCatching { api.uploadIntruder(file, name, time) }.isSuccess) file.delete()
        }
    }
}
