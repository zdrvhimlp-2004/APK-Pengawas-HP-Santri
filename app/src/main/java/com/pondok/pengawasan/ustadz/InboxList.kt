package com.pondok.pengawasan.ustadz

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.objects
import com.pondok.pengawasan.ui.ButtonRow
import com.pondok.pengawasan.ui.Group
import com.pondok.pengawasan.ui.KeepNote
import com.pondok.pengawasan.ui.LoadingBar
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import com.pondok.pengawasan.ui.NeoCard
import com.pondok.pengawasan.ui.NeoDialog
import com.pondok.pengawasan.ui.Pager
import com.pondok.pengawasan.ui.SkeletonCards
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Pesan dari semua santri, dipisah belum dan sudah dijawab. Dijawab langsung di bawah pesannya. */
@Composable
fun InboxList(api: ApiClient) {
    var status by remember { mutableStateOf("belum") }
    var page by remember { mutableStateOf(1) }
    var result by remember { mutableStateOf<JSONObject?>(null) }
    var message by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var open by remember { mutableStateOf(0L) } // pesan yang sedang dijawab
    var deleting by remember { mutableStateOf(0L) }
    var refresh by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    // Saat sedang menjawab tidak disegarkan, supaya ketikan dan rekaman tidak hilang.
    LaunchedEffect(status, page, refresh, open != 0L) {
        if (open != 0L) return@LaunchedEffect
        loading = true
        while (true) {
            runCatching { withContext(Dispatchers.IO) { api.inbox(status, page) } }
                .onSuccess { result = it }
                .onFailure { message = "Gagal memuat: ${it.message}" }
            loading = false
            delay(10_000)
        }
    }
    if (deleting != 0L) {
        NeoDialog("Hapus pesan?", "Pesan santri ini dihapus.", ok = "Hapus", onDismiss = { deleting = 0L }) {
            val id = deleting
            deleting = 0L
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { api.deleteReply(id) } }
                    .onSuccess { open = 0L; refresh++ }
                    .onFailure { message = "Gagal: ${it.message}" }
            }
        }
    }

    fun choose(value: String) {
        status = value
        page = 1
        open = 0L
        result = null
    }

    val data = result
    ButtonRow {
        NeoButton(compact = true, modifier = Modifier.weight(1f), color = if (status == "belum") Neo.Pink else Neo.Yellow,
            onClick = { choose("belum") }) { Text("Belum" + (data?.let { " (${it.getInt("pending")})" } ?: "")) }
        NeoButton(compact = true, modifier = Modifier.weight(1f), color = if (status == "sudah") Neo.Pink else Neo.Yellow,
            onClick = { choose("sudah") }) { Text("Sudah" + (data?.let { " (${it.getInt("answered")})" } ?: "")) }
    }
    Group("Pesan santri", Neo.Green) {
        if (message.isNotEmpty()) Text(message)
        LoadingBar(loading && data != null)
        if (data == null) {
            if (loading) SkeletonCards(2) else Text("Belum bisa memuat. Dicoba lagi otomatis.")
            return@Group
        }
        val pager = @Composable { Pager(data.getInt("page"), data.getInt("pages")) { open = 0L; page = it } }
        KeepNote("Dihapus otomatis setelah ${data.optInt("keepDays", 30)} hari.")
        pager()
        val items = data.getJSONArray("messages").objects()
        if (items.isEmpty()) {
            Text(if (status == "belum") "Tidak ada pesan yang menunggu jawaban." else "Belum ada pesan yang dijawab.")
        }
        items.forEachIndexed { index, item ->
            val id = item.getLong("id")
            val owner = item.optString("owner")
            key(id) {
                NeoCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("${(data.getInt("page") - 1) * 10 + index + 1}. ${item.getString("name")}" +
                            (if (owner.isEmpty()) "" else " ($owner)") + ", ${formatTime(item.getLong("time"))}",
                            style = MaterialTheme.typography.bodySmall)
                        Text(item.getString("text"))
                        if (!item.isNull("answered")) {
                            Text("Dijawab ${formatTime(item.getLong("answered"))}: ${item.optString("answer")}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        ButtonRow {
                            NeoButton(compact = true, modifier = Modifier.weight(1f), color = Neo.Blue,
                                onClick = { open = if (open == id) 0L else id }) {
                                Text(if (open == id) "Tutup" else if (item.isNull("answered")) "Jawab" else "Jawab lagi")
                            }
                            NeoButton(compact = true, modifier = Modifier.weight(1f), color = Neo.Pink,
                                onClick = { deleting = id }) { Text("Hapus") }
                        }
                        if (open == id) {
                            MessageComposer(api, item.getInt("deviceId"), everyone = false) {
                                message = "Jawaban terkirim."
                                open = 0L
                                refresh++
                            }
                        }
                    }
                }
            }
        }
        pager()
    }
}
