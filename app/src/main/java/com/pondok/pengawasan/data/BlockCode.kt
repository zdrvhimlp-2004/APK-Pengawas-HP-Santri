package com.pondok.pengawasan.data

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Sandi angka untuk membuka aplikasi terblokir. Disimpan sebagai "salt:hash", sama seperti di server. */
object BlockCode {
    fun isValid(code: String) = code.length in 4..8 && code.all { it in '0'..'9' }

    /** Agak lambat (sengaja). */
    fun create(code: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return hex(salt) + ":" + hex(hash(code, salt))
    }

    fun verify(code: String, stored: String): Boolean = runCatching {
        val (salt, expected) = stored.split(':')
        MessageDigest.isEqual(unhex(expected), hash(code, unhex(salt)))
    }.getOrDefault(false)

    private fun hash(code: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(code.toCharArray(), salt, 20_000, 256))
            .encoded

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun unhex(text: String) = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
