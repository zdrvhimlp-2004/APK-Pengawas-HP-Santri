package com.pondok.pengawasan.ustadz

import com.pondok.pengawasan.ui.toEnd
import com.pondok.pengawasan.ui.NeoDialog
import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import com.pondok.pengawasan.ui.NeoField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Slider
import androidx.compose.ui.Alignment
import com.pondok.pengawasan.data.objects
import com.pondok.pengawasan.ui.Pager
import com.pondok.pengawasan.ui.KeepNote
import com.pondok.pengawasan.ui.Section
import kotlinx.coroutines.delay
import org.json.JSONObject
import kotlin.math.roundToInt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import com.pondok.pengawasan.ui.LoadingBar
import com.pondok.pengawasan.ui.SkeletonCards
import com.pondok.pengawasan.ui.NeoCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Form kirim bel, teks, atau rekaman suara ustadz ke HP santri. */
@Composable
fun MessageComposer(api: ApiClient, deviceId: Int, everyone: Boolean, onSent: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recorded by remember { mutableStateOf(false) }
    val file = remember { File(context.cacheDir, "rekaman.m4a") }
    var toAll by remember { mutableStateOf(false) }
    var allowReply by remember { mutableStateOf(false) }
    var must by remember { mutableStateOf(false) }
    var volume by remember { mutableStateOf(60) }
    var confirmAll by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Pair<() -> Unit, () -> Unit>?>(null) }

    fun send(action: () -> Unit, after: () -> Unit) {
        // Ke semua HP harus ditekan dua kali.
        if (toAll && !confirmAll) {
            // Ke semua HP: tanya dulu lewat popup.
            pending = action to after
            return
        }
        confirmAll = false
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { action() } }
                .onSuccess {
                    after()
                    message = "Terkirim. Sampai saat HP santri mengambilnya."
                    onSent()
                }
                .onFailure { message = "Gagal: ${it.message}" }
        }
    }

    fun stop() {
        val current = recorder ?: return
        recorder = null
        recorded = runCatching { current.stop() }.isSuccess
        current.release()
    }

    fun start() {
        @Suppress("DEPRECATION")
        val current = MediaRecorder()
        runCatching {
            current.setAudioSource(MediaRecorder.AudioSource.MIC)
            current.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            current.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            current.setAudioEncodingBitRate(64_000)
            current.setAudioSamplingRate(44_100)
            current.setMaxDuration(30_000)
            current.setOutputFile(file.absolutePath)
            current.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) stop()
            }
            current.prepare()
            current.start()
            recorder = current
            recorded = false
        }.onFailure {
            current.release()
            message = "Mikrofon tidak bisa dipakai"
        }
    }

    pending?.let { (action, after) ->
        NeoDialog("Kirim ke SEMUA HP?", "Pesan akan dikirim ke semua HP santri.", ok = "Kirim", okColor = Neo.Green,
            onDismiss = { pending = null }) {
            pending = null
            confirmAll = true
            send(action, after)
        }
    }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) start() else message = "Izin mikrofon ditolak"
    }
    DisposableEffect(Unit) {
        onDispose {
            recorder?.release()
            file.delete()
        }
    }

    val target = if (toAll) null else deviceId

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (everyone) Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(toAll, { toAll = it })
                Text("Kirim ke semua HP")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(allowReply, {
                    allowReply = it
                    if (!it) must = false
                })
                Text("Santri boleh membalas")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(must, {
                    must = it
                    if (it) allowReply = true
                })
                Text("Wajib dibalas")
            }
            Text("Wajib dibalas: HP tidak bisa dipakai sampai santri membalas. Telepon, SMS, dan darurat tetap bisa.",
                style = MaterialTheme.typography.bodySmall)
            Text("Keras suara di HP santri: " + if (volume == 0) "tanpa suara" else "$volume%")
            Slider(volume.toFloat(), { volume = it.roundToInt() }, valueRange = 0f..100f, steps = 9)
            NeoButton(enabled = volume > 0, modifier = Modifier.fillMaxWidth(), onClick = {
                send({ api.sendMessage(target, "bell", reply = allowReply, must = must, volume = volume) }) {}
            }) { Text("Bunyikan bel") }
            NeoField(text, { text = it.take(300) }, label = { Text("Teks pesan") },
                modifier = Modifier.fillMaxWidth())
            NeoButton(color = Neo.Blue, enabled = text.isNotBlank(), modifier = Modifier.fillMaxWidth(), onClick = {
                send({ api.sendMessage(target, "text", text.trim(), allowReply, must, volume) }) { text = "" }
            }) { Text(if (volume == 0) "Kirim tanpa suara" else "Kirim sebagai suara") }
            NeoButton(color = Neo.Pink, enabled = volume > 0 || recorder != null, modifier = Modifier.fillMaxWidth(), onClick = {
                when {
                    recorder != null -> stop()
                    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED -> start()
                    else -> askMic.launch(Manifest.permission.RECORD_AUDIO)
                }
            }) { Text(if (recorder != null) "Selesai merekam (maks. 30 detik)" else "Mulai rekam suara") }
            if (recorded) {
                NeoButton(color = Neo.Green, enabled = volume > 0, modifier = Modifier.fillMaxWidth(), onClick = {
                    send({ api.sendVoice(target, file, allowReply, must, volume) }) { recorded = false }
                }) { Text("Kirim rekaman") }
            }
            if (message.isNotEmpty()) Text(message)
        }
}

/** Bagian pesan di halaman satu HP: kirim, dan daftar pesan dari santri itu. */
@Composable
fun MessageSection(api: ApiClient, deviceId: Int) {
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    var replies by remember { mutableStateOf<JSONObject?>(null) }
    var page by remember { mutableStateOf(1) }
    var loading by remember { mutableStateOf(true) }
    var refresh by remember { mutableStateOf(0) }
    var deleting by remember { mutableStateOf(0L) }

    LaunchedEffect(deviceId, page, refresh) {
        loading = true
        while (true) {
            runCatching { withContext(Dispatchers.IO) { api.replies(deviceId, page) } }.onSuccess { replies = it }
            loading = false
            delay(10_000)
        }
    }
    if (deleting != 0L) {
        NeoDialog("Hapus pesan?", "Pesan atau balasan santri ini dihapus.", ok = "Hapus", onDismiss = { deleting = 0L }) {
            val id = deleting
            deleting = 0L
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { api.deleteReply(id) } }
                    .onSuccess { refresh++ }
                    .onFailure { message = "Gagal: ${it.message}" }
            }
        }
    }

    Section("Kirim pesan ke HP santri", Neo.Orange) {
        MessageComposer(api, deviceId, everyone = true) {}
    }

    Section("Pesan dari santri", Neo.Blue) {
        LoadingBar(loading && replies != null)
        if (replies == null) {
            if (loading) SkeletonCards(2) else Text("Belum bisa memuat. Dicoba lagi otomatis.")
        }
        val data = replies ?: return@Section
        data.optJSONObject("must")?.let { waiting ->
            Text("HP terkunci, menunggu balasan: ${waiting.getString("text")}")
            NeoButton(color = Neo.Green, modifier = Modifier.fillMaxWidth(), onClick = {
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { api.cancelMustReply(deviceId) } }
                        .onSuccess { refresh++ }
                        .onFailure { message = "Gagal: ${it.message}" }
                }
            }) { Text("Buka kunci tanpa balasan") }
        }
        val pager = @Composable { Pager(data.getInt("page"), data.getInt("pages")) { page = it } }
        KeepNote("Dihapus otomatis setelah ${data.optInt("keepDays", 30)} hari.")
        pager()
        val items = data.getJSONArray("replies").objects()
        if (items.isEmpty()) Text("Belum ada pesan atau balasan.")
        items.forEachIndexed { index, item ->
            val id = item.getLong("id")
            NeoCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("${(data.getInt("page") - 1) * 10 + index + 1}. ${if (item.optString("kind") == "message") "Pesan" else "Balasan"}, ${formatTime(item.getLong("time"))}",
                        style = MaterialTheme.typography.bodySmall)
                    Text(item.getString("text"))
                    NeoButton(color = Neo.Pink, modifier = Modifier.toEnd(), onClick = { deleting = id }) { Text("Hapus") }
                }
            }
        }
        pager()
        if (message.isNotEmpty()) Text(message)
    }
}
