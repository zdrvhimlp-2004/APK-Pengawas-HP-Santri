package com.pondok.pengawasan.ustadz

import com.pondok.pengawasan.ui.Mascot
import com.pondok.pengawasan.ui.Pager
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.activity.compose.BackHandler
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import com.pondok.pengawasan.ui.LoadingBar
import com.pondok.pengawasan.ui.SkeletonCards
import com.pondok.pengawasan.ui.Group
import com.pondok.pengawasan.ui.ButtonRow
import com.pondok.pengawasan.R
import com.pondok.pengawasan.ui.Symbol
import com.pondok.pengawasan.ui.NeoCard
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.ApiException
import com.pondok.pengawasan.data.objects
import com.pondok.pengawasan.data.strings
import com.pondok.pengawasan.ui.FilterBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatTime(ms: Long): String = SimpleDateFormat("dd/MM HH:mm", Locale("id")).format(Date(ms))

/** Teks status dan apakah ada masalah (untuk warna merah). */
fun statusOf(device: JSONObject): Pair<String, Boolean> {
    val seen = if (device.isNull("lastSeen")) null else device.getLong("lastSeen")
    return when {
        device.optBoolean("pauseForever") -> "Dinonaktifkan sampai diaktifkan lagi" to true
        !device.isNull("pausedUntil") ->
            "Dinonaktifkan sementara sampai ${formatTime(device.getLong("pausedUntil"))}" to true
        seen == null -> "Belum pernah lapor" to true
        !device.optBoolean("online") -> "Offline sejak ${formatTime(seen)}" to true
        !device.optBoolean("accessibility") -> "Online, PERLINDUNGAN MATI" to true
        device.optBoolean("vpnWanted") && !device.optBoolean("vpn") -> "Online, VPN MATI" to true
        else -> "Online, terlindungi" to false
    }
}

@Composable
fun DeviceListScreen(api: ApiClient, onOpen: (Int) -> Unit, onLogout: () -> Unit) {
    var result by remember { mutableStateOf<JSONObject?>(null) }
    var message by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var page by remember { mutableStateOf(1) }
    var loading by remember { mutableStateOf(true) }
    var showAlerts by remember { mutableStateOf(false) }
    var showInbox by remember { mutableStateOf(false) }

    // Segarkan tiap 30 detik selama layar ini terbuka.
    LaunchedEffect(api, query, page) {
        loading = true
        delay(300) // tunggu selesai mengetik
        while (true) {
            try {
                result = withContext(Dispatchers.IO) { api.devicePage(page, query) }
                message = ""
            } catch (e: ApiException) {
                if (e.status == 401) return@LaunchedEffect onLogout()
                message = e.message.orEmpty()
            } catch (e: java.io.IOException) {
                message = "Tidak bisa menghubungi server"
            }
            loading = false
            delay(30_000)
        }
    }
    var showMap by remember { mutableStateOf(false) }
    if (showMap) AllPhonesDialog(api) { showMap = false }
    BackHandler(enabled = showAlerts || showInbox) {
        showAlerts = false
        showInbox = false
    }

    val devices = result?.getJSONArray("devices")?.objects().orEmpty()

    var fab by remember { mutableStateOf<FloatingAction?>(null) }
    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showAlerts || showInbox) item {
            NeoButton(compact = true, color = Neo.Purple, onClick = { showAlerts = false; showInbox = false }) {
                Symbol(R.drawable.ic_back)
                Text("Daftar HP")
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Mascot(48.dp, Modifier.padding(end = 8.dp))
                Text(
                    if (showAlerts) "Peringatan" else if (showInbox) "Pesan" else "Daftar HP",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (showAlerts) {
            item { AlertList(api) { fab = it } }
            return@LazyColumn
        }
        if (showInbox) {
            item { InboxList(api) }
            return@LazyColumn
        }
        item {
            ButtonRow {
                NeoButton(compact = true, modifier = Modifier.weight(1f), color = Neo.Purple, onClick = onLogout) { Text("Keluar") }
                NeoButton(compact = true, modifier = Modifier.weight(1f), color = Neo.Green, onClick = { showInbox = true }) {
                    val waiting = result?.optInt("unanswered") ?: 0
                    Text(if (waiting > 0) "Pesan ($waiting)" else "Pesan")
                }
                NeoButton(compact = true, modifier = Modifier.weight(1f), onClick = { showAlerts = true }) {
                    Symbol(R.drawable.ic_bell)
                    Text("Peringatan")
                }
            }
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
        }
        // Urutan sama dengan web: ringkasan dan peta, lalu daftar dengan pencariannya.
        val data = result
        item(key = "ringkasan") {
            Group("Ringkasan", Neo.Yellow) {
                data?.optJSONObject("stats")?.let { StatsRow(it) }
                NeoButton(compact = true, modifier = Modifier.fillMaxWidth(), color = Neo.Blue, onClick = { showMap = true }) {
                    Symbol(R.drawable.ic_map)
                    Text("Lihat semua letak HP di peta")
                }
                NotificationSwitch(api)
            }
        }
        item(key = "hp") {
            Group("HP santri", Neo.Blue) {
                FilterBox { CompactSearch(query, "Cari santri, HP, kelas, status") { query = it; page = 1 } }
                LoadingBar(loading && data != null)
                if (data == null) {
                    if (loading) SkeletonCards() else Text("Belum bisa memuat. Dicoba lagi otomatis.")
                    return@Group
                }
                val pager = @Composable { Pager(data.getInt("page"), data.getInt("pages")) { page = it } }
                pager()
                if (devices.isEmpty()) Text("Tidak ada HP.")
                devices.forEachIndexed { index, device ->
                    PhoneCard((data.getInt("page") - 1) * 10 + index + 1, device) { onOpen(device.getInt("id")) }
                }
                pager()
            }
        }
    }
    fab?.let { action ->
        NeoButton(color = Neo.Pink, onClick = action.onClick,
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) { Text(action.label) }
    }
    }
}

/** Jumlah HP: semua, aman, dan yang perlu dicek. */
@Composable
private fun StatsRow(stats: JSONObject) {
    val total = stats.getInt("total")
    val safe = stats.getInt("safe")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(Triple(total, "Total HP", Neo.Yellow), Triple(safe, "Aman", Neo.Green),
            Triple(total - safe, "Perlu dicek", Neo.Pink)).forEach { (number, label, color) ->
            NeoCard(Modifier.weight(1f), color = color) {
                Column(Modifier.fillMaxWidth().padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("$number", style = MaterialTheme.typography.headlineMedium)
                    Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun PhoneCard(number: Int, device: JSONObject, onClick: () -> Unit) {
    val (status, problem) = statusOf(device)
    NeoCard(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(12.dp)) {
            NameRow("$number. ${device.getString("name")}", status, problem)
            IdentityText(device)
            device.optString("className").takeIf { it.isNotEmpty() }?.let { Text(it) }
            val current = device.optString("currentApp")
            if (device.optBoolean("online") && current.isNotEmpty()) Text("Sedang membuka: $current")
        }
    }
}

/** Nama santri, lalu merek, model, versi Android, dan baterai. */
@Composable
fun IdentityText(device: JSONObject) {
    val owner = device.optString("owner")
    if (owner.isNotEmpty()) Text("Santri: $owner", style = MaterialTheme.typography.labelLarge)
    val info = device.optJSONObject("info") ?: return
    val parts = listOf(
        "${info.optString("brand")} ${info.optString("model")}".trim(),
        info.optString("android").let { if (it.isEmpty()) "" else "Android $it" },
        if (info.has("battery")) "baterai ${info.getInt("battery")}%" else "",
    ).filter { it.isNotEmpty() }
    if (parts.isNotEmpty()) Text(parts.joinToString(", "), style = MaterialTheme.typography.bodySmall)
    val problems = device.optJSONArray("problems").strings()
    if (device.optBoolean("online") && problems.isNotEmpty()) {
        Text("Perlu dibenahi: " + problems.joinToString("; "), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall)
    }
}

/** Nama HP dengan status kecil di sebelah kanannya. */
@Composable
fun NameRow(name: String, status: String, problem: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        NeoCard(Modifier.padding(start = 8.dp).widthIn(max = 150.dp), color = if (problem) Neo.Red else Neo.Green) {
            Text(status, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
        }
    }
}
