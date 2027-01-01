package com.pondok.pengawasan

import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import com.pondok.pengawasan.ui.LoadingDots
import com.pondok.pengawasan.ui.Group
import com.pondok.pengawasan.ui.Symbol
import com.pondok.pengawasan.santri.Alarms
import com.pondok.pengawasan.ui.Mascot
import com.pondok.pengawasan.ui.AppTheme
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import com.pondok.pengawasan.ui.NeoField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.data.PinManager
import com.pondok.pengawasan.data.RulesStore
import com.pondok.pengawasan.santri.BlockerService
import com.pondok.pengawasan.santri.GuardService
import com.pondok.pengawasan.santri.Intruder
import com.pondok.pengawasan.santri.SantriAdminScreen
import com.pondok.pengawasan.santri.SantriHomeScreen
import com.pondok.pengawasan.santri.SiteVpnService
import com.pondok.pengawasan.santri.Sync
import com.pondok.pengawasan.ustadz.AlertWorker
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.EventLog
import com.pondok.pengawasan.data.Rules
import com.pondok.pengawasan.ustadz.DeviceDetailScreen
import com.pondok.pengawasan.ustadz.DeviceListScreen
import com.pondok.pengawasan.ustadz.LoginScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Screen { PILIH_MODE, BUAT_PIN, SANTRI, MASUK_PIN, ADMIN, USTADZ }

class MainActivity : ComponentActivity() {
    private lateinit var rules: RulesStore
    private lateinit var pins: PinManager
    private var screen by mutableStateOf(Screen.PILIH_MODE)
    private var protectionOn by mutableStateOf(false)
    private var api by mutableStateOf<ApiClient?>(null)
    private var openDevice by mutableStateOf<Int?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rules = RulesStore(this)
        pins = PinManager(this)
        screen = startScreen()

        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding()) { Content() }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        protectionOn = BlockerService.isEnabled(this)
        rules.endSetup() // sudah kembali dari Pengaturan atau dialog izin
        if (rules.mode == RulesStore.MODE_SANTRI) {
            BlockerService.showNotification(this)
            GuardService.start(this)
            SiteVpnService.sync(this)
        }
        GuardService.hideFromRecents(this)
    }

    override fun onStop() {
        super.onStop()
        // Keluar dari aplikasi = menu ustadz terkunci lagi.
        if (screen == Screen.ADMIN || screen == Screen.MASUK_PIN) screen = Screen.SANTRI
    }

    private fun startScreen() = when (rules.mode) {
        RulesStore.MODE_SANTRI -> Screen.SANTRI
        RulesStore.MODE_USTADZ -> Screen.USTADZ
        else -> Screen.PILIH_MODE
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (rules.mode == RulesStore.MODE_SANTRI) BlockerService.showNotification(this)
    }

    @Composable
    private fun Content() {
        when (screen) {
            Screen.PILIH_MODE -> ModeScreen(
                onSantri = { screen = Screen.BUAT_PIN },
                onUstadz = {
                    rules.mode = RulesStore.MODE_USTADZ
                    screen = Screen.USTADZ
                },
            )

            Screen.BUAT_PIN -> CreatePinScreen(
                onBack = { screen = Screen.PILIH_MODE },
                onCreated = {
                    rules.mode = RulesStore.MODE_SANTRI
                    screen = Screen.ADMIN
                    askNotificationPermission()
                    GuardService.start(this)
                    GuardService.hideFromRecents(this)
                    BlockerService.showNotification(this)
                },
            )

            Screen.SANTRI -> SantriHomeScreen(protectionOn) { screen = Screen.MASUK_PIN }

            Screen.MASUK_PIN -> EnterPinScreen(
                onBack = { screen = Screen.SANTRI },
                onCorrect = { screen = Screen.ADMIN },
            )

            Screen.ADMIN -> SantriAdminScreen(
                protectionOn = protectionOn,
                onClose = { screen = Screen.SANTRI },
                onResetMode = {
                    rules.mode = null
                    rules.disconnect()
                    rules.rules = Rules()
                    rules.resume()
                    EventLog.clear(this)
                    Sync.cancel(this)
                    GuardService.stop(this)
                    GuardService.hideFromRecents(this)
                    SiteVpnService.sync(this)
                    Alarms.update(this)
                    BlockerService.hideNotification(this)
                    screen = Screen.PILIH_MODE
                },
            )

            Screen.USTADZ -> UstadzPanel()
        }
    }

    @Composable
    private fun UstadzPanel() {
        val client = api
        val device = openDevice
        when {
            client == null -> LoginScreen(
                onLoggedIn = { api = it },
                onChangeMode = {
                    AlertWorker.disable(this)
                    rules.mode = null
                    screen = Screen.PILIH_MODE
                },
            )

            device == null -> DeviceListScreen(
                api = client,
                onOpen = { openDevice = it },
                onLogout = {
                    api = null
                    lifecycleScope.launch(Dispatchers.IO) { runCatching { client.logout() } }
                },
            )

            else -> DeviceDetailScreen(client, device) { openDevice = null }
        }
    }

    @Composable
    private fun ModeScreen(onSantri: () -> Unit, onUstadz: () -> Unit) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Mascot(120.dp, Modifier.align(Alignment.CenterHorizontally))
            Group("HP ini dipakai siapa?", Neo.Blue) {
                NeoButton(onClick = onSantri, modifier = Modifier.fillMaxWidth()) { Text("HP Santri") }
                NeoButton(color = Neo.Purple, onClick = onUstadz, modifier = Modifier.fillMaxWidth()) { Text("Ustadz") }
            }
        }
    }

    @Composable
    private fun CreatePinScreen(onBack: () -> Unit, onCreated: () -> Unit) {
        var first by remember { mutableStateOf("") }
        var second by remember { mutableStateOf("") }
        var message by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        BackHandler(onBack = onBack)

        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            NeoButton(compact = true, color = Neo.Purple, onClick = onBack) {
                Symbol(R.drawable.ic_back)
                Text("Kembali")
            }
            Mascot(80.dp, Modifier.align(Alignment.CenterHorizontally))
            Group("Buat PIN ustadz", Neo.Blue) {
                Text("Diisi oleh ustadz, 6-8 angka. Jangan diberitahukan ke santri.")
                PinField("PIN", first) { first = it }
                PinField("Ulangi PIN", second) { second = it }
                if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
                NeoButton(
                    enabled = !busy,
                    onClick = {
                        when {
                            !PinManager.isValid(first) -> message = "PIN harus 6-8 angka"
                            first != second -> message = "PIN tidak sama"
                            else -> {
                                busy = true
                                scope.launch {
                                    withContext(Dispatchers.Default) { pins.setPin(first) }
                                    onCreated()
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { if (busy) LoadingDots() else Text("Simpan") }
            }
        }
    }

    @Composable
    private fun EnterPinScreen(onBack: () -> Unit, onCorrect: () -> Unit) {
        var pin by remember { mutableStateOf("") }
        var message by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        // Foto hanya bisa diambil kalau kamera diizinkan dan HP tersambung ke server.
        val camera = remember { Intruder.canTake(this@MainActivity) }
        BackHandler(onBack = onBack)

        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            NeoButton(compact = true, color = Neo.Purple, onClick = onBack) {
                Symbol(R.drawable.ic_back)
                Text("Kembali")
            }
            Mascot(80.dp, Modifier.align(Alignment.CenterHorizontally))
            Group("Masukkan PIN ustadz", Neo.Blue) {
                if (camera) {
                    Text(
                        "PERINGATAN: kalau PIN salah 2 kali, kamera depan memotret kamu dan fotonya dikirim ke ustadz.",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                PinField("PIN", pin) { pin = it }
                if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
                NeoButton(
                    enabled = !busy && pin.isNotEmpty(),
                    onClick = {
                        busy = true
                        scope.launch {
                            val result = withContext(Dispatchers.Default) { pins.verify(pin) }
                            busy = false
                            pin = ""
                            when (result) {
                                PinManager.Result.Benar -> onCorrect()
                                is PinManager.Result.Salah -> {
                                    message = "PIN salah. Sisa percobaan: ${result.sisaPercobaan}"
                                    // Sisa 3 atau 1 berarti sudah salah 2 atau 4 kali.
                                    if (camera && result.sisaPercobaan % 2 == 1 && result.sisaPercobaan < 4) {
                                        Intruder.take(this@MainActivity, "Menu Ustadz") { taken ->
                                            if (taken) message += ". Fotomu sudah diambil dan dikirim ke ustadz."
                                        }
                                    }
                                }
                                is PinManager.Result.Terkunci -> message = "Terlalu banyak salah. Coba lagi ${result.detik} detik lagi."
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { if (busy) LoadingDots() else Text("Masuk") }
            }
        }
    }

    @Composable
    private fun PinField(label: String, value: String, onChange: (String) -> Unit) {
        NeoField(
            value = value,
            onValueChange = { new -> onChange(new.filter { it in '0'..'9' }.take(8)) },
            label = { Text(label) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
