package com.pondok.pengawasan.santri

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Telephony
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import com.pondok.pengawasan.ui.NeoField
import androidx.compose.material3.Surface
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
import com.pondok.pengawasan.data.ApiException
import com.pondok.pengawasan.data.RulesStore
import com.pondok.pengawasan.ui.AppTheme
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import com.pondok.pengawasan.ui.toEnd
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Santri membalas pesan ustadz. Hanya teks yang diketik di sini yang dikirim.
 * Kalau pesannya wajib dibalas, layar ini muncul terus sampai dibalas; telepon, SMS, dan darurat tetap bisa dibuka.
 */
class ReplyActivity : ComponentActivity() {
    private var message by mutableStateOf("")

    /** Nomor pesan wajib balas, 0 = pesan biasa. */
    private var mustId by mutableStateOf(0L)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        read(intent)
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) { Content() }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    // onPause, bukan onStop: onStop bisa terlambat beberapa detik setelah santri pindah aplikasi.
    override fun onResume() {
        super.onResume()
        showing = true
    }

    override fun onPause() {
        super.onPause()
        showing = false
    }

    private fun read(intent: Intent) {
        val must = RulesStore(this).mustReply
        mustId = must?.getLong("id") ?: 0L
        message = must?.getString("text") ?: intent.getStringExtra("text").orEmpty()
    }

    private fun open(intent: Intent) {
        runCatching { startActivity(intent) }
            .onFailure { Toast.makeText(this, "Aplikasinya tidak ada", Toast.LENGTH_SHORT).show() }
    }

    /** null = berhasil (atau disimpan untuk dikirim nanti), selain itu pesan kesalahan. */
    private fun send(text: String): String? {
        val store = RulesStore(this)
        val id = mustId
        try {
            ApiClient(store.serverUrl, store.deviceToken).sendReply(text, id)
        } catch (e: ApiException) {
            // Sudah dibuka ustadz: jangan kunci santri terus.
            if (id == 0L || e.status !in 400..499) return "Gagal: ${e.message}"
        } catch (e: java.io.IOException) {
            if (id == 0L) return "Tidak ada internet. Coba lagi."
            store.savePendingReply(id, text) // tanpa internet pun santri tidak terkunci
        }
        if (id != 0L) store.finishMustReply(id)
        return null
    }

    @Composable
    private fun Content() {
        var reply by remember { mutableStateOf("") }
        var error by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val must = mustId != 0L
        BackHandler(enabled = must) { }
        // Ustadz bisa membuka kuncinya dari panel.
        LaunchedEffect(mustId) {
            while (must) {
                delay(1000)
                if (RulesStore(this@ReplyActivity).mustReply == null) finish()
            }
        }

        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(if (must) "Wajib dibalas" else "Balas pesan ustadz", style = MaterialTheme.typography.headlineMedium)
            if (must) Text("HP bisa dipakai lagi setelah kamu membalas pesan ustadz ini:")
            Text(message, style = MaterialTheme.typography.titleLarge)
            // Pesan tanpa suara tidak punya tombol putar.
            if (must && RulesStore(this@ReplyActivity).mustReply?.optInt("volume", 100) != 0) {
                NeoButton(color = Neo.Blue, modifier = Modifier.toEnd(), onClick = {
                    Messenger.replay(this@ReplyActivity, message)
                }) { Text("Putar lagi pesannya") }
            }
            NeoField(reply, { reply = it.take(300) }, label = { Text("Balasanmu") },
                modifier = Modifier.fillMaxWidth())
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            NeoButton(color = Neo.Green, enabled = !busy && reply.isNotBlank(), modifier = Modifier.fillMaxWidth(), onClick = {
                busy = true
                scope.launch {
                    val problem = withContext(Dispatchers.IO) { send(reply.trim()) }
                    busy = false
                    if (problem == null) {
                        Toast.makeText(this@ReplyActivity, "Balasan tersimpan dan dikirim ke ustadz", Toast.LENGTH_SHORT).show()
                        finish()
                    } else {
                        error = problem
                    }
                }
            }) { Text("Kirim") }
            if (must) {
                Text("Tetap bisa dipakai:")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NeoButton(color = Neo.Yellow, modifier = Modifier.weight(1f), onClick = {
                        open(Intent(Intent.ACTION_DIAL))
                    }) { Text("Telepon") }
                    NeoButton(color = Neo.Orange, modifier = Modifier.weight(1f), onClick = {
                        val sms = Telephony.Sms.getDefaultSmsPackage(this@ReplyActivity)
                            ?.let { packageManager.getLaunchIntentForPackage(it) }
                        open(sms ?: Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")))
                    }) { Text("SMS") }
                }
                NeoButton(color = Neo.Red, modifier = Modifier.fillMaxWidth(), onClick = {
                    open(Intent(Intent.ACTION_DIAL, Uri.parse("tel:112")))
                }) { Text("Panggilan darurat 112") }
            } else {
                NeoButton(modifier = Modifier.toEnd(), color = Neo.Purple, onClick = { finish() }) { Text("Tutup") }
            }
        }
    }

    companion object {
        /** Sedang tampil, supaya tidak dibuka berulang-ulang. */
        @Volatile
        var showing = false
            private set

        fun show(context: Context) {
            context.startActivity(Intent(context, ReplyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
