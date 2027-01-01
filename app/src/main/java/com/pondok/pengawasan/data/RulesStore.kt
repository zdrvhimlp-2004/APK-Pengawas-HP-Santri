package com.pondok.pengawasan.data

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.pondok.pengawasan.santri.LockSchedule
import com.pondok.pengawasan.santri.VoiceAlarm
import org.json.JSONArray
import org.json.JSONObject

/** Aturan untuk satu HP santri. Bentuk JSON-nya sama dengan yang dipakai server. */
data class Rules(
    val blockedApps: Set<String> = emptySet(),
    val blockInstallers: Boolean = true,
    val blockSettings: Boolean = false,
    val vpnEnabled: Boolean = false,
    val blockedSites: List<String> = emptyList(),
    val schedules: List<LockSchedule> = emptyList(),
    /** Zona waktu jadwal (WIB = 420). null = ikut zona HP. */
    val utcOffsetMinutes: Int? = null,
    /** Tetap boleh dibuka saat jam terkunci (Al-Qur'an, kamus, dll.). */
    val lockAllowedApps: Set<String> = emptySet(),
    /** Situs yang dinonaktifkan: disimpan, tetapi tidak diblokir. */
    val offSites: List<String> = emptyList(),
    /** Kosong = blokir tanpa sandi. Isi "salt:hash" = bisa dibuka dengan sandi angka. */
    val blockHash: String = "",
    val alarms: List<VoiceAlarm> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("blockedApps", JSONArray(blockedApps.toList()))
        .put("lockAllowedApps", JSONArray(lockAllowedApps.toList()))
        .put("blockInstallers", blockInstallers)
        .put("blockSettings", blockSettings)
        .put("vpnEnabled", vpnEnabled)
        .put("blockedSites", JSONArray(blockedSites))
        .put("offSites", JSONArray(offSites))
        .put("blockHash", blockHash)
        .put(
            "alarms",
            JSONArray(alarms.map {
                JSONObject().put("text", it.text).put("time", it.time).put("days", JSONArray(it.days))
                    .put("repeat", it.repeat).put("enabled", it.enabled)
            }),
        )
        .put("utcOffsetMinutes", utcOffsetMinutes ?: JSONObject.NULL)
        .put(
            "schedules",
            JSONArray(schedules.map {
                JSONObject().put("name", it.name).put("start", it.start).put("end", it.end)
                    .put("days", JSONArray(it.days)).put("enabled", it.enabled)
            }),
        )

    companion object {
        fun fromJson(json: JSONObject): Rules = Rules(
            blockedApps = json.optJSONArray("blockedApps").strings().toSet(),
            lockAllowedApps = json.optJSONArray("lockAllowedApps").strings().toSet(),
            blockInstallers = json.optBoolean("blockInstallers", true),
            blockSettings = json.optBoolean("blockSettings", false),
            vpnEnabled = json.optBoolean("vpnEnabled", false),
            blockedSites = json.optJSONArray("blockedSites").strings(),
            offSites = json.optJSONArray("offSites").strings(),
            blockHash = json.optString("blockHash", ""),
            utcOffsetMinutes = if (json.isNull("utcOffsetMinutes")) null else json.optInt("utcOffsetMinutes"),
            alarms = json.optJSONArray("alarms").objects().map { a ->
                val days = a.getJSONArray("days")
                VoiceAlarm(a.getString("text"), a.getString("time"), List(days.length()) { days.getInt(it) },
                    a.getInt("repeat"), a.optBoolean("enabled", true))
            },
            schedules = json.optJSONArray("schedules").objects().map { s ->
                val days = s.getJSONArray("days")
                LockSchedule(
                    s.getString("name"),
                    s.getString("start"),
                    s.getString("end"),
                    List(days.length()) { days.getInt(it) },
                    s.optBoolean("enabled", true),
                )
            },
        )
    }
}

fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else List(length()) { getString(it) }

fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else List(length()) { getJSONObject(it) }

/** Semua pengaturan yang disimpan di HP (SharedPreferences). */
class RulesStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("aturan", Context.MODE_PRIVATE)

    /** null = belum dipilih, MODE_SANTRI, atau MODE_USTADZ */
    var mode: String?
        get() = prefs.getString("mode", null)
        set(value) = prefs.edit().putString("mode", value).apply()

    var rules: Rules
        get() = prefs.getString("rules", null)
            ?.let { runCatching { Rules.fromJson(JSONObject(it)) }.getOrNull() }
            ?: Rules()
        set(value) = prefs.edit().putString("rules", value.toJson().toString()).apply()

    var serverUrl: String
        get() = prefs.getString("server_url", "")!!
        set(value) = prefs.edit().putString("server_url", value).apply()

    /** Token unik HP ini. Kosong = belum tersambung ke server. */
    var deviceToken: String
        get() = prefs.getString("device_token", "")!!
        set(value) = prefs.edit().putString("device_token", value).apply()

    /** Khusus HP ustadz. Kosong = notifikasi mati. */
    var alertToken: String
        get() = prefs.getString("alert_token", "")!!
        set(value) = prefs.edit().putString("alert_token", value).apply()

    var lastAlertId: Long
        get() = prefs.getLong("last_alert", 0L)
        set(value) = prefs.edit().putLong("last_alert", value).apply()

    /** Permintaan screenshot/video terakhir yang sudah ditampilkan ke santri. */
    var handledRequest: Long
        get() = prefs.getLong("handled_request", 0L)
        set(value) = prefs.edit().putLong("handled_request", value).apply()

    /** Santri memilih "Izinkan untuk selanjutnya". Bisa dicabut santri kapan saja. */
    var autoScreenshot: Boolean
        get() = prefs.getBoolean("auto_shot", false)
        set(value) = prefs.edit().putBoolean("auto_shot", value).apply()

    /** Debug: sinkron setiap layar dinyalakan lagi, supaya aturan baru langsung masuk. */
    var syncOnWake: Boolean
        get() = prefs.getBoolean("sync_on_wake", false)
        set(value) = prefs.edit().putBoolean("sync_on_wake", value).apply()

    /** Nonaktifkan sementara (oleh ustadz, lewat PIN). Memakai jam server kalau ada. */
    /** durationMs -1 = sampai diaktifkan lagi. */
    fun disable(durationMs: Long) {
        prefs.edit().putLong("off_until", now() + durationMs).putLong("off_ms", durationMs).apply()
    }

    fun enable() {
        prefs.edit().remove("off_until").remove("off_ms").apply()
    }

    /** 0 = aktif, Long.MAX_VALUE = nonaktif sampai diaktifkan lagi. */
    fun disabledRemainingMs(): Long {
        if (prefs.getLong("off_ms", 0L) == -1L) return Long.MAX_VALUE
        val left = prefs.getLong("off_until", 0L) - now()
        // Jauh lebih besar dari durasinya berarti jam HP diubah: anggap selesai.
        return if (left > 0 && left <= prefs.getLong("off_ms", 0L) + 60_000) left else 0L
    }

    /** Nomor perintah nonaktif/aktif terakhir dari panel admin yang sudah dijalankan. */
    var pauseCmdId: Long
        get() = prefs.getLong("pause_cmd", 0L)
        set(value) = prefs.edit().putLong("pause_cmd", value).apply()

    /** Jeda kirim data (menit), diatur ustadz di web untuk semua HP. */
    var syncOnMinutes: Int
        get() = prefs.getInt("sync_on_min", 1)
        set(value) = prefs.edit().putInt("sync_on_min", value.coerceIn(1, 5)).apply()

    var syncOffMinutes: Int
        get() = prefs.getInt("sync_off_min", 15)
        set(value) = prefs.edit().putInt("sync_off_min", value.coerceIn(15, 60)).apply()

    var lastSync: Long
        get() = prefs.getLong("last_sync", 0L)
        set(value) = prefs.edit().putLong("last_sync", value).apply()

    /** Waktu alarm suara berikutnya (jam server), 0 = tidak ada. */
    var nextAlarm: Long
        get() = prefs.getLong("next_alarm", 0L)
        set(value) = prefs.edit().putLong("next_alarm", value).apply()

    /** Pesan wajib balas yang belum dijawab: { id, text }. HP terkunci selama ini ada. */
    val mustReply: JSONObject?
        get() = prefs.getString("must_reply", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** Keadaan dari server. Yang baru saja dibalas diabaikan, karena jawaban server bisa terlambat. */
    fun saveMustReply(must: JSONObject?) {
        val value = must?.takeIf { it.getLong("id") != prefs.getLong("replied_id", 0L) }
        prefs.edit().putString("must_reply", value?.toString()).apply()
    }

    fun finishMustReply(id: Long) {
        prefs.edit().putLong("replied_id", id).remove("must_reply").apply()
    }

    /** Balasan yang dibuat saat tidak ada internet, dikirim di sinkron berikutnya. */
    val pendingReply: JSONObject?
        get() = prefs.getString("pending_reply", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun savePendingReply(id: Long, text: String) {
        prefs.edit().putString("pending_reply", JSONObject().put("id", id).put("text", text).toString()).apply()
    }

    fun clearPendingReply() {
        prefs.edit().remove("pending_reply").apply()
    }

    /** Pesan santri ke ustadz yang belum terkirim: [{ uid, text }]. */
    var outbox: JSONArray
        get() = runCatching { JSONArray(prefs.getString("outbox", "[]")) }.getOrDefault(JSONArray())
        set(value) = prefs.edit().putString("outbox", value.toString()).apply()

    /** Layar kunci/balasan pernah ditahan HP dan belum pernah berhasil muncul lagi. */
    var popupHeld: Boolean
        get() = prefs.getBoolean("popup_held", false)
        set(value) { if (value != popupHeld) prefs.edit().putBoolean("popup_held", value).apply() }

    /** Ditandai ustadz sendiri: Android tidak bisa mengecek Autostart. */
    var autostartDone: Boolean
        get() = prefs.getBoolean("autostart_done", false)
        set(value) = prefs.edit().putBoolean("autostart_done", value).apply()

    /** Hash daftar aplikasi yang terakhir dikirim, supaya tidak dikirim berulang-ulang. */
    var sentAppsHash: Int
        get() = prefs.getInt("apps_hash", 0)
        set(value) = prefs.edit().putInt("apps_hash", value).apply()

    /** Nama aplikasi yang sedang dibuka (diisi BlockerService). */
    var currentApp: String
        get() = prefs.getString("current_app", "")!!
        set(value) = prefs.edit().putString("current_app", value).apply()

    fun disconnect() {
        prefs.edit().remove("device_token").remove("last_sync").remove("apps_hash")
            .remove("server_offset").remove("handled_request").remove("auto_shot")
            .remove("off_until").remove("off_ms").remove("pause_cmd")
            .remove("must_reply").remove("replied_id").remove("pending_reply").remove("outbox").apply()
    }

    /** Simpan jam server, supaya jadwal tidak bisa diakali dengan mengubah jam HP. */
    fun saveServerTime(serverMs: Long) {
        prefs.edit()
            .putLong("server_offset", serverMs - SystemClock.elapsedRealtime())
            .putInt("server_boot", bootCount())
            .apply()
    }

    fun now(): Long =
        if (prefs.contains("server_offset") && prefs.getInt("server_boot", -1) == bootCount()) {
            prefs.getLong("server_offset", 0L) + SystemClock.elapsedRealtime()
        } else {
            System.currentTimeMillis()
        }

    fun activeSchedule(): LockSchedule? =
        rules.let { LockSchedule.activeAt(it.schedules, now(), it.utcOffsetMinutes) }

    /** Jeda sementara oleh ustadz. Memakai jam sejak HP menyala, jadi tidak bisa diakali dengan mengubah jam. */
    fun pause() {
        prefs.edit().putLong("pause_until", SystemClock.elapsedRealtime() + PAUSE_MS).apply()
    }

    fun resume() {
        prefs.edit().remove("pause_until").apply()
    }

    fun pauseRemainingMs(): Long {
        val left = prefs.getLong("pause_until", 0L) - SystemClock.elapsedRealtime()
        // Lebih besar dari PAUSE_MS berarti data lama sebelum HP di-restart.
        return if (left in 1..PAUSE_MS) left else 0L
    }

    /**
     * Tombol izin di menu ustadz: hanya Pengaturan dan dialog izin yang boleh terbuka sebentar.
     * Aplikasi lain tetap diblokir. Berakhir begitu kembali ke aplikasi ini.
     */
    fun allowSetup() {
        prefs.edit().putLong("setup_until", SystemClock.elapsedRealtime() + PAUSE_MS).apply()
    }

    fun endSetup() {
        if (prefs.contains("setup_until")) prefs.edit().remove("setup_until").apply()
    }

    fun setupAllowed(): Boolean =
        prefs.getLong("setup_until", 0L) - SystemClock.elapsedRealtime() in 1..PAUSE_MS

    private fun bootCount() =
        Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0)

    companion object {
        const val MODE_SANTRI = "santri"
        const val MODE_USTADZ = "ustadz"
        const val PAUSE_MS = 10 * 60 * 1000L
    }
}
