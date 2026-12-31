package com.pondok.pengawasan.santri

import android.content.Context
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.ApiException
import com.pondok.pengawasan.data.RulesStore
import com.pondok.pengawasan.data.objects
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/** Pesan santri ke ustadz. Hanya teks yang diketik santri di kolom pesan yang dikirim. */
object Outbox {
    private const val MAX_WAITING = 10

    /** Kirim sekarang (memblokir). Hasil: kalimat untuk santri dan apakah pesannya diterima atau disimpan. */
    @Synchronized
    fun send(context: Context, text: String): Pair<Boolean, String> {
        val store = RulesStore(context)
        val waiting = store.outbox.objects()
        if (waiting.size >= MAX_WAITING) return false to "Masih ada $MAX_WAITING pesan yang menunggu internet."
        val message = JSONObject().put("uid", UUID.randomUUID().toString()).put("text", text)
        return try {
            deliver(store, message)
            true to "Pesan terkirim ke ustadz."
        } catch (e: ApiException) {
            if (e.status in 400..499) {
                false to if (e.status == 404) "Server pondok belum diperbarui. Beri tahu ustadz." else "Gagal: ${e.message}"
            } else {
                keep(store, waiting + message)
            }
        } catch (_: IOException) {
            keep(store, waiting + message)
        }
    }

    private fun keep(store: RulesStore, messages: List<JSONObject>): Pair<Boolean, String> {
        store.outbox = JSONArray(messages)
        return true to "Belum ada sambungan. Pesan disimpan dan dikirim otomatis nanti."
    }

    /** Kirim yang tertunda, dipanggil setiap sinkron. */
    @Synchronized
    fun flush(context: Context) {
        val store = RulesStore(context)
        val waiting = store.outbox.objects().toMutableList()
        while (waiting.isNotEmpty()) {
            try {
                deliver(store, waiting.first())
            } catch (e: ApiException) {
                // Terlalu sering, server lama, atau server bermasalah: coba lagi nanti. Selain itu ditolak permanen.
                if (e.status != 400) return
            } catch (_: IOException) {
                return
            }
            waiting.removeAt(0)
            store.outbox = JSONArray(waiting)
        }
    }

    private fun deliver(store: RulesStore, message: JSONObject) =
        ApiClient(store.serverUrl, store.deviceToken).sendSantriMessage(message.getString("text"), message.getString("uid"))
}
