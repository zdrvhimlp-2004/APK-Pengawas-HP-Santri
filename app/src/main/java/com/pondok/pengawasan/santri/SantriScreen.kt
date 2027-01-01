package com.pondok.pengawasan.santri

import com.pondok.pengawasan.ui.toEnd
import com.pondok.pengawasan.R
import com.pondok.pengawasan.ui.Symbol
import com.pondok.pengawasan.ui.NeoDialog
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import com.pondok.pengawasan.ui.LoadingDots
import com.pondok.pengawasan.ui.NeoCard
import com.pondok.pengawasan.ui.Section
import com.pondok.pengawasan.ui.Group
import com.pondok.pengawasan.ui.ButtonRow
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
import com.pondok.pengawasan.ui.NeoField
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
        if (!protectionOn) {
            NeoButton(color = Neo.Yellow, modifier = Modifier.fillMaxWidth(), onClick = {
                store.allowSetup()
                runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }) { Text("Aktifkan Aksesibilitas") }
        }
        ProblemCard()
        // Jalan cadangan kalau HP menahan layar balasan yang muncul sendiri.
        var mustReply by remember { mutableStateOf(store.mustReply != null) }
        LaunchedEffect(Unit) {
            while (true) {
                mustReply = store.mustReply != null
                delay(1000)
            }
        }
        if (mustReply) Group("Pesan wajib dibalas", Neo.Pink) {
            Text("Aplikasi lain terkunci sampai kamu membalas pesan ustadz.")
            NeoButton(onClick = { ReplyActivity.show(context) }, modifier = Modifier.fillMaxWidth()) { Text("Balas sekarang") }
        }
        if (store.deviceToken.isNotEmpty()) MessageBox()
        val off = store.disabledRemainingMs()
        if (off > 0) Text("Pengawasan dinonaktifkan sementara, ${offText(off)}.")
        if (schedule != null) Text("Sekarang jam terkunci: ${schedule.name}, sampai ${schedule.end}")
        Group("Yang dilihat pondok", Neo.Blue) { Text(
            "LOKASI HP ini (kalau HP dicari, dikirim tiap 10 detik), merek/model, baterai, dan izin HP yang mati, nama aplikasi yang dibuka, dan nama situs (bukan link " +
                "lengkap) kalau VPN aktif. Screenshot atau video layar hanya kalau kamu mengizinkan. " +
                "Kamera depan hanya memotret kalau sandi aplikasi terblokir atau PIN ustadz salah 2 kali (ada peringatan di layarnya). " +
                "Ketikan dan suara TIDAK direkam; hanya pesan yang kamu kirim sendiri ke ustadz. Telepon, SMS, dan panggilan darurat selalu bisa dipakai."
        ) }
        var auto by remember { mutableStateOf(store.autoScreenshot) }
        if (auto) Group("Screenshot otomatis", Neo.Pink) {
            Text("DIIZINKAN. Ustadz bisa mengambil layar tanpa bertanya.")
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

/** Santri menulis pesan ke ustadz kapan saja, tanpa PIN. */
@Composable
private fun MessageBox() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    Group("Kirim pesan ke ustadz", Neo.Green) {
        NeoField(text, { text = it.take(300) }, label = { Text("Tulis pesanmu") }, modifier = Modifier.fillMaxWidth())
        NeoButton(color = Neo.Green, enabled = !busy && text.isNotBlank(), modifier = Modifier.fillMaxWidth(), onClick = {
            busy = true
            result = null
            scope.launch {
                val sent = withContext(Dispatchers.IO) { Outbox.send(context, text.trim()) }
                if (sent.first) text = ""
                result = sent
                busy = false
            }
        }) { if (busy) LoadingDots() else Text("Kirim") }
        result?.let { (ok, message) ->
            Text(message, color = if (ok) Neo.Ink else MaterialTheme.colorScheme.error)
        }
    }
}

/** Yang juga dilihat ustadz di panel: lokasi mati, baterai dibatasi, dan sejenisnya. */
@Composable
private fun ProblemCard() {
    val context = LocalContext.current
    var problems by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(Unit) {
        while (true) {
            problems = PhoneInfo.problems(context)
            delay(2000)
        }
    }
    if (problems.isNotEmpty()) Group("Perlu dibenahi", Neo.Orange) {
        problems.forEach { Text("- " + PhoneInfo.PROBLEM_TEXT[it]) }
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
    val apps by produceState<List<AppItem>?>(null) {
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
        store.allowSetup()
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
        // Supaya Pengaturan tidak ikut tertutup. Aplikasi lain tetap diblokir.
        store.allowSetup()
        runCatching { context.startActivity(Intent(action)) }
    }

    @SuppressLint("BatteryLife") // APK dipasang sendiri oleh pondok, bukan lewat Play Store
    fun askBattery() {
        store.allowSetup()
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
        NeoButton(compact = true, color = Neo.Purple, onClick = onClose) {
            Symbol(R.drawable.ic_back)
            Text("Kunci & kembali")
        }
        StatusCard(protectionOn)
        ProblemCard()

        var autostartDone by remember { mutableStateOf(store.autostartDone) }
        fun markAutostart(done: Boolean) {
            store.autostartDone = done
            autostartDone = done
        }
        val allAllowed = protectionOn && vpnAllowed && batteryFree && locationOk && cameraOk &&
            (autostartDone || !Autostart.needed())
        Section("Izin aplikasi", if (allAllowed) Neo.Green else Neo.Yellow) {
            Text(if (allAllowed) "Semua izin sudah aktif." else "Ketuk yang kuning sampai semuanya hijau.")
            PermitButton(protectionOn, "Aksesibilitas aktif", "Aktifkan Aksesibilitas") {
                openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            }
            PermitButton(vpnAllowed, "VPN diizinkan", "Izinkan VPN (untuk situs)") {
                val intent = VpnService.prepare(context)
                if (intent == null) {
                    vpnAllowed = true
                    SiteVpnService.sync(context)
                } else {
                    store.allowSetup()
                    vpnConsent.launch(intent)
                }
            }
            PermitButton(batteryFree, "Baterai tanpa batasan", "Izinkan jalan di latar belakang") { askBattery() }
            if (Autostart.needed()) {
                PermitButton(autostartDone, "Autostart dinyalakan", "Nyalakan Autostart") {
                    markAutostart(false) // dibuka lagi = bisa berubah, jadi ditandai ulang
                    store.allowSetup()
                    Autostart.open(context)
                }
                if (!autostartDone) {
                    Text("Autostart tidak bisa dicek otomatis. Setelah dinyalakan, kembali ke sini lalu tandai.",
                        style = MaterialTheme.typography.bodySmall)
                    NeoButton(compact = true, color = Neo.Blue, modifier = Modifier.toEnd(),
                        onClick = { markAutostart(true) }) { Text("Sudah saya nyalakan") }
                }
            }
            PermitButton(locationOk, "Lokasi diizinkan", "Izinkan lokasi") { askLocation() }
            if (!locationOk) {
                Text("Lokasi: ketuk 2 kali, lalu pilih \"Izinkan sepanjang waktu\".", style = MaterialTheme.typography.bodySmall)
            }
            PermitButton(cameraOk, "Kamera diizinkan", "Izinkan kamera (sandi salah)") {
                store.allowSetup()
                cameraAsk.launch(Manifest.permission.CAMERA)
            }
        }

        ServerSection(store, connected) { connected = it }

        Section("Jeda & nonaktifkan", if (offLeft > 0) Neo.Pink else Neo.Purple) {
            Text("Jeda blokir sebentar, misalnya untuk membuka Pengaturan.")
            NeoButton(compact = true, color = Neo.Yellow, modifier = Modifier.fillMaxWidth(), onClick = {
                if (pauseLeft > 0) store.resume() else store.pause()
                pauseLeft = store.pauseRemainingMs()
            }) {
                Text(
                    if (pauseLeft > 0) "Akhiri jeda (sisa %d:%02d)".format(pauseLeft / 60000, pauseLeft / 1000 % 60)
                    else "Jeda blokir 10 menit"
                )
            }
            if (offLeft > 0) {
                Text("Pengawasan sedang nonaktif, ${offText(offLeft)}.")
                NeoButton(compact = true, color = Neo.Green, modifier = Modifier.fillMaxWidth(), onClick = {
                    store.enable()
                    applyStatus()
                }) { Text("Aktifkan lagi sekarang") }
            } else {
                Text("Nonaktifkan pengawasan: blokir dan pengiriman data berhenti. Ustadz mendapat peringatan.")
                fun disable(minutes: Int) {
                    store.disable(if (minutes < 0) -1L else minutes * 60_000L)
                    applyStatus()
                }
                listOf(listOf("30 menit" to 30, "1 jam" to 60), listOf("3 jam" to 180, "12 jam" to 720),
                    listOf("Sampai diaktifkan lagi" to -1)).forEach { pair ->
                    ButtonRow {
                        pair.forEach { (label, minutes) ->
                            NeoButton(compact = true, color = Neo.Purple, modifier = Modifier.weight(1f),
                                onClick = { disable(minutes) }) { Text(label) }
                        }
                    }
                }
            }
        }

        if (!connected) {
            RulesEditor(rules, apps) {
                rules = it
                store.rules = it
                SiteVpnService.sync(context)
                Alarms.update(context)
            }
        }

        var wake by remember { mutableStateOf(store.syncOnWake) }
        Section("Lainnya", Neo.Pink) {
            Text("Ambil aturan baru setiap layar dinyalakan (untuk uji coba).")
            NeoButton(compact = true, color = if (wake) Neo.Green else Neo.Purple, modifier = Modifier.fillMaxWidth(), onClick = {
                wake = !wake
                store.syncOnWake = wake
                if (wake) GuardService.start(context)
            }) {
                if (wake) Symbol(R.drawable.ic_check)
                Text(if (wake) "Perbarui saat layar nyala: aktif" else "Perbarui saat layar nyala: mati")
            }
            Text("Matikan pengawasan dan lepas HP ini dari server.")
            NeoButton(compact = true, color = Neo.Red, modifier = Modifier.fillMaxWidth(),
                onClick = { confirmReset = true }) { Text("Berhenti jadi HP Santri") }
        }
        if (confirmReset) {
            NeoDialog("Berhenti jadi HP Santri?", "Pengawasan di HP ini dimatikan dan sambungan ke server dihapus.",
                ok = "Ya, berhenti", typed = "BERHENTI", onDismiss = { confirmReset = false }) {
                confirmReset = false
                onResetMode()
            }
        }
    }
}

/** Tombol izin: hijau bercentang kalau sudah diizinkan, kuning kalau belum. */
@Composable
private fun PermitButton(allowed: Boolean, done: String, ask: String, onClick: () -> Unit) {
    NeoButton(compact = true, color = if (allowed) Neo.Green else Neo.Yellow, modifier = Modifier.fillMaxWidth(), onClick = onClick) {
        if (allowed) Symbol(R.drawable.ic_check)
        Text(if (allowed) done else ask)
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

    var confirmCut by remember { mutableStateOf(false) }

    Section("Server pondok", if (connected) Neo.Green else Neo.Blue) {
        if (connected) {
            Text("Tersambung ke ${store.serverUrl}. Aturan HP ini diatur dari panel Ustadz.")
            if (message.isNotEmpty()) Text(message)
            ButtonRow {
                NeoButton(compact = true, color = Neo.Red, modifier = Modifier.weight(1f),
                    onClick = { confirmCut = true }) { Text("Putuskan") }
                NeoButton(compact = true, modifier = Modifier.weight(1f), enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { Sync.run(context) }
                        message = if (ok) "Sinkron berhasil" else "Gagal sinkron. Cek internet/server."
                        busy = false
                    }
                }) { if (busy) LoadingDots() else Text("Sinkronkan") }
            }
            return@Section
        }

        NeoField(url, { url = it }, label = { Text("Alamat server (https://...)") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        NeoField(username, { username = it }, label = { Text("ID admin (server)") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        NeoField(password, { password = it }, label = { Text("Password admin (server)") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth())
        NeoField(owner, { owner = it.take(60) }, label = { Text("Nama santri pemilik HP") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        NeoField(name, { name = it.take(60) }, label = { Text("Nama HP (misal: HP Ahmad)") },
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
        }) { if (busy) LoadingDots() else Text("Sambungkan HP ini") }
    }
    if (confirmCut) {
        NeoDialog("Putuskan dari server?", "Ustadz tidak bisa lagi memantau atau mengatur HP ini sampai disambungkan lagi.",
            ok = "Ya, putuskan", onDismiss = { confirmCut = false }) {
            confirmCut = false
            store.disconnect()
            EventLog.clear(context)
            Sync.cancel(context)
            message = ""
            onConnected(false)
        }
    }
}
