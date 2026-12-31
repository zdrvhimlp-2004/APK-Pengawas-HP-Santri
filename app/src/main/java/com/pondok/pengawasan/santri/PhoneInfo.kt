package com.pondok.pengawasan.santri

import android.annotation.SuppressLint
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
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
    }
}
