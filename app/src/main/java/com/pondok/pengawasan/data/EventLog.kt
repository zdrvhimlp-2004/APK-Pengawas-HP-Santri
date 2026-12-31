package com.pondok.pengawasan.data

import android.content.Context
import org.json.JSONObject
import java.io.File

/** Antrean laporan yang belum terkirim. Satu baris = satu kejadian. */
object EventLog {
    private const val MAX_EVENTS = 1000
    private const val SEND_AT_ONCE = 400
    private val recent = HashMap<String, Long>()

    private fun file(context: Context) = File(context.filesDir, "events.jsonl")

    /** type: "app", "site", atau "blocked". Nama yang sama dalam 5 menit hanya dicatat sekali. */
    @Synchronized
    fun add(context: Context, type: String, name: String) {
        val store = RulesStore(context)
        if (store.deviceToken.isEmpty() || name.isBlank() || store.disabledRemainingMs() > 0) return
        val now = store.now()
        val key = "$type:$name"
        if (now - (recent[key] ?: 0L) < 5 * 60_000L) return
        if (recent.size > 500) recent.clear()
        recent[key] = now

        val f = file(context)
        f.appendText(JSONObject().put("type", type).put("name", name.take(100)).put("time", now).toString() + "\n")
        if (f.length() > 200_000) {
            f.writeText(f.readLines().takeLast(MAX_EVENTS).joinToString("") { "$it\n" })
        }
    }

    @Synchronized
    fun peek(context: Context): List<String> =
        file(context).let { if (it.exists()) it.readLines().take(SEND_AT_ONCE) else emptyList() }

    /** Hapus yang sudah berhasil terkirim. */
    @Synchronized
    fun remove(context: Context, sent: List<String>) {
        val f = file(context)
        if (!f.exists() || sent.isEmpty()) return
        val done = sent.toHashSet()
        f.writeText(f.readLines().filterNot { it in done }.joinToString("") { "$it\n" })
    }

    @Synchronized
    fun clear(context: Context) {
        file(context).delete()
        File(context.filesDir, "intruder").deleteRecursively()
        recent.clear()
    }
}
