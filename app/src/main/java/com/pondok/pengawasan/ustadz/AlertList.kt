package com.pondok.pengawasan.ustadz

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.objects
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import com.pondok.pengawasan.ui.LoadingBar
import com.pondok.pengawasan.ui.SkeletonCards
import com.pondok.pengawasan.ui.Group
import com.pondok.pengawasan.ui.ButtonBox
import com.pondok.pengawasan.ui.FilterBox
import com.pondok.pengawasan.ui.KeepNote
import com.pondok.pengawasan.ui.NeoCard
import com.pondok.pengawasan.ui.NeoDialog
import com.pondok.pengawasan.ui.Pager
import com.pondok.pengawasan.ui.SearchField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Daftar peringatan, per halaman dari server. */
@Composable
fun AlertList(api: ApiClient, onFloating: (FloatingAction?) -> Unit) {
    var query by remember { mutableStateOf("") }
    var page by remember { mutableStateOf(1) }
    var result by remember { mutableStateOf<JSONObject?>(null) }
    var message by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }

    var picked by remember(query) { mutableStateOf(emptySet<Long>()) }
    var confirm by remember { mutableStateOf(false) }
    var askAll by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    /** ids = null berarti semua. */
    fun delete(ids: Set<Long>?) {
        confirm = false
        askAll = false
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { api.deleteAlerts(ids) } }
                .onSuccess {
                    picked = emptySet()
                    page = 1
                    refresh++
                }
                .onFailure { message = "Gagal menghapus: ${it.message}" }
        }
    }
    if (confirm) {
        NeoDialog("Hapus yang dicentang?", "${picked.size} peringatan akan dihapus.", ok = "Hapus",
            onDismiss = { confirm = false }) { delete(picked) }
    }
    if (askAll) {
        NeoDialog("Hapus SEMUA peringatan?", "Semua peringatan dari semua HP dihapus permanen.", ok = "Hapus semua",
            typed = "HAPUS", onDismiss = { askAll = false }) { delete(null) }
    }
    DisposableEffect(picked) {
        onFloating(if (picked.isEmpty()) null else FloatingAction("Hapus yang dicentang (${picked.size})") { confirm = true })
        onDispose { onFloating(null) }
    }

    LaunchedEffect(query, page, refresh) {
        loading = true
        delay(300)
        runCatching { withContext(Dispatchers.IO) { api.alertPage(page, query) } }
            .onSuccess { result = it; message = "" }
            .onFailure { message = "Gagal memuat: ${it.message}" }
        loading = false
    }

    Group("Semua peringatan", Neo.Yellow) {
        FilterBox { SearchField(query, "Cari peringatan") { query = it; page = 1 } }
        if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
        LoadingBar(loading && result != null)
        if (loading && result == null) SkeletonCards()
        val data = result ?: return@Group
        val pager = @Composable { Pager(data.getInt("page"), data.getInt("pages")) { page = it } }
        val alerts = data.getJSONArray("alerts").objects()
        val ids = alerts.map { it.getLong("id") }.toSet()
        if (ids.isNotEmpty()) {
            ButtonBox {
                NeoButton(compact = true, modifier = Modifier.weight(1f), color = Neo.Purple, onClick = {
                    picked = if (picked.containsAll(ids)) picked - ids else picked + ids
                }) { Text("Centang semua") }
                NeoButton(compact = true, modifier = Modifier.weight(1f), color = Neo.Pink, onClick = { askAll = true }) {
                    Text("Hapus SEMUA")
                }
            }
        }
        KeepNote("Dihapus otomatis setelah ${data.optInt("keepDays", 30)} hari.")
        pager()
        if (alerts.isEmpty()) Text("Belum ada peringatan.")
        alerts.forEachIndexed { index, it ->
            NeoCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                val id = it.getLong("id")
                Checkbox(id in picked, { on -> picked = if (on) picked + id else picked - id })
                Column(Modifier.padding(end = 12.dp, top = 12.dp, bottom = 12.dp)) {
                    Text("${(data.getInt("page") - 1) * 10 + index + 1}. ${formatTime(it.getLong("time"))}", style = MaterialTheme.typography.bodySmall)
                    Text(it.getString("message"))
                }
                }
            }
        }
        pager()
    }
}
