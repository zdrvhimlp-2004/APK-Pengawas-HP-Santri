package com.pondok.pengawasan.ui

import com.pondok.pengawasan.ui.toEnd
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.data.BlockCode
import com.pondok.pengawasan.data.Rules
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.pondok.pengawasan.santri.AppItem
import com.pondok.pengawasan.santri.LockSchedule
import com.pondok.pengawasan.santri.VoiceAlarm
import com.pondok.pengawasan.R
import java.util.TimeZone

private val DAYS = listOf("Sen", "Sel", "Rab", "Kam", "Jum", "Sab", "Ahd")

/** Dipakai di HP santri (setelah PIN) dan di panel ustadz. apps = null berarti masih dimuat. */
@Composable
fun RulesEditor(rules: Rules, apps: List<AppItem>?, onChange: (Rules) -> Unit) {
    var siteQuery by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Section("Perlindungan", Neo.Yellow) {
            SwitchRow("Blokir Play Store & pemasang APK", rules.blockInstallers) {
                onChange(rules.copy(blockInstallers = it))
            }
            SwitchRow("Blokir aplikasi Pengaturan", rules.blockSettings) {
                onChange(rules.copy(blockSettings = it))
            }
            SwitchRow("Catat & blokir situs (VPN)", rules.vpnEnabled) {
                onChange(rules.copy(vpnEnabled = it))
            }
        }
        Section("Cara blokir", Neo.Green) {
            BlockModePicker(rules.blockHash.isNotEmpty(), onOff = { onChange(rules.copy(blockHash = "")) }) {
                onChange(rules.copy(blockHash = it))
            }
        }
        Section("Jam terkunci", Neo.Blue) {
            var editing by remember { mutableStateOf<LockSchedule?>(null) }
            rules.schedules.forEachIndexed { index, schedule ->
                ItemCard(
                    title = "${index + 1}. ${schedule.name}",
                    tone = Neo.Blue,
                    detail = "${schedule.start} - ${schedule.end}  " + schedule.days.joinToString(" ") { DAYS[it - 1] },
                    active = schedule.enabled,
                    onToggle = {
                        editing = null
                        onChange(rules.copy(schedules = rules.schedules.map {
                            if (it === schedule) it.copy(enabled = !it.enabled) else it
                        }))
                    },
                    onEdit = { editing = schedule },
                    onDelete = {
                        editing = null
                        onChange(rules.copy(schedules = rules.schedules - schedule))
                    },
                )
            }
            ScheduleForm(editing, onCancel = { editing = null }) { value ->
                val offset = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
                val old = editing
                val list = if (old == null) rules.schedules + value
                else rules.schedules.map { if (it == old) value else it }
                editing = null
                onChange(rules.copy(schedules = list, utcOffsetMinutes = offset))
            }
        }
        Section("Alarm suara", Neo.Purple) {
            var editing by remember { mutableStateOf<VoiceAlarm?>(null) }
            rules.alarms.forEachIndexed { index, alarm ->
                ItemCard(
                    title = "${index + 1}. ${alarm.time} ${alarm.text}",
                    tone = Neo.Purple,
                    detail = (if (alarm.repeat == 0) "Berulang sampai dimatikan  " else "Dibacakan ${alarm.repeat} kali  ") +
                        alarm.days.joinToString(" ") { DAYS[it - 1] },
                    active = alarm.enabled,
                    onToggle = {
                        editing = null
                        onChange(rules.copy(alarms = rules.alarms.map {
                            if (it === alarm) it.copy(enabled = !it.enabled) else it
                        }))
                    },
                    onEdit = { editing = alarm },
                    onDelete = {
                        editing = null
                        onChange(rules.copy(alarms = rules.alarms - alarm))
                    },
                )
            }
            AlarmForm(editing, onCancel = { editing = null }) { value ->
                val offset = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
                val old = editing
                val list = if (old == null) rules.alarms + value else rules.alarms.map { if (it == old) value else it }
                editing = null
                onChange(rules.copy(alarms = list, utcOffsetMinutes = offset))
            }
        }
        Section("Situs yang diblokir", Neo.Pink) {
            var editingSite by remember { mutableStateOf<String?>(null) }
            val allSites = (rules.blockedSites + rules.offSites).sorted()
            fun without(site: String) = rules.copy(blockedSites = rules.blockedSites - site, offSites = rules.offSites - site)
            if (allSites.isNotEmpty()) SearchField(siteQuery, "Cari situs") { siteQuery = it }
            allSites.filter { it.contains(siteQuery.trim(), true) }.forEachIndexed { index, site ->
                val active = site in rules.blockedSites
                ItemCard(
                    title = "${index + 1}. $site",
                    tone = Neo.Pink,
                    detail = null,
                    active = active,
                    onToggle = {
                        editingSite = null
                        val base = without(site)
                        onChange(
                            if (active) base.copy(offSites = base.offSites + site)
                            else base.copy(blockedSites = base.blockedSites + site)
                        )
                    },
                    onEdit = { editingSite = site },
                    onDelete = {
                        editingSite = null
                        onChange(without(site))
                    },
                )
            }
            SiteForm(editingSite, onCancel = { editingSite = null }) { value ->
                val old = editingSite
                val off = old != null && old in rules.offSites
                var next = if (old == null) rules else without(old)
                next = next.copy(blockedSites = next.blockedSites - value, offSites = next.offSites - value)
                editingSite = null
                onChange(
                    if (off) next.copy(offSites = next.offSites + value)
                    else next.copy(blockedSites = next.blockedSites + value)
                )
            }
        }
        Section("Aplikasi yang diblokir", Neo.Orange) {
            AppChecklist(apps, rules.blockedApps) { onChange(rules.copy(blockedApps = it)) }
        }
        Section("Boleh saat jam terkunci", Neo.Blue) {
            Text("Misalnya Al-Qur'an atau kamus. Aplikasi yang diblokir tetap diblokir.")
            var showAllowed by remember { mutableStateOf(false) }
            NeoButton(modifier = Modifier.toEnd(), color = Neo.Purple, onClick = { showAllowed = !showAllowed }) {
                Text(if (showAllowed) "Tutup daftar" else "Pilih aplikasi (${rules.lockAllowedApps.size})")
            }
            if (showAllowed) AppChecklist(apps, rules.lockAllowedApps) { onChange(rules.copy(lockAllowedApps = it)) }
        }
    }
}

@Composable
private fun AppChecklist(apps: List<AppItem>?, selected: Set<String>, onChange: (Set<String>) -> Unit) {
    var query by remember { mutableStateOf("") }
    if (apps == null) {
        SkeletonCards()
        return
    }
    if (apps.isEmpty()) {
        Text("Daftar aplikasi belum ada.")
        return
    }
    SearchField(query, "Cari aplikasi") { query = it }
    apps.filter { "${it.label} ${it.packageName}".contains(query.trim(), true) }.forEach { app ->
        val checked = app.packageName in selected
        fun toggle() = onChange(if (checked) selected - app.packageName else selected + app.packageName)
        Row(Modifier.fillMaxWidth().clickable { toggle() }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = checked, onCheckedChange = { toggle() })
            Column(Modifier.padding(vertical = 4.dp)) {
                Text(app.label)
                Text(app.packageName, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
fun SearchField(value: String, label: String, onChange: (String) -> Unit) {
    NeoField(value, onChange, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label, Modifier.weight(1f))

    }
}

/** Kartu dengan tombol nonaktifkan/aktifkan, edit, dan hapus (dengan konfirmasi). */
@Composable
private fun ItemCard(
    title: String,
    detail: String?,
    active: Boolean,
    tone: Color,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var confirm by remember(title, detail) { mutableStateOf(false) }
    if (confirm) {
        NeoDialog("Hapus?", "\"$title\" akan dihapus.", ok = "Hapus", onDismiss = { confirm = false }) {
            confirm = false
            onDelete()
        }
    }
    NeoCard(Modifier.fillMaxWidth(), color = if (active) tone else Color(0xFFE4E0D4)) {
        Column(Modifier.padding(12.dp)) {
            Text("$title  (${if (active) "Aktif" else "Nonaktif"})")
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                NeoButton(color = Neo.Yellow, onClick = onToggle) { Text(if (active) "Nonaktifkan" else "Aktifkan") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                NeoButton(color = Neo.Blue, onClick = onEdit) { Text("Edit") }
                NeoButton(color = Neo.Pink, onClick = { confirm = true }) { Text("Hapus") }
            }
        }
    }
}

/** Tanpa sandi (bawaan) atau sandi angka. */
@Composable
private fun BlockModePicker(active: Boolean, onOff: () -> Unit, onCode: (String) -> Unit) {
    var want by remember(active) { mutableStateOf(active) }
    var code by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        NeoButton(color = if (want) Neo.Purple else Neo.Green, onClick = {
            want = false
            message = ""
            if (active) onOff()
        }) { Text("Tanpa sandi") }
        NeoButton(color = if (want) Neo.Green else Neo.Purple, onClick = { want = true }) { Text("Sandi angka") }
    }
    if (!want) {
        Text("Aplikasi terblokir langsung ditutup.")
        return
    }
    Text("Bisa dibuka 5 menit dengan sandi. Salah 2 kali: kamera depan memotret, dan santri diberi tahu di layar.")
    Text(if (active) "Sandi aktif." else "Sandi BELUM diatur.")
    NeoField(code, { new -> code = new.filter { it in '0'..'9' }.take(8) },
        label = { Text("Sandi 4-8 angka") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.fillMaxWidth())
    if (message.isNotEmpty()) Text(message)
    NeoButton(modifier = Modifier.toEnd(), color = Neo.Blue, onClick = {
        if (BlockCode.isValid(code)) {
            onCode(BlockCode.create(code))
            code = ""
            message = "Sandi disimpan."
        } else {
            message = "Sandi harus 4-8 angka"
        }
    }) { Text("Simpan sandi") }
}

/** editing = null berarti tambah baru. */
@Composable
private fun ScheduleForm(editing: LockSchedule?, onCancel: () -> Unit, onSave: (LockSchedule) -> Unit) {
    var name by remember(editing) { mutableStateOf(editing?.name ?: "") }
    var start by remember(editing) { mutableStateOf(editing?.start ?: "") }
    var end by remember(editing) { mutableStateOf(editing?.end ?: "") }
    var days by remember(editing) { mutableStateOf(editing?.days?.toSet() ?: (1..7).toSet()) }
    var error by remember(editing) { mutableStateOf("") }

    if (editing != null) Text("Mengubah jadwal: ${editing.name}", style = MaterialTheme.typography.titleMedium)
    NeoField(name, { name = it.take(40) }, label = { Text("Nama (Ngaji, Sholat, Tidur)") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NeoField(start, { start = it.take(5) }, label = { Text("Mulai 22:00") },
            singleLine = true, modifier = Modifier.weight(1f))
        NeoField(end, { end = it.take(5) }, label = { Text("Selesai 04:00") },
            singleLine = true, modifier = Modifier.weight(1f))
    }
    DayPicker(days) { days = it }
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
    NeoButton(modifier = Modifier.toEnd(), color = Neo.Green, onClick = {
        val from = fixTime(start)
        val to = fixTime(end)
        error = when {
            name.isBlank() -> "Isi nama jadwal"
            LockSchedule.toMinutes(from) == null || LockSchedule.toMinutes(to) == null -> "Format jam 04:30"
            from == to -> "Jam mulai dan selesai sama"
            days.isEmpty() -> "Pilih hari"
            else -> ""
        }
        if (error.isEmpty()) {
            onSave(LockSchedule(name.trim(), from, to, days.sorted(), editing?.enabled ?: true))
            name = ""
            start = ""
            end = ""
        }
    }) { Text(if (editing == null) "Tambah jadwal" else "Simpan perubahan") }
    if (editing != null) NeoButton(modifier = Modifier.toEnd(), color = Neo.Purple, onClick = onCancel) { Text("Batal edit") }
}

@Composable
private fun SiteForm(editing: String?, onCancel: () -> Unit, onSave: (String) -> Unit) {
    var text by remember(editing) { mutableStateOf(editing ?: "") }
    var error by remember(editing) { mutableStateOf("") }
    NeoField(text, { text = it }, label = { Text("contoh: situs.com") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
    NeoButton(modifier = Modifier.toEnd(), color = Neo.Green, onClick = {
        // Kalau yang ditempel link lengkap, ambil nama situsnya saja.
        val site = text.trim().lowercase().substringAfter("://").substringBefore('/')
            .substringBefore('?').substringBefore(':').removePrefix("www.")
        if (Regex("([a-z0-9-]+\\.)+[a-z]{2,63}").matches(site) && site.length <= 253) {
            text = ""
            error = ""
            onSave(site)
        } else {
            error = "Nama situs tidak valid"
        }
    }) { Text(if (editing == null) "Tambah situs" else "Simpan perubahan") }
    if (editing != null) NeoButton(modifier = Modifier.toEnd(), color = Neo.Purple, onClick = onCancel) { Text("Batal edit") }
}

/** Terima juga "4.30" atau "4:30". */
private fun fixTime(t: String) = t.trim().replace('.', ':').let { if (it.length == 4) "0$it" else it }

/** FlowRow: di layar kecil hari pindah ke baris berikutnya, tidak terjepit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DayPicker(days: Set<Int>, onChange: (Set<Int>) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DAYS.forEachIndexed { index, label ->
            val day = index + 1
            FilterChip(
                selected = day in days,
                onClick = { onChange(if (day in days) days - day else days + day) },
                label = { Text(label) },
                leadingIcon = if (day in days) {
                    { Symbol(R.drawable.ic_check) }
                } else {
                    null
                },
            )
        }
    }
}

/** editing = null berarti tambah baru. */
@Composable
private fun AlarmForm(editing: VoiceAlarm?, onCancel: () -> Unit, onSave: (VoiceAlarm) -> Unit) {
    var text by remember(editing) { mutableStateOf(editing?.text ?: "") }
    var time by remember(editing) { mutableStateOf(editing?.time ?: "") }
    var days by remember(editing) { mutableStateOf(editing?.days?.toSet() ?: (1..7).toSet()) }
    var forever by remember(editing) { mutableStateOf(editing?.repeat == 0) }
    var count by remember(editing) { mutableStateOf((editing?.repeat?.takeIf { it > 0 } ?: 5).toString()) }
    var error by remember(editing) { mutableStateOf("") }

    if (editing != null) Text("Mengubah alarm ${editing.time}", style = MaterialTheme.typography.titleMedium)
    NeoField(text, { text = it.take(300) }, label = { Text("Pesan yang dibacakan") }, modifier = Modifier.fillMaxWidth())
    NeoField(time, { time = it.take(5) }, label = { Text("Jam alarm, contoh 04:15") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    DayPicker(days) { days = it }
    SwitchRow("Ulangi sampai dimatikan di HP santri", forever) { forever = it }
    if (!forever) {
        NeoField(count, { new -> count = new.filter { it in '0'..'9' }.take(3) },
            label = { Text("Dibacakan berapa kali (1-100)") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
    }
    Text("Tetap berbunyi walau tanpa internet dan HP disenyapkan. Yang berulang berhenti sendiri setelah 30 menit.",
        style = MaterialTheme.typography.bodySmall)
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
    NeoButton(modifier = Modifier.toEnd(), color = Neo.Green, onClick = {
        val at = fixTime(time)
        val repeat = if (forever) 0 else count.toIntOrNull() ?: 0
        error = when {
            text.isBlank() -> "Isi pesannya"
            LockSchedule.toMinutes(at) == null -> "Format jam 04:15"
            days.isEmpty() -> "Pilih hari"
            !forever && repeat !in 1..100 -> "Jumlah pembacaan 1 sampai 100"
            else -> ""
        }
        if (error.isEmpty()) {
            onSave(VoiceAlarm(text.trim(), at, days.sorted(), repeat, editing?.enabled ?: true))
            text = ""
            time = ""
        }
    }) { Text(if (editing == null) "Tambah alarm" else "Simpan alarm") }
    if (editing != null) NeoButton(modifier = Modifier.toEnd(), color = Neo.Orange, onClick = onCancel) { Text("Batal edit") }
}
