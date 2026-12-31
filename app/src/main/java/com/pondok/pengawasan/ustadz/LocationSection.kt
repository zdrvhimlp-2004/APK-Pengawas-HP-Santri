package com.pondok.pengawasan.ustadz

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.objects
import com.pondok.pengawasan.ui.MapPoint
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import com.pondok.pengawasan.ui.LoadingDots
import com.pondok.pengawasan.ui.NeoCard
import com.pondok.pengawasan.ui.NeoLink
import com.pondok.pengawasan.ui.PhoneMap
import com.pondok.pengawasan.ui.Section
import com.pondok.pengawasan.ui.Symbol
import com.pondok.pengawasan.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private fun openMaps(context: Context, lat: Double, lng: Double) {
    val url = "https://www.google.com/maps?q=$lat,$lng"
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

private fun ownerOrName(device: JSONObject) = device.optString("owner").ifEmpty { device.getString("name") }

private fun pointOf(title: String, spot: JSONObject, online: Boolean = true) =
    MapPoint(title, formatTime(spot.getLong("time")), spot.getDouble("lat"), spot.getDouble("lng"), online = online)

/** Peta satu HP, perbarui lokasi, dan pelacakan langsung tiap 10 detik. */
@Composable
fun LocationSection(api: ApiClient, deviceId: Int, info: JSONObject) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var place by remember { mutableStateOf(info) }
    var message by remember { mutableStateOf("") }
    var refresh by remember { mutableStateOf(0) }
    val spot = place.optJSONObject("location")
    val left = place.optLong("trackLeft")
    val waiting = place.optBoolean("trackWaiting")
    val tracking = left > 0 || waiting

    LaunchedEffect(deviceId, refresh) {
        while (true) {
            runCatching { withContext(Dispatchers.IO) { api.place(deviceId) } }.onSuccess {
                if (place.optBoolean("locating") && !it.optBoolean("locating")) message = "HP sudah menjawab permintaan lokasi."
                place = it
            }
            delay(5_000)
        }
    }

    fun run(done: String, action: () -> Unit) {
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { action() } }
                .onSuccess {
                    message = done
                    refresh++
                }
                .onFailure { message = "Gagal: ${it.message}" }
        }
    }

    Section("Lokasi", Neo.Yellow) {
        if (spot == null) {
            Text("Belum ada lokasi. Cek izin lokasi di HP santri.")
        } else {
            val shape = RoundedCornerShape(14.dp)
            PhoneMap(listOf(pointOf(ownerOrName(info), spot)),
                Modifier.fillMaxWidth().height(300.dp).clip(shape).border(3.dp, Neo.Ink, shape),
                onOpen = { openMaps(context, it.lat, it.lng) })
            Text("Akurasi sekitar ${spot.getInt("accuracy")} m, pada ${formatTime(spot.getLong("time"))}")
            NeoLink("Buka di Google Maps") { openMaps(context, spot.getDouble("lat"), spot.getDouble("lng")) }
        }
        val locating = place.optBoolean("locating")
        NeoButton(modifier = Modifier.fillMaxWidth(), color = Neo.Green, enabled = !locating, onClick = {
            run("Meminta lokasi baru, sekitar 1 menit.") { api.locate(deviceId) }
        }) { Text(if (locating) "Menunggu HP..." else "Perbarui lokasi sekarang") }
        NeoButton(modifier = Modifier.fillMaxWidth(), color = Neo.Orange, onClick = {
            run(if (tracking) "Pelacakan dihentikan." else "") { api.track(deviceId, !tracking) }
        }) { Text(if (tracking) "Hentikan pelacakan langsung" else "Lacak langsung 10 menit (tiap 10 detik)") }
        if (left > 0) Text("Pelacakan langsung berjalan, sisa ${(left + 59_999) / 60_000} menit.")
        else if (waiting) {
            Text("Menunggu HP menerima perintah: sekitar 1 menit kalau layarnya menyala, bisa 15 menit atau lebih kalau layarnya mati.")
        }
        if (tracking && !info.isNull("pausedUntil")) {
            Text("HP ini sedang dinonaktifkan, jadi tidak mengirim lokasi. Aktifkan lagi dulu.",
                color = MaterialTheme.colorScheme.error)
        }
        if (message.isNotEmpty()) Text(message)
    }
}

/** Letak semua HP dalam satu peta, diperbarui tiap 10 detik. */
@Composable
fun AllPhonesDialog(api: ApiClient, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var devices by remember { mutableStateOf<List<JSONObject>?>(null) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (true) {
            runCatching { withContext(Dispatchers.IO) { api.locations() } }
                .onSuccess {
                    devices = it
                    message = if (it.isEmpty()) "Belum ada HP yang mengirim lokasi." else ""
                }
                .onFailure { message = "Gagal: ${it.message}" }
            delay(10_000)
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // 95% layar: judul dan tombol tutup di atas, sisanya peta. Tidak ada yang digulung.
        NeoCard(Modifier.fillMaxWidth(0.95f).fillMaxHeight(0.95f)) {
            Row(Modifier.fillMaxWidth().background(Neo.Blue).padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("Letak semua HP", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                NeoButton(compact = true, color = Neo.Pink, onClick = onDismiss) { Symbol(R.drawable.ic_close, Modifier) }
            }
            Box(Modifier.fillMaxWidth().height(3.dp).background(Neo.Ink))
            if (message.isNotEmpty()) Text(message, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            if (devices == null && message.isEmpty()) LoadingDots(Modifier.padding(start = 16.dp))
            val list = devices.orEmpty()
            PhoneMap(
                list.map {
                    val title = listOf(it.optString("owner"), it.getString("name")).filter { t -> t.isNotEmpty() }.joinToString(" - ")
                    pointOf(title, it.getJSONObject("location"), it.optBoolean("online"))
                },
                Modifier.fillMaxWidth().weight(1f), many = true, onOpen = { openMaps(context, it.lat, it.lng) },
            )
        }
    }
}
