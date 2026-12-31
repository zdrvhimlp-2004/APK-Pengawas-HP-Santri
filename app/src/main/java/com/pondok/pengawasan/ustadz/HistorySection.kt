package com.pondok.pengawasan.ustadz

import com.pondok.pengawasan.ui.NeoDialog
import android.app.DatePickerDialog
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import com.pondok.pengawasan.ui.ButtonRow
import com.pondok.pengawasan.ui.FilterBox
import com.pondok.pengawasan.ui.KeepNote
import com.pondok.pengawasan.ui.Section
import com.pondok.pengawasan.ui.ToolBox
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.objects
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import com.pondok.pengawasan.ui.LoadingBar
import com.pondok.pengawasan.ui.SkeletonCards
import com.pondok.pengawasan.ui.NeoCard
import com.pondok.pengawasan.ui.Pager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Calendar

/** Tombol yang menempel di pojok layar. */
class FloatingAction(val label: String, val onClick: () -> Unit)

private val TYPES = mapOf(
    "app" to "Buka", "site" to "Situs", "blocked" to "DIBLOKIR", "media" to "Layar", "location" to "Lokasi", "status" to "Status",
)

private fun Calendar.label() = "%02d/%02d/%d".format(
    get(Calendar.DAY_OF_MONTH), get(Calendar.MONTH) + 1, get(Calendar.YEAR),
)

private fun pickDate(context: Context, current: Calendar?, endOfDay: Boolean, onPicked: (Calendar) -> Unit) {
    val start = current ?: Calendar.getInstance()
    DatePickerDialog(
        context,
        { _, year, month, day ->
            onPicked(Calendar.getInstance().apply {
                clear()
                set(year, month, day, if (endOfDay) 23 else 0, if (endOfDay) 59 else 0, if (endOfDay) 59 else 0)
            })
        },
        start.get(Calendar.YEAR), start.get(Calendar.MONTH), start.get(Calendar.DAY_OF_MONTH),
    ).show()
}

/** Riwayat dengan pencarian, filter tanggal, dan halaman. Disaring di server. */
@Composable
fun HistorySection(api: ApiClient, deviceId: Int, onFloating: (FloatingAction?) -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var from by remember { mutableStateOf<Calendar?>(null) }
    var to by remember { mutableStateOf<Calendar?>(null) }
    var page by remember { mutableStateOf(1) }
    var result by remember { mutableStateOf<JSONObject?>(null) }
    var message by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("") } // kosong = semua jenis
    var loading by remember { mutableStateOf(true) }
    var chooseType by remember { mutableStateOf(false) }
    var picked by remember(query, from, to, type) { mutableStateOf(emptySet<Long>()) }
    var confirm by remember { mutableStateOf(false) }
    var askAll by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    /** ids = null berarti semua. */
    fun delete(ids: Set<Long>?) {
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { api.deleteHistory(deviceId, ids) } }
                .onSuccess {
                    picked = emptySet()
                    confirm = false
                    page = 1
                    refresh++
                }
                .onFailure { message = "Gagal menghapus: ${it.message}" }
        }
    }

    LaunchedEffect(deviceId, query, from, to, type, page, refresh) {
        loading = true
        delay(300) // tunggu selesai mengetik
        runCatching {
            withContext(Dispatchers.IO) { api.history(deviceId, page, query, from?.timeInMillis, to?.timeInMillis, type) }
        }.onSuccess {
            result = it
            message = ""
        }.onFailure { message = "Gagal memuat: ${it.message}" }
        loading = false
    }

    Section("Riwayat, cari & filter", Neo.Yellow) {
        if (confirm) {
            NeoDialog("Hapus yang dicentang?", "${picked.size} catatan akan dihapus.", ok = "Hapus",
                onDismiss = { confirm = false }) { delete(picked) }
        }
        if (askAll) {
            NeoDialog("Hapus SEMUA riwayat?", "Semua riwayat HP ini dihapus permanen.", ok = "Hapus semua",
                typed = "HAPUS", onDismiss = { askAll = false }) {
                askAll = false
                delete(null)
            }
        }
        DisposableEffect(picked) {
            onFloating(
                if (picked.isEmpty()) null
                else FloatingAction(
                    "Hapus yang dicentang (${picked.size})",
                ) { confirm = true }
            )
            onDispose { onFloating(null) }
        }
        FilterBox {
            CompactSearch(query, "Cari aplikasi atau situs...") {
                query = it
                page = 1
            }
            ButtonRow {
                NeoButton(compact = true, color = Neo.Purple, modifier = Modifier.weight(1f), onClick = {
                    pickDate(context, from, false) { from = it; page = 1 }
                }) { Text(from?.label() ?: "Dari tanggal") }
                NeoButton(compact = true, color = Neo.Purple, modifier = Modifier.weight(1f), onClick = {
                    pickDate(context, to, true) { to = it; page = 1 }
                }) { Text(to?.label() ?: "Sampai tanggal") }
            }
            Box(Modifier.fillMaxWidth()) {
                NeoButton(compact = true, color = Neo.Purple, modifier = Modifier.fillMaxWidth(), onClick = { chooseType = true }) {
                    Text(TYPES[type] ?: "Semua jenis")
                }
                DropdownMenu(chooseType, { chooseType = false }, containerColor = Neo.Cream) {
                    (mapOf("" to "Semua jenis") + TYPES).forEach { (key, label) ->
                        DropdownMenuItem({ Text(label) }, onClick = {
                            type = key
                            page = 1
                            chooseType = false
                        })
                    }
                }
            }
        }
        val ids = result?.getJSONArray("items")?.objects().orEmpty().map { it.getLong("id") }.toSet()
        ToolBox("Tombol", Color(0xFFF0E6FF)) {
            NeoButton(compact = true, color = Neo.Purple, modifier = Modifier.fillMaxWidth(), onClick = {
                query = ""
                from = null
                to = null
                type = ""
                page = 1
            }) { Text("Reset filter") }
            ButtonRow {
                NeoButton(compact = true, color = Neo.Purple, enabled = ids.isNotEmpty(), modifier = Modifier.weight(1f), onClick = {
                    picked = if (picked.containsAll(ids)) picked - ids else picked + ids
                    confirm = false
                }) { Text("Centang semua") }
                NeoButton(compact = true, color = Neo.Pink, enabled = ids.isNotEmpty(), modifier = Modifier.weight(1f),
                    onClick = { askAll = true }) { Text("Hapus SEMUA") }
            }
        }
        if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)

        LoadingBar(loading && result != null)
        if (loading && result == null) SkeletonCards()
        val data = result ?: return@Section
        Text("${data.getInt("total")} catatan")
        val pager = @Composable { Pager(data.getInt("page"), data.getInt("pages")) { page = it } }
        KeepNote("Dihapus otomatis setelah ${data.optInt("keepDays", 30)} hari, atau kalau sudah lebih dari " +
            "${data.optInt("historyLimit", 2000)} catatan.")
        pager()
        data.getJSONArray("items").objects().forEachIndexed { index, it ->
            val id = it.getLong("id")
            val kind = it.getString("type")
            NeoCard(Modifier.fillMaxWidth(), color = if (kind == "blocked") Neo.Red else Neo.Cream) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(id in picked, { on ->
                        picked = if (on) picked + id else picked - id
                        confirm = false
                    })
                    Column(Modifier.padding(end = 12.dp, top = 8.dp, bottom = 8.dp)) {
                        Text("${(data.getInt("page") - 1) * 10 + index + 1}. ${TYPES[kind] ?: kind}  ${formatTime(it.getLong("time"))}", style = MaterialTheme.typography.bodySmall)
                        Text(it.getString("name"))
                    }
                }
            }
        }
        pager()
    }
}

/** Kolom pencarian yang lebih pendek dari kolom isian biasa. */
@Composable
private fun CompactSearch(value: String, hint: String, onChange: (String) -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    BasicTextField(
        value, onChange, singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = Neo.Ink),
        modifier = Modifier.fillMaxWidth().background(Neo.White, shape).border(2.dp, Neo.Ink, shape)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        decorationBox = { field ->
            Box {
                if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyMedium, color = Neo.Ink.copy(alpha = 0.6f))
                field()
            }
        },
    )
}
