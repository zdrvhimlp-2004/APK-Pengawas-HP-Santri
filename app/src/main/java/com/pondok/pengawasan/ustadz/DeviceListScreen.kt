package com.pondok.pengawasan.ustadz

import com.pondok.pengawasan.ui.toEnd
import com.pondok.pengawasan.ui.Mascot
import com.pondok.pengawasan.ui.Pager
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.activity.compose.BackHandler
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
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
import androidx.compose.foundation.lazy.itemsIndexed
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
import com.pondok.pengawasan.ui.SearchField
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
    var showAlerts by remember { mutableStateOf(false) }

    // Segarkan tiap 30 detik selama layar ini terbuka.
    LaunchedEffect(api, query, page) {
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
            delay(30_000)
        }
    }
    var showMap by remember { mutableStateOf(false) }
    if (showMap) AllPhonesDialog(api) { showMap = false }
    BackHandler(enabled = showAlerts) { showAlerts = false }

    val devices = result?.getJSONArray("devices")?.objects().orEmpty()

    var fab by remember { mutableStateOf<FloatingAction?>(null) }
    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Mascot(48.dp, Modifier.padding(end = 8.dp))
                Text(
                    if (showAlerts) "Peringatan" else "Daftar HP",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.weight(1f),
                )
                NeoButton(onClick = { showAlerts = !showAlerts }) {
                    Symbol(if (showAlerts) R.drawable.ic_back else R.drawable.ic_bell)
                    Text(if (showAlerts) "Daftar HP" else "Peringatan")
                }
            }
        }
        if (showAlerts) {
            item { AlertList(api) { fab = it } }
            return@LazyColumn
        }
        item {
            NeoButton(modifier = Modifier.toEnd(), color = Neo.Purple, onClick = onLogout) { Text("Keluar") }
            NotificationSwitch(api)
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
        }
        // Urutan sama dengan web: jumlah HP, peta, pencarian, lalu daftar.
        val data = result
        data?.optJSONObject("stats")?.let { stats ->
            item {
                val total = stats.getInt("total")
                val safe = stats.getInt("safe")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(Triple(total, "Total HP", Neo.Yellow), Triple(safe, "Aman", Neo.Green),
                        Triple(total - safe, "Perlu dicek", Neo.Pink)).forEach { (number, label, color) ->
                        NeoCard(Modifier.weight(1f), color = color) {
                            Column(Modifier.fillMaxWidth().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("$number", style = MaterialTheme.typography.headlineMedium)
                                Text(label, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
        item(key = "cari") {
            NeoButton(modifier = Modifier.fillMaxWidth(), color = Neo.Blue, onClick = { showMap = true }) {
                Symbol(R.drawable.ic_map)
                Text("Lihat semua letak HP di peta")
            }
            SearchField(query, "Cari santri, nama HP, merek, kelas, status") { query = it; page = 1 }
        }
        if (data == null) {
            item { Text("Memuat...") }
            return@LazyColumn
        }
        item { Pager(data.getInt("page"), data.getInt("pages")) { page = it } }
        if (devices.isEmpty()) item { Text("Tidak ada HP.") }
        itemsIndexed(devices, key = { _, it -> it.getInt("id") }) { index, device ->
            val (status, problem) = statusOf(device)
            NeoCard(Modifier.fillMaxWidth().clickable { onOpen(device.getInt("id")) }) {
                Column(Modifier.padding(16.dp)) {
                    NameRow("${(data.getInt("page") - 1) * 10 + index + 1}. ${device.getString("name")}", status, problem)
                    IdentityText(device)
                    device.optString("className").takeIf { it.isNotEmpty() }?.let { Text(it) }
                    val current = device.optString("currentApp")
                    if (device.optBoolean("online") && current.isNotEmpty()) Text("Sedang membuka: $current")
                }
            }
        }
        item { Pager(data.getInt("page"), data.getInt("pages")) { page = it } }
    }
    fab?.let { action ->
        NeoButton(color = Neo.Pink, onClick = action.onClick,
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) { Text(action.label) }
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
