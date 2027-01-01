package com.pondok.pengawasan.santri

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Sebagian merek HP menahan aplikasi menyala sendiri sampai "Autostart" diizinkan.
 * Android tidak punya cara resmi untuk menyalakan atau mengeceknya: hanya bisa membukakan halamannya.
 */
object Autostart {
    private val BRANDS = setOf("xiaomi", "redmi", "poco", "oppo", "realme", "oneplus", "vivo", "iqoo", "infinix", "tecno", "itel", "huawei", "honor")

    /** Nama halaman berbeda per merek dan versi, jadi dicoba satu per satu. */
    private val SCREENS = listOf(
        "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
        "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
        "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
        "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
        "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager",
        "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        "com.transsion.phonemaster" to "com.cyin.himgr.autostart.AutoStartActivity",
    )

    fun needed() = Build.MANUFACTURER.lowercase() in BRANDS || Build.BRAND.lowercase() in BRANDS

    /** Kalau tidak ada halaman yang bisa dibuka, tampilkan Info aplikasi. */
    fun open(context: Context) {
        for ((pkg, activity) in SCREENS) {
            val intent = Intent().setComponent(ComponentName(pkg, activity)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return
        }
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            )
        }
    }
}
