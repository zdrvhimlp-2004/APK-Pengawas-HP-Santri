package com.pondok.pengawasan.data

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class ApiException(val status: Int, message: String) : IOException(message)

/** Semua fungsi di sini memblokir: panggil dari thread latar (Dispatchers.IO). */
class ApiClient(baseUrl: String, var token: String = "") {
    val baseUrl: String = normalize(baseUrl)

    fun login(username: String, password: String) {
        val body = JSONObject().put("username", username).put("password", password)
        token = request("POST", "/api/login", body).getString("token")
    }

    fun logout() {
        request("POST", "/api/logout", JSONObject())
    }

    /** Daftarkan HP santri, hasilnya token unik untuk HP itu. */
    fun registerDevice(name: String, owner: String, rules: Rules, hwid: String, info: JSONObject): String =
        request(
            "POST", "/api/devices",
            JSONObject().put("name", name).put("owner", owner).put("rules", rules.toJson())
                .put("hwid", hwid).put("info", info),
        ).getString("token")

    fun setIdentity(deviceId: Int, name: String, owner: String) {
        request("PUT", "/api/devices/$deviceId/identity", JSONObject().put("name", name).put("owner", owner))
    }

    fun report(body: JSONObject): JSONObject = request("POST", "/api/report", body)

    /** Aturan HP ini saja, tanpa mengirim laporan. */
    fun ownRules(): Rules = Rules.fromJson(request("GET", "/api/rules").getJSONObject("rules"))

    fun devices(): List<JSONObject> = request("GET", "/api/devices").getJSONArray("devices").objects()

    /** Satu halaman HP: devices, total, page, pages. */
    fun devicePage(page: Int, query: String): JSONObject =
        request("GET", "/api/devices?page=$page&q=" + URLEncoder.encode(query.trim(), "UTF-8"))

    fun alertPage(page: Int, query: String): JSONObject =
        request("GET", "/api/alerts?page=$page&q=" + URLEncoder.encode(query.trim(), "UTF-8"))

    /** Minta HP santri mengirim lokasi baru. */
    fun locate(id: Int) {
        request("POST", "/api/devices/$id/locate", JSONObject())
    }

    fun device(id: Int): JSONObject = request("GET", "/api/devices/$id")

    fun saveRules(id: Int, rules: Rules) {
        request("PUT", "/api/devices/$id/rules", rules.toJson())
    }

    /** Hasil: items, total, page, pages. from/to dalam milidetik. */
    fun history(id: Int, page: Int = 1, query: String = "", from: Long? = null, to: Long? = null, type: String = ""): JSONObject {
        var path = "/api/devices/$id/history?page=$page"
        if (query.isNotBlank()) path += "&q=" + URLEncoder.encode(query.trim(), "UTF-8")
        if (type.isNotEmpty()) path += "&type=$type"
        if (from != null) path += "&from=$from"
        if (to != null) path += "&to=$to"
        return request("GET", path)
    }

    /** Token khusus yang hanya bisa membaca peringatan, untuk notifikasi di HP ustadz. */
    fun createAlertToken(): String = request("POST", "/api/alert-token", JSONObject()).getString("token")

    fun revokeAlertToken() {
        request("DELETE", "/api/alert-token")
    }

    fun alerts(after: Long = 0): JSONObject = request("GET", "/api/alerts?after=$after")

    fun setClass(deviceId: Int, className: String) {
        request("PUT", "/api/devices/$deviceId/class", JSONObject().put("className", className))
    }

    /** target: "class" atau "all". Hasil: jumlah HP yang aturannya diganti. */
    fun applyRules(deviceId: Int, target: String): Int =
        request("POST", "/api/devices/$deviceId/apply", JSONObject().put("target", target)).getInt("count")

    fun captureRequests(deviceId: Int, page: Int): JSONObject = request("GET", "/api/devices/$deviceId/requests?page=$page")

    fun requestCapture(deviceId: Int, kind: String) {
        request("POST", "/api/devices/$deviceId/requests", JSONObject().put("kind", kind))
    }

    /** status: "ditolak" atau "gagal". */
    fun refuseCapture(id: Long, status: String) {
        request("POST", "/api/requests/$id/status", JSONObject().put("status", status))
    }

    fun uploadCapture(id: Long, file: File, type: String, auto: Boolean = false) {
        val connection = open("POST", "/api/requests/$id/file" + if (auto) "?auto=1" else "")
        try {
            connection.doOutput = true
            connection.readTimeout = 60_000
            connection.setRequestProperty("Content-Type", type)
            connection.setFixedLengthStreamingMode(file.length())
            connection.outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
            val status = connection.responseCode
            if (status !in 200..299) throw ApiException(status, "Gagal mengirim ($status)")
        } finally {
            connection.disconnect()
        }
    }

    /** Foto setelah sandi blokir salah. */
    fun uploadIntruder(file: File, app: String, time: Long) {
        val connection = open("POST", "/api/intruder?time=$time&app=" + URLEncoder.encode(app, "UTF-8"))
        try {
            connection.doOutput = true
            connection.readTimeout = 60_000
            connection.setRequestProperty("Content-Type", "image/jpeg")
            connection.setFixedLengthStreamingMode(file.length())
            connection.outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
            val status = connection.responseCode
            if (status !in 200..299) throw ApiException(status, "Gagal mengirim ($status)")
        } finally {
            connection.disconnect()
        }
    }

    fun deleteHistory(deviceId: Int, ids: Collection<Long>?): Int {
        val body = if (ids == null) JSONObject().put("all", true) else JSONObject().put("ids", org.json.JSONArray(ids))
        return request("POST", "/api/devices/$deviceId/history/delete", body).getInt("count")
    }

    /** ids null = semua peringatan. */
    fun deleteAlerts(ids: Collection<Long>?): Int {
        val body = if (ids == null) JSONObject().put("all", true) else JSONObject().put("ids", org.json.JSONArray(ids))
        return request("POST", "/api/alerts/delete", body).getInt("count")
    }

    /** kind: "text" atau "bell". deviceId null = semua HP. */
    fun sendMessage(deviceId: Int?, kind: String, text: String = "", reply: Boolean = false, must: Boolean = false,
        volume: Int = 100) {
        val path = if (deviceId == null) "/api/broadcast" else "/api/devices/$deviceId/messages"
        request("POST", path, JSONObject().put("kind", kind).put("text", text).put("reply", reply).put("must", must)
            .put("volume", volume))
    }

    /** messageId: nomor pesan wajib balas, 0 = pesan biasa. */
    fun sendReply(text: String, messageId: Long = 0) {
        val body = JSONObject().put("text", text)
        if (messageId != 0L) body.put("messageId", messageId)
        request("POST", "/api/reply", body)
    }

    /** Pesan dari santri. uid sama = kiriman ulang, tidak disimpan dua kali. */
    fun sendSantriMessage(text: String, uid: String) {
        request("POST", "/api/santri-message", JSONObject().put("text", text).put("uid", uid))
    }

    /** Buka kunci wajib balas tanpa menunggu santri membalas. */
    fun cancelMustReply(deviceId: Int) {
        request("DELETE", "/api/devices/$deviceId/must")
    }

    /** Lokasi terakhir satu HP dan keadaan pelacakannya. */
    fun place(deviceId: Int): JSONObject = request("GET", "/api/devices/$deviceId/place")

    fun track(deviceId: Int, on: Boolean) {
        request("POST", "/api/devices/$deviceId/track", JSONObject().put("on", on))
    }

    /** Lokasi terakhir semua HP. */
    fun locations(): List<JSONObject> = request("GET", "/api/locations").getJSONArray("devices").objects()

    /** Dipakai HP santri saat dilacak. Hasil: sisa waktu pelacakan (ms), 0 = selesai. */
    fun track(body: JSONObject): Long = request("POST", "/api/track", body).optLong("track")

    fun replies(deviceId: Int, page: Int): JSONObject = request("GET", "/api/devices/$deviceId/replies?page=$page")

    /** Pesan semua santri. status: "belum" atau "sudah" dijawab. */
    fun inbox(status: String, page: Int): JSONObject = request("GET", "/api/inbox?status=$status&page=$page")

    fun deleteReply(id: Long) {
        request("DELETE", "/api/replies/$id")
    }

    /** minutes: 0 = aktifkan lagi, -1 = sampai diaktifkan lagi. */
    fun pause(deviceId: Int, minutes: Int) {
        request("POST", "/api/devices/$deviceId/pause", JSONObject().put("minutes", minutes))
    }

    fun sendVoice(deviceId: Int?, file: File, reply: Boolean = false, must: Boolean = false, volume: Int = 100) {
        val connection = open("POST", "/api/devices/${deviceId ?: "all"}/voice" +
            "?reply=${if (reply) 1 else 0}&must=${if (must) 1 else 0}&volume=$volume")
        try {
            connection.doOutput = true
            connection.readTimeout = 60_000
            connection.setRequestProperty("Content-Type", "audio/mp4")
            connection.setFixedLengthStreamingMode(file.length())
            connection.outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
            val status = connection.responseCode
            if (status !in 200..299) throw ApiException(status, "Gagal mengirim ($status)")
        } finally {
            connection.disconnect()
        }
    }

    fun messageFile(id: Long): ByteArray {
        val connection = open("GET", "/api/messages/$id/file")
        try {
            val status = connection.responseCode
            if (status != 200) throw ApiException(status, "Pesan tidak ada")
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }

    fun messageDone(id: Long): JSONObject = request("POST", "/api/messages/$id/done", JSONObject())

    fun downloadCapture(id: Long): ByteArray {
        val connection = open("GET", "/api/requests/$id/file")
        try {
            val status = connection.responseCode
            if (status != 200) throw ApiException(status, "File tidak ada atau sudah dihapus")
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }

    private fun open(method: String, path: String): HttpURLConnection {
        val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.instanceFollowRedirects = false
        if (token.isNotEmpty()) connection.setRequestProperty("Authorization", "Bearer $token")
        return connection
    }

    fun deleteCapture(id: Long) {
        request("DELETE", "/api/requests/$id")
    }

    fun deleteDevice(id: Int) {
        request("DELETE", "/api/devices/$id")
    }

    private fun request(method: String, path: String, body: JSONObject? = null): JSONObject {
        val connection = open(method, path)
        try {
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (status !in 200..299) throw ApiException(status, json?.optString("error") ?: "Gagal ($status)")
            return json ?: throw ApiException(status, "Jawaban server tidak dikenali")
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        fun normalize(url: String): String {
            val clean = url.trim().trimEnd('/')
            return if (clean.startsWith("http://") || clean.startsWith("https://")) clean else "https://$clean"
        }
    }
}
