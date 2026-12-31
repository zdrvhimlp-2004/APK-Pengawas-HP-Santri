package com.pondok.pengawasan.data

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * PIN ustadz. Yang disimpan hanya hash + salt, bukan PIN asli.
 * Setiap 5 kali salah, input dikunci: 1 menit, 5 menit, 15 menit, lalu 60 menit.
 * verify() agak lambat (sengaja), panggil dari thread latar.
 */
class PinManager(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("pin", Context.MODE_PRIVATE)

    sealed interface Result {
        data object Benar : Result
        data class Salah(val sisaPercobaan: Int) : Result
        data class Terkunci(val detik: Long) : Result
    }

    fun hasPin(): Boolean = prefs.contains("hash")

    fun setPin(pin: String) {
        require(isValid(pin)) { "PIN harus 6-8 angka" }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.edit()
            .putString("salt", encode(salt))
            .putString("hash", encode(hash(pin, salt)))
            .remove("fails")
            .remove("lock_ms")
            .apply()
    }

    fun verify(pin: String): Result {
        val locked = lockRemainingMs()
        if (locked > 0) return Result.Terkunci((locked + 999) / 1000)

        val salt = decode(prefs.getString("salt", null) ?: return Result.Salah(0))
        val expected = decode(prefs.getString("hash", null) ?: return Result.Salah(0))

        if (MessageDigest.isEqual(expected, hash(pin, salt))) {
            prefs.edit().remove("fails").remove("lock_ms").apply()
            return Result.Benar
        }

        val fails = prefs.getInt("fails", 0) + 1
        val editor = prefs.edit().putInt("fails", fails)
        if (fails % MAX_TRIES == 0) {
            val level = (fails / MAX_TRIES - 1).coerceAtMost(LOCK_MINUTES.lastIndex)
            val duration = LOCK_MINUTES[level] * 60_000L
            editor.putLong("lock_ms", duration)
                .putLong("lock_start", SystemClock.elapsedRealtime())
                .putInt("lock_boot", bootCount())
                .commit()
            return Result.Terkunci(duration / 1000)
        }
        editor.commit()
        return Result.Salah(MAX_TRIES - fails % MAX_TRIES)
    }

    private fun lockRemainingMs(): Long {
        val duration = prefs.getLong("lock_ms", 0L)
        if (duration == 0L) return 0L
        // HP di-restart saat terkunci: hitungan kunci diulang dari awal.
        if (prefs.getInt("lock_boot", -1) != bootCount()) {
            prefs.edit()
                .putLong("lock_start", SystemClock.elapsedRealtime())
                .putInt("lock_boot", bootCount())
                .commit()
        }
        val passed = SystemClock.elapsedRealtime() - prefs.getLong("lock_start", 0L)
        return (duration - passed).coerceAtLeast(0L)
    }

    private fun bootCount() =
        Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0)

    private fun hash(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pin.toCharArray(), salt, 120_000, 256))
            .encoded

    private fun encode(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun decode(s: String) = Base64.decode(s, Base64.NO_WRAP)

    companion object {
        private const val MAX_TRIES = 5
        private val LOCK_MINUTES = listOf(1, 5, 15, 60)

        fun isValid(pin: String) = pin.length in 6..8 && pin.all { it in '0'..'9' }
    }
}
