package com.pondok.pengawasan.santri

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.pondok.pengawasan.data.RulesStore
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Keterangan HP untuk kartu di panel ustadz. */
object PhoneInfo {
    /**
     * Tanda pengenal tetap: sama walau aplikasi dipasang ulang, berubah kalau HP di-reset pabrik.
     * Yang dikirim hanya hash-nya.
     */
    @SuppressLint("HardwareIds")
    fun id(context: Context): String {
        val raw = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        if (raw.isNullOrEmpty()) return ""
        return MessageDigest.getInstance("SHA-256").digest("pengawasan-santri:$raw".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    fun details(context: Context): JSONObject {
        val battery = context.getSystemService(BatteryManager::class.java)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return JSONObject()
            .put("brand", Build.MANUFACTURER.replaceFirstChar { it.uppercase() })
            .put("model", Build.MODEL)
            .put("deviceName", Settings.Global.getString(context.contentResolver, "device_name").orEmpty())
            .put("android", Build.VERSION.RELEASE)
            .put("app", context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty())
            .put("battery", battery)
            .put("problems", JSONArray(problems(context)))
    }

    /** Hal yang membuat pengawasan kurang lengkap. Kodenya sama dengan PROBLEMS di server. */
    fun problems(context: Context): List<String> {
        val store = RulesStore(context)
        val location = context.getSystemService(LocationManager::class.java)
        val locationOn = if (Build.VERSION.SDK_INT >= 28) location.isLocationEnabled
            else location.getProviders(true).any { it != LocationManager.PASSIVE_PROVIDER }
        // DNS pribadi dengan nama server sendiri tidak lewat VPN pencatat situs.
        val privateDns = Settings.Global.getString(context.contentResolver, "private_dns_mode") == "hostname"
        return listOfNotNull(
            "lokasi".takeIf { !locationOn || !LocationHelper.hasBackgroundPermission(context) },
            "baterai".takeIf {
                !context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
            },
            "notifikasi".takeIf { !context.getSystemService(NotificationManager::class.java).areNotificationsEnabled() },
            "dns".takeIf { privateDns && store.rules.vpnEnabled },
            "popup".takeIf { store.popupHeld },
        )
    }

    /** Kalimat untuk layar HP santri. */
    val PROBLEM_TEXT = mapOf(
        "lokasi" to "Lokasi HP mati atau belum diizinkan.",
        "baterai" to "Baterai aplikasi ini masih dibatasi.",
        "notifikasi" to "Notifikasi aplikasi ini dimatikan.",
        "dns" to "DNS pribadi menyala. Ubah ke Otomatis di Pengaturan > Jaringan.",
        "popup" to "Layar kunci ditahan HP. Izinkan pop-up di latar belakang untuk aplikasi ini.",
    )
}
