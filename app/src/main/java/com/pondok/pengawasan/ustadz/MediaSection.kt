package com.pondok.pengawasan.ustadz

import com.pondok.pengawasan.ui.toEnd
import com.pondok.pengawasan.ui.NeoDialog
import android.graphics.BitmapFactory
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.objects
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.ButtonBox
import com.pondok.pengawasan.ui.KeepNote
import com.pondok.pengawasan.ui.NeoCard
import com.pondok.pengawasan.ui.Section
import com.pondok.pengawasan.ui.NeoButton
import com.pondok.pengawasan.ui.LoadingBar
import com.pondok.pengawasan.ui.LoadingDots
import com.pondok.pengawasan.ui.SkeletonCards
import com.pondok.pengawasan.ui.Pager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

private val STATUS = mapOf(
    "menunggu" to "Menunggu santri", "selesai" to "Diterima", "ditolak" to "Ditolak santri",
    "gagal" to "Gagal", "kedaluwarsa" to "Tidak dijawab",
)

/** Screenshot/video yang harus disetujui santri. */
@Composable
fun MediaSection(api: ApiClient, deviceId: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<JSONObject?>(null) }
    var page by remember { mutableStateOf(1) }
    var refresh by remember { mutableStateOf(0) }
    var deleting by remember { mutableStateOf(0L) }
    var message by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var opening by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf<Pair<Boolean, File>?>(null) } // (video?, file)

    LaunchedEffect(deviceId, page, refresh) {
        loading = true
        while (true) {
            runCatching { withContext(Dispatchers.IO) { api.captureRequests(deviceId, page) } }
                .onSuccess { result = it }
            loading = false
            delay(10_000)
        }
    }

    fun ask(kind: String) {
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { api.requestCapture(deviceId, kind) } }
                .onSuccess {
                    message = "Terkirim. Menunggu HP santri."
                    page = 1
                    refresh++
                }
                .onFailure { message = "Gagal: ${it.message}" }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Section("Layar", Neo.Blue) {
        Text("Santri harus mengizinkan. Video 15 detik tanpa suara. Foto salah sandi juga muncul di sini.")
        ButtonBox {
            NeoButton(compact = true, onClick = { ask("shot") }, color = Neo.Green, modifier = Modifier.weight(1f)) { Text("Screenshot") }
            NeoButton(compact = true, onClick = { ask("video") }, color = Neo.Pink, modifier = Modifier.weight(1f)) { Text("Video") }
        }
        if (message.isNotEmpty()) Text(message)

        if (opening) LoadingDots()
        shown?.let { (video, file) ->
            if (video) {
                AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            setMediaController(MediaController(ctx))
                            setVideoPath(file.absolutePath)
                            start()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().aspectRatio(9f / 16f),
                )
            } else {
                val bitmap = remember(file, file.lastModified()) { BitmapFactory.decodeFile(file.absolutePath) }
                if (bitmap != null) {
                    Image(
                        bitmap.asImageBitmap(), "Gambar",
                        Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height),
                        contentScale = ContentScale.Fit,
                    )
                }
            }
        }

        val data = result
        LoadingBar(loading && data != null)
        if (data == null) {
            if (loading) SkeletonCards() else Text("Belum bisa memuat. Dicoba lagi otomatis.")
        }
        val pager = @Composable { if (data != null) Pager(data.getInt("page"), data.getInt("pages")) { page = it } }
        if (data != null) KeepNote("Dihapus otomatis setelah 24 jam.")
        pager()
        data?.getJSONArray("requests")?.objects().orEmpty().forEachIndexed { index, item ->
            val id = item.getLong("id")
            val video = item.getString("kind") == "video"
            val label = when (item.getString("kind")) {
                "video" -> "Video"
                "photo" -> "Foto salah sandi"
                else -> "Screenshot"
            }
            NeoCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "${(page - 1) * 10 + index + 1}. ${formatTime(item.getLong("created"))}  $label: " +
                        STATUS[item.getString("status")],
                )
                Row(Modifier.toEnd(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (item.getString("status") == "selesai") {
                    NeoButton(compact = true, color = Neo.Blue, onClick = {
                        scope.launch {
                            shown = null
                            opening = true
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    File(context.cacheDir, "lihat-${item.getLong("id")}")
                                        .apply { writeBytes(api.downloadCapture(item.getLong("id"))) }
                                }
                            }.onSuccess { shown = video to it }.onFailure { message = "Gagal: ${it.message}" }
                            opening = false
                        }
                    }) { Text("Lihat") }
                }
                NeoButton(compact = true, color = Neo.Pink, onClick = { deleting = id }) {
                    Text(if (item.getString("status") == "menunggu") "Batalkan" else "Hapus")
                }
                }
            }
            }
        }
        pager()
        }
    }

    if (deleting != 0L) {
        NeoDialog("Hapus hasil ini?", "Permintaan beserta filenya dihapus.", ok = "Hapus",
            onDismiss = { deleting = 0L }) {
            val id = deleting
            deleting = 0L
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { api.deleteCapture(id) } }
                    .onSuccess {
                        shown = null
                        message = "Dihapus."
                        refresh++
                    }
                    .onFailure { message = "Gagal: ${it.message}" }
            }
        }
    }

    // File sementara dihapus saat layar ini ditutup.
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            context.cacheDir.listFiles { f -> f.name.startsWith("lihat-") }?.forEach { it.delete() }
        }
    }
}
