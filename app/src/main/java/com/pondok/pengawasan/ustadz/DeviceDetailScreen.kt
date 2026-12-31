package com.pondok.pengawasan.ustadz

import com.pondok.pengawasan.ui.toEnd
import com.pondok.pengawasan.ui.NeoDialog
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import com.pondok.pengawasan.ui.LoadingBar
import com.pondok.pengawasan.ui.SkeletonCards
import com.pondok.pengawasan.ui.NeoCard
import com.pondok.pengawasan.ui.ButtonRow
import com.pondok.pengawasan.R
import com.pondok.pengawasan.ui.OpenSection
import com.pondok.pengawasan.ui.Symbol
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import com.pondok.pengawasan.ui.Section
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import com.pondok.pengawasan.ui.NeoField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.Rules
import com.pondok.pengawasan.data.objects
import com.pondok.pengawasan.santri.AppItem
import com.pondok.pengawasan.ui.RulesEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.Executors

/** Satu antrean untuk semua penyimpanan: urutannya terjaga dan tetap jalan walau layar ditutup. */
private val saver = Executors.newSingleThreadExecutor()


@Composable
fun DeviceDetailScreen(api: ApiClient, deviceId: Int, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var device by remember { mutableStateOf<JSONObject?>(null) }
    var rules by remember { mutableStateOf<Rules?>(null) }
    var message by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf("aturan") }
    var fab by remember { mutableStateOf<FloatingAction?>(null) }
    var pending by remember { mutableStateOf(0) }
    var saveStatus by remember { mutableStateOf("Perubahan tersimpan otomatis.") }
    var saveFailed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var confirmDelete by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    BackHandler(onBack = onBack)
    LaunchedEffect(deviceId) { OpenSection.title = "" }

    LaunchedEffect(deviceId, reload) {
        loading = true
        runCatching {
            withContext(Dispatchers.IO) { api.device(deviceId) }
        }.onSuccess { detail ->
            device = detail
            // Jangan timpa perubahan yang belum tersimpan.
            if (pending == 0 && !saveFailed) rules = Rules.fromJson(detail.getJSONObject("rules"))
            message = ""
        }.onFailure { message = "Gagal memuat: ${it.message}" }
        loading = false
    }

    /** Jalankan panggilan server, lalu tampilkan hasilnya. */
    fun run(block: () -> Unit, onDone: () -> Unit) {
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(block) }
            busy = false
            result.onSuccess { onDone() }.onFailure { message = "Gagal: ${it.message}" }
        }
    }

    fun save(value: Rules) {
        rules = value
        pending++
        saveStatus = "Menyimpan..."
        saver.execute {
            val result = runCatching { api.saveRules(deviceId, value) }
            Handler(Looper.getMainLooper()).post {
                pending--
                saveFailed = result.isFailure
                saveStatus = result.fold(
                    { if (pending == 0) "Tersimpan." else "Menyimpan..." },
                    { "BELUM tersimpan: ${it.message}" },
                )
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            NeoButton(compact = true, color = Neo.Purple, onClick = onBack) { Symbol(R.drawable.ic_back); Text("Daftar HP") }
            NeoButton(compact = true, color = Neo.Blue, onClick = { reload++ }) { Text("Segarkan") }
        }
        if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)

        LoadingBar((loading || busy) && device != null)
        if (loading && device == null) SkeletonCards(4)
        val info = device ?: return@Column
        val (status, problem) = statusOf(info)
        NeoCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                NameRow(info.getString("name"), status, problem)
                IdentityText(info)
                val current = info.optString("currentApp")
                if (current.isNotEmpty()) Text("Terakhir membuka: $current")
            }
        }

        // Tab 2 x 2 seperti di web.
        listOf(listOf("aturan" to "Aturan", "riwayat" to "Riwayat"), listOf("layar" to "Layar & Lokasi", "lain" to "Lainnya"))
            .forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (key, label) ->
                        NeoButton(color = if (tab == key) Neo.Ink else Neo.White, modifier = Modifier.weight(1f),
                            onClick = { tab = key }) { Text(label) }
                    }
                }
            }

        if (tab == "lain") {
            Section("Nonaktifkan sementara", Neo.Pink) {
                if (info.optBoolean("pauseWaiting")) Text("Menunggu HP santri menerima perintah...")
                listOf(listOf("30 menit" to 30, "1 jam" to 60), listOf("3 jam" to 180, "12 jam" to 720),
                    listOf("Sampai diaktifkan lagi" to -1), listOf("Aktifkan lagi" to 0)).forEach { pair ->
                    ButtonRow {
                        pair.forEach { (label, minutes) ->
                            NeoButton(compact = true, color = if (minutes == 0) Neo.Green else Neo.Purple, enabled = !busy,
                                modifier = Modifier.weight(1f), onClick = {
                                    run({ api.pause(deviceId, minutes) }) { reload++ }
                                }) { Text(label) }
                        }
                    }
                }
            }
            Section("Identitas HP", Neo.Blue) {
                var name by remember(info) { mutableStateOf(info.getString("name")) }
                var owner by remember(info) { mutableStateOf(info.optString("owner")) }
                IdentityText(info)
                if (!info.isNull("code")) Text("Kode HP: ${info.getString("code")}")
                NeoField(owner, { owner = it.take(60) }, label = { Text("Nama santri") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                NeoField(name, { name = it.take(60) }, label = { Text("Nama HP") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                NeoButton(color = Neo.Green, enabled = !busy && name.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                    onClick = { run({ api.setIdentity(deviceId, name.trim(), owner.trim()) }) { reload++ } },
                ) { Text("Simpan identitas") }
            }
            Section("Kelas & salin aturan", Neo.Orange) { ClassSection(api, deviceId, info) }
            Section("Hapus HP", Neo.Red) {
                Text("Riwayat, screenshot, dan aturannya ikut terhapus.")
                NeoButton(compact = true, color = Neo.Red, enabled = !busy, onClick = { confirmDelete = true },
                    modifier = Modifier.fillMaxWidth()) { Text("Hapus HP ini") }
            }
        } else if (tab == "layar") {
            LocationSection(api, deviceId, info)
            MediaSection(api, deviceId)
            MessageSection(api, deviceId)
        } else if (tab == "riwayat") {
            HistorySection(api, deviceId) { fab = it }
        } else {
            val apps = info.getJSONArray("apps").objects()
                .map { AppItem(it.getString("label"), it.getString("package")) }
            NeoCard(Modifier.fillMaxWidth(), color = if (saveFailed) Neo.Red else Neo.Cream) {
                Text("$saveStatus HP santri mengambil aturan baru sekitar 1 menit saat layarnya menyala.",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
            }
            if (saveFailed) NeoButton(modifier = Modifier.toEnd(), onClick = { rules?.let { save(it) } }) { Text("Coba simpan lagi") }
            rules?.let { value -> RulesEditor(value, apps) { save(it) } }
        }

        if (confirmDelete) {
            val name = info.getString("name")
            NeoDialog("Hapus HP ini?", "Riwayat, screenshot, dan aturannya ikut terhapus. Tidak bisa dibatalkan.",
                ok = "Ya, hapus", typed = name, onDismiss = { confirmDelete = false }) {
                confirmDelete = false
                run({ api.deleteDevice(deviceId) }, onBack)
            }
        }
    }
    // Tombol melayang, misalnya "Hapus yang dicentang".
    fab?.let { action ->
        NeoButton(color = Neo.Pink, onClick = action.onClick,
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) { Text(action.label) }
    }
    }
}

/** Kelas HP, dan salin aturan HP ini ke HP lain. */
@Composable
private fun ClassSection(api: ApiClient, deviceId: Int, info: JSONObject) {
    var className by remember(deviceId) { mutableStateOf(info.optString("className")) }
    var message by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }

    // Lewat antrean simpan, supaya aturan terbaru sudah tersimpan sebelum disalin.
    fun queue(action: () -> String) {
        message = "Memproses..."
        saver.execute {
            val result = runCatching(action)
            Handler(Looper.getMainLooper()).post {
                message = result.getOrElse { "Gagal: ${it.message}" }
            }
        }
    }

    fun apply(target: String) {
        val name = className.trim()
        queue {
            api.setClass(deviceId, name)
            "Aturan disalin ke ${api.applyRules(deviceId, target)} HP."
        }
    }

    if (confirm.isNotEmpty()) {
        val target = confirm
        val label = if (target == "all") "SEMUA HP" else "semua HP di kelas ${className.trim()}"
        NeoDialog("Salin aturan?", "Aturan HP ini akan MENIMPA aturan $label.", ok = "Salin", okColor = Neo.Blue,
            onDismiss = { confirm = "" }) {
            confirm = ""
            apply(target)
        }
    }

    NeoField(
        className, { className = it.take(30) }, label = { Text("Kelas HP ini") },
        singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
    )
    NeoButton(color = Neo.Green, modifier = Modifier.fillMaxWidth(), onClick = {
        val name = className.trim()
        queue {
            api.setClass(deviceId, name)
            "Kelas disimpan."
        }
    }) { Text("Simpan kelas") }
    NeoButton(color = Neo.Blue, modifier = Modifier.fillMaxWidth(), onClick = { confirm = "class" }) {
        Text("Salin aturan ke sekelas")
    }
    NeoButton(color = Neo.Pink, modifier = Modifier.fillMaxWidth(), onClick = { confirm = "all" }) {
        Text("Salin aturan ke semua HP")
    }
    if (message.isNotEmpty()) Text(message)
}
