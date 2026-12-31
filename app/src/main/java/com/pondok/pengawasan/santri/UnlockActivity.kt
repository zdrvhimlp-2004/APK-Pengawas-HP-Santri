package com.pondok.pengawasan.santri

import com.pondok.pengawasan.ui.toEnd
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import com.pondok.pengawasan.ui.NeoField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.data.BlockCode
import com.pondok.pengawasan.data.RulesStore
import com.pondok.pengawasan.ui.AppTheme
import com.pondok.pengawasan.ui.Mascot
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Muncul di atas aplikasi terblokir kalau pondok memakai sandi angka. */
class UnlockActivity : ComponentActivity() {
    private var target by mutableStateOf("")
    private var appName by mutableStateOf("")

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

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) finish()
    }

    private fun read(intent: Intent) {
        target = intent.getStringExtra("pkg").orEmpty()
        appName = intent.getStringExtra("name").orEmpty()
    }

    private fun goHome() {
        startActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        finish()
    }

    private fun open() {
        BlockerService.unlock(target)
        packageManager.getLaunchIntentForPackage(target)?.let { startActivity(it) }
        finish()
    }

    @androidx.compose.runtime.Composable
    private fun Content() {
        val store = remember { RulesStore(this) }
        val prefs = remember { getSharedPreferences("sandi_blokir", Context.MODE_PRIVATE) }
        val camera = remember { Intruder.canTake(this) }
        var code by remember { mutableStateOf("") }
        var message by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        BackHandler { goHome() }

        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Mascot(90.dp, Modifier.align(Alignment.CenterHorizontally))
            Text("$appName diblokir pondok", style = MaterialTheme.typography.headlineSmall)
            Text("Masukkan sandi untuk membukanya selama 5 menit.")
            if (camera) {
                Text(
                    "PERINGATAN: kalau salah 2 kali, kamera depan memotret kamu dan fotonya dikirim ke ustadz.",
                    color = MaterialTheme.colorScheme.error,
                )
            }
            NeoField(
                value = code,
                onValueChange = { new -> code = new.filter { it in '0'..'9' }.take(8) },
                label = { Text("Sandi angka") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth(),
            )
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
            NeoButton(
                enabled = !busy && code.length >= 4,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    // Hitungan salah disimpan, jadi menutup layar tidak mengulang dari nol.
                    val wait = prefs.getLong("lock_until", 0L) - SystemClock.elapsedRealtime()
                    if (wait in 1..LOCK_MS) {
                        message = "Terlalu banyak salah. Tunggu ${wait / 1000 + 1} detik."
                        return@NeoButton
                    }
                    busy = true
                    scope.launch {
                        val hash = store.rules.blockHash
                        val ok = withContext(Dispatchers.Default) { BlockCode.verify(code, hash) }
                        code = ""
                        if (ok) {
                            prefs.edit().clear().apply()
                            open()
                            return@launch
                        }
                        val fails = prefs.getInt("fails", 0) + 1
                        if (fails < 2) {
                            prefs.edit().putInt("fails", fails).apply()
                            message = "Sandi salah. Sisa 1 kali."
                            busy = false
                        } else {
                            prefs.edit().putInt("fails", 0)
                                .putLong("lock_until", SystemClock.elapsedRealtime() + LOCK_MS).apply()
                            message = if (camera) "Salah 2 kali. Mengambil foto..." else "Salah 2 kali. Tunggu 1 menit."
                            Intruder.take(this@UnlockActivity, appName) { taken ->
                                if (taken) message = "Fotomu sudah diambil dan dikirim ke ustadz."
                                else if (camera) message = "Salah 2 kali. Tunggu 1 menit."
                                busy = false
                            }
                        }
                    }
                },
            ) { Text("Buka") }
            NeoButton(modifier = Modifier.toEnd(), color = Neo.Purple, onClick = { goHome() }) { Text("Kembali") }
        }
    }

    companion object {
        private const val LOCK_MS = 60_000L

        /** Sedang tampil, supaya tidak dibuka berulang-ulang. */
        @Volatile
        var showing = false
            private set

        fun show(context: Context, pkg: String, name: String) {
            context.startActivity(
                Intent(context, UnlockActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra("pkg", pkg)
                    .putExtra("name", name)
            )
        }
    }
}
