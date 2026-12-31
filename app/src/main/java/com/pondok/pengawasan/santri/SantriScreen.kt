package com.pondok.pengawasan.santri

import com.pondok.pengawasan.ui.toEnd
import com.pondok.pengawasan.R
import com.pondok.pengawasan.ui.Symbol
import com.pondok.pengawasan.ui.NeoDialog
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import com.pondok.pengawasan.ui.NeoCard
import com.pondok.pengawasan.ui.Section
import com.pondok.pengawasan.ui.Mascot
import android.Manifest
import android.annotation.SuppressLint
import android.net.Uri
import android.os.PowerManager
import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.EventLog
import com.pondok.pengawasan.data.RulesStore
import com.pondok.pengawasan.ui.RulesEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

private fun offText(ms: Long) =
    if (ms == Long.MAX_VALUE) "sampai diaktifkan lagi" else "sisa ${(ms + 59_999) / 60_000} menit"

/** Layar yang dilihat santri. Tidak bisa mengubah apa pun tanpa PIN. */
@Composable
fun SantriHomeScreen(protectionOn: Boolean, onUstadzMenu: () -> Unit) {
    val context = LocalContext.current
    val store = remember { RulesStore(context) }
    val schedule = remember(protectionOn) { store.activeSchedule() }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Mascot(110.dp, Modifier.align(Alignment.CenterHorizontally))
        Text("HP ini dipantau", style = MaterialTheme.typography.headlineMedium)
        StatusCard(protectionOn)
        val off = store.disabledRemainingMs()
        if (off > 0) Text("Pengawasan dinonaktifkan sementara, ${offText(off)}.")
        if (schedule != null) Text("Sekarang jam terkunci: ${schedule.name}, sampai ${schedule.end}")
        Text(
            "Yang dilihat pondok: LOKASI HP ini (kalau HP dicari, dikirim tiap 10 detik), merek/model dan baterai HP, nama aplikasi yang dibuka, dan nama situs (bukan link " +
                "lengkap) kalau VPN aktif. Screenshot atau video layar hanya kalau kamu mengizinkan. " +
                "Kamera depan hanya memotret kalau sandi aplikasi terblokir atau PIN ustadz salah 2 kali (ada peringatan di layarnya). " +
                "Ketikan dan suara TIDAK direkam. Telepon, SMS, dan panggilan darurat selalu bisa dipakai."
        )
        var auto by remember { mutableStateOf(store.autoScreenshot) }
        if (auto) {
            Text("Screenshot otomatis: DIIZINKAN. Ustadz bisa mengambil layar tanpa bertanya.")
            // Sengaja tanpa PIN: ini izin milik santri.
            NeoButton(
                color = Neo.Pink,
                onClick = {
                    store.autoScreenshot = false
                    auto = false
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Cabut izin screenshot otomatis") }
        }
        NeoButton(onClick = onUstadzMenu, modifier = Modifier.fillMaxWidth()) { Text("Menu Ustadz (PIN)") }
    }
}

@Composable
private fun StatusCard(protectionOn: Boolean) {
    NeoCard(Modifier.fillMaxWidth(), color = if (protectionOn) Neo.Green else Neo.Red) {
        Text(
            if (protectionOn) "Perlindungan AKTIF" else "Perlindungan MATI. Hubungi ustadz.",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(16.dp),
        )
    }
}

/** Pengaturan di HP santri, hanya setelah PIN benar. */
@Composable
fun SantriAdminScreen(protectionOn: Boolean, onClose: () -> Unit, onResetMode: () -> Unit) {
    val context = LocalContext.current
    val store = remember { RulesStore(context) }
    var rules by remember { mutableStateOf(store.rules) }
    var connected by remember { mutableStateOf(store.deviceToken.isNotEmpty()) }
    var pauseLeft by remember { mutableLongStateOf(store.pauseRemainingMs()) }
    var vpnAllowed by remember { mutableStateOf(VpnService.prepare(context) == null) }
    var confirmReset by remember { mutableStateOf(false) }
    val apps by produceState(emptyList<AppItem>()) {
        value = withContext(Dispatchers.Default) { InstalledApps.load(context) }
    }
    val vpnConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        vpnAllowed = it.resultCode == Activity.RESULT_OK
        if (vpnAllowed) SiteVpnService.sync(context)
    }

    val power = remember { context.getSystemService(PowerManager::class.java) }
    var batteryFree by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }

    var offLeft by remember { mutableLongStateOf(store.disabledRemainingMs()) }

    /** Terapkan sekarang dan beri tahu server (kalau tidak ada internet, dicoba lagi otomatis). */
    fun applyStatus() {
        offLeft = store.disabledRemainingMs()
        BlockerService.refreshStatus(context)
        thread { Sync.run(context) }
    }

    LaunchedEffect(Unit) {
        while (true) {
            offLeft = store.disabledRemainingMs()
            pauseLeft = store.pauseRemainingMs()
            // Dicek ulang terus: status berubah setelah kembali dari Pengaturan.
            batteryFree = power.isIgnoringBatteryOptimizations(context.packageName)
            delay(1000)
        }
    }
    BackHandler(onBack = onClose)

    var locationOk by remember { mutableStateOf(LocationHelper.hasBackgroundPermission(context)) }
    val locationAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        locationOk = LocationHelper.hasBackgroundPermission(context)
    }

    var cameraOk by remember { mutableStateOf(Intruder.allowed(context)) }
    val cameraAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { cameraOk = it }

    // Status izin dicek ulang terus, karena bisa berubah setelah kembali dari Pengaturan.
    LaunchedEffect(Unit) {
        while (true) {
            locationOk = LocationHelper.hasBackgroundPermission(context)
            vpnAllowed = VpnService.prepare(context) == null
            cameraOk = Intruder.allowed(context)
            delay(1000)
        }
    }

    fun askLocation() {
        store.pause()
        // Android mewajibkan dua langkah: izin lokasi dulu, lalu "Izinkan sepanjang waktu".
        if (!LocationHelper.hasPermission(context)) {
            locationAsk.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        } else if (Build.VERSION.SDK_INT >= 29) {
            locationAsk.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
        }
    }

    fun openSettings(action: String) {
        // Jeda otomatis supaya Pengaturan tidak ikut tertutup.
        store.pause()
        runCatching { context.startActivity(Intent(action)) }
    }

    @SuppressLint("BatteryLife") // APK dipasang sendiri oleh pondok, bukan lewat Play Store
    fun askBattery() {
        store.pause()
        val intent = if (power.isIgnoringBatteryOptimizations(context.packageName)) {
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        } else {
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}"),
            )
        }
        runCatching { context.startActivity(intent) }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        NeoButton(modifier = Modifier.toEnd(), color = Neo.Purple, onClick = onClose) { Symbol(R.drawable.ic_back); Text("Kunci & kembali") }
        StatusCard(protectionOn)

        Section("Nonaktifkan sementara", if (offLeft > 0) Neo.Pink else Neo.Purple) {
            if (offLeft > 0) {
                Text("Sedang nonaktif, ${offText(offLeft)}.")
                NeoButton(color = Neo.Green, modifier = Modifier.fillMaxWidth(), onClick = {
                    store.enable()
                    applyStatus()
                }) { Text("Aktifkan lagi sekarang") }
            } else {
                Text("Blokir dan pengiriman data berhenti. Ustadz mendapat peringatan.")
                listOf("Sampai diaktifkan lagi" to -1, "30 menit" to 30, "1 jam" to 60, "3 jam" to 180,
                    "12 jam" to 720).forEach { (label, minutes) ->
                    NeoButton(color = Neo.Purple, modifier = Modifier.fillMaxWidth(), onClick = {
                        store.disable(if (minutes < 0) -1L else minutes * 60_000L)
                        applyStatus()
                    }) { Text(label) }
                }
            }
        }

        NeoButton(
            color = if (protectionOn) Neo.Green else Neo.Yellow,
            onClick = { openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) },
            modifier = Modifier.fillMaxWidth(),
        ) { if (protectionOn) Symbol(R.drawable.ic_check); Text(if (protectionOn) "Aksesibilitas sudah aktif" else "Buka pengaturan Aksesibilitas") }

        NeoButton(
            color = if (vpnAllowed) Neo.Green else Neo.Yellow,
            onClick = {
                val intent = VpnService.prepare(context)
                if (intent == null) {
                    vpnAllowed = true
                    SiteVpnService.sync(context)
                } else {
                    store.pause()
                    vpnConsent.launch(intent)
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { if (vpnAllowed) Symbol(R.drawable.ic_check); Text(if (vpnAllowed) "VPN sudah diizinkan" else "Izinkan VPN (untuk situs)") }

        NeoButton(
            color = if (batteryFree) Neo.Green else Neo.Yellow,
            onClick = { askBattery() },
            modifier = Modifier.fillMaxWidth(),
        ) { if (batteryFree) Symbol(R.drawable.ic_check); Text(if (batteryFree) "Tanpa batasan sudah aktif" else "Izinkan jalan di latar belakang") }
        if (!batteryFree) {
            Text("Baterai masih dibatasi: Android bisa menunda atau mematikan aplikasi ini.",
                style = MaterialTheme.typography.bodySmall)
        }

        NeoButton(color = Neo.Purple, 
            onClick = {
                if (pauseLeft > 0) store.resume() else store.pause()
                pauseLeft = store.pauseRemainingMs()
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                if (pauseLeft > 0) "Akhiri jeda (sisa %d:%02d)".format(pauseLeft / 60000, pauseLeft / 1000 % 60)
                else "Jeda blokir 10 menit"
            )
        }

        NeoButton(color = if (locationOk) Neo.Green else Neo.Yellow, onClick = ::askLocation,
            modifier = Modifier.fillMaxWidth()) {
            if (locationOk) Symbol(R.drawable.ic_check)
            Text(
                if (locationOk) "Lokasi sudah diizinkan"
                else "Izinkan lokasi (tekan 2x, pilih sepanjang waktu)"
            )
        }

        NeoButton(
            color = if (cameraOk) Neo.Green else Neo.Yellow,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                store.pause()
                cameraAsk.launch(Manifest.permission.CAMERA)
            },
        ) { if (cameraOk) Symbol(R.drawable.ic_check); Text(if (cameraOk) "Kamera sudah diizinkan" else "Izinkan kamera (foto saat sandi salah)") }

        ServerSection(store, connected) { connected = it }

        var wake by remember { mutableStateOf(store.syncOnWake) }
        NeoButton(
            color = if (wake) Neo.Green else Neo.Purple,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                wake = !wake
                store.syncOnWake = wake
                if (wake) GuardService.start(context)
            },
        ) { Text(if (wake) "Perbarui saat layar dinyalakan: AKTIF" else "Perbarui saat layar dinyalakan: mati") }
        Text(
            "Untuk uji coba: matikan layar sebentar lalu nyalakan, aturan baru langsung diambil.",
            style = MaterialTheme.typography.bodySmall,
        )

        if (connected) {
            Text("Aturan HP ini sekarang diatur dari panel Ustadz.")
        } else {
            RulesEditor(rules, apps) {
                rules = it
                store.rules = it
                SiteVpnService.sync(context)
                Alarms.update(context)
            }
        }

        NeoButton(color = Neo.Purple, 
            onClick = { confirmReset = true },
            modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
        ) { Text("Berhenti jadi HP Santri") }
        if (confirmReset) {
            NeoDialog("Berhenti jadi HP Santri?", "Pengawasan di HP ini dimatikan dan sambungan ke server dihapus.",
                ok = "Ya, berhenti", onDismiss = { confirmReset = false }) {
                confirmReset = false
                onResetMode()
            }
        }
    }
}

@Composable
private fun ServerSection(store: RulesStore, connected: Boolean, onConnected: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(store.serverUrl) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(Build.MODEL) }
    var owner by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Text("Server pondok", style = MaterialTheme.typography.titleMedium)
    if (connected) {
        Text("Tersambung ke ${store.serverUrl}")
        if (message.isNotEmpty()) Text(message)
        NeoButton(modifier = Modifier.toEnd(), enabled = !busy, onClick = {
            busy = true
            scope.launch {
                val ok = withContext(Dispatchers.IO) { Sync.run(context) }
                message = if (ok) "Sinkron berhasil" else "Gagal sinkron. Cek internet/server."
                busy = false
            }
        }) { Text("Sinkron sekarang") }
        NeoButton(modifier = Modifier.toEnd(), color = Neo.Purple, onClick = {
            store.disconnect()
            EventLog.clear(context)
            Sync.cancel(context)
            message = ""
            onConnected(false)
        }) { Text("Putuskan dari server") }
        return
    }

    OutlinedTextField(url, { url = it }, label = { Text("Alamat server (https://...)") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(username, { username = it }, label = { Text("ID admin (server)") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(password, { password = it }, label = { Text("Password admin (server)") },
        singleLine = true, visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth())
    OutlinedTextField(owner, { owner = it.take(60) }, label = { Text("Nama santri pemilik HP") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(name, { name = it.take(60) }, label = { Text("Nama HP (misal: HP Ahmad)") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
    NeoButton(modifier = Modifier.toEnd(), enabled = !busy && url.isNotBlank() && username.isNotBlank() && password.isNotEmpty() && name.isNotBlank(), onClick = {
        busy = true
        message = ""
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val api = ApiClient(url)
                    api.login(username, password)
                    val token = api.registerDevice(
                        name.trim(), owner.trim(), store.rules, PhoneInfo.id(context), PhoneInfo.details(context),
                    )
                    runCatching { api.logout() }
                    store.serverUrl = api.baseUrl
                    store.deviceToken = token
                    store.sentAppsHash = 0
                    Sync.schedule(context)
                    Sync.run(context)
                }
            }
            busy = false
            password = ""
            result.onSuccess { onConnected(true) }
                .onFailure { message = "Gagal: ${it.message}" }
        }
    }) { Text("Sambungkan HP ini") }
}
