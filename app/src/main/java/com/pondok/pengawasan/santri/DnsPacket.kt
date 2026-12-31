package com.pondok.pengawasan.santri

/** Satu pertanyaan DNS di dalam paket IPv4 + UDP. Murni Kotlin, bisa dites di komputer. */
class DnsPacket private constructor(
    private val sourceIp: ByteArray,
    private val destIp: ByteArray,
    private val sourcePort: Int,
    private val destPort: Int,
    val payload: ByteArray,
    val name: String,
    private val questionEnd: Int,
    private val type: Int,
) {
    /** true untuk pertanyaan alamat (A, AAAA, HTTPS). */
    val isAddressQuery get() = type == 1 || type == 28 || type == 65

    /** Jawaban "situs tidak ada" (NXDOMAIN). */
    fun notFound(): ByteArray {
        val reply = payload.copyOf(questionEnd)
        reply[2] = (0x80 or (payload[2].toInt() and 0x79)).toByte() // ini jawaban
        reply[3] = 0x83.toByte() // recursion tersedia, kode 3 = NXDOMAIN
        for (i in 6..11) reply[i] = 0 // tidak ada record tambahan
        return reply
    }

    /** Bungkus jawaban DNS jadi paket IPv4 + UDP, alamat asal dan tujuan dibalik. */
    fun wrap(dns: ByteArray): ByteArray {
        val total = 28 + dns.size
        val p = ByteArray(total)
        p[0] = 0x45
        put16(p, 2, total)
        p[8] = 64 // TTL
        p[9] = 17 // UDP
        destIp.copyInto(p, 12)
        sourceIp.copyInto(p, 16)
        var sum = 0
        for (i in 0 until 20 step 2) sum += get16(p, i)
        while (sum > 0xFFFF) sum = (sum and 0xFFFF) + (sum shr 16)
        put16(p, 10, sum.inv() and 0xFFFF)
        put16(p, 20, destPort)
        put16(p, 22, sourcePort)
        put16(p, 24, 8 + dns.size) // checksum UDP 0 = tidak dipakai (boleh di IPv4)
        dns.copyInto(p, 28)
        return p
    }

    companion object {
        private fun get16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)

        private fun put16(b: ByteArray, i: Int, value: Int) {
            b[i] = (value shr 8).toByte()
            b[i + 1] = value.toByte()
        }

        /** null kalau bukan pertanyaan DNS yang dikenali. */
        fun parse(data: ByteArray, length: Int): DnsPacket? {
            if (length < 28 || (data[0].toInt() and 0xF0) != 0x40) return null
            val header = (data[0].toInt() and 0x0F) * 4
            if (header < 20 || data[9].toInt() != 17 || length < header + 8 + 12) return null
            val destPort = get16(data, header + 2)
            if (destPort != 53) return null
            val udpLength = get16(data, header + 4)
            if (udpLength < 8 + 12 || header + udpLength > length) return null
            val dns = data.copyOfRange(header + 8, header + udpLength)
            if ((dns[2].toInt() and 0x80) != 0 || get16(dns, 4) != 1) return null

            var i = 12
            val name = StringBuilder()
            while (true) {
                if (i >= dns.size) return null
                val size = dns[i].toInt() and 0xFF
                i++
                if (size == 0) break
                if (size > 63 || i + size > dns.size) return null
                if (name.isNotEmpty()) name.append('.')
                name.append(String(dns, i, size, Charsets.US_ASCII))
                i += size
                if (name.length > 253) return null
            }
            if (i + 4 > dns.size) return null

            return DnsPacket(
                data.copyOfRange(12, 16),
                data.copyOfRange(16, 20),
                get16(data, header),
                destPort,
                dns,
                name.toString().lowercase(),
                i + 4,
                get16(dns, i),
            )
        }
    }
}
