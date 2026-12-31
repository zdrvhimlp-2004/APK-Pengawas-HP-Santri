package com.pondok.pengawasan

import com.pondok.pengawasan.santri.DnsPacket
import com.pondok.pengawasan.santri.LockSchedule
import com.pondok.pengawasan.santri.SiteVpnService
import com.pondok.pengawasan.santri.VoiceAlarm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    @Test
    fun jadwalSiang() {
        val ngaji = LockSchedule("Ngaji", "16:00", "17:30", listOf(1))
        assertTrue(ngaji.isActive(1, 16 * 60))
        assertFalse(ngaji.isActive(1, 17 * 60 + 30))
        assertFalse(ngaji.isActive(2, 16 * 60))
    }

    @Test
    fun jadwalLewatTengahMalam() {
        val tidur = LockSchedule("Tidur", "22:00", "04:00", listOf(7))
        assertTrue(tidur.isActive(7, 23 * 60))
        assertTrue(tidur.isActive(1, 3 * 60)) // Senin dini hari, mulai dari Ahad malam
        assertFalse(tidur.isActive(7, 3 * 60))
        assertFalse(tidur.isActive(1, 23 * 60))
    }

    @Test
    fun alarmBerikutnya() {
        val wib = 420
        val kamis = 1_767_225_600_000L - 7 * 3_600_000L // Kamis 1 Januari 2026 00:00 WIB
        val jam = 3_600_000L
        val subuh = VoiceAlarm("Bangun", "04:00", listOf(4, 5), 5)
        assertEquals(kamis + 4 * jam, subuh.next(kamis, wib))
        assertEquals(kamis + 28 * jam, subuh.next(kamis + 4 * jam, wib)) // tepat berbunyi: lanjut Jumat
        assertEquals(kamis + 7 * 24 * jam + 4 * jam, subuh.next(kamis + 28 * jam, wib)) // Kamis depan
        assertNull(subuh.copy(enabled = false).next(kamis, wib))
        val terus = subuh.copy(repeat = 0)
        val lain = VoiceAlarm("Ngaji", "05:00", listOf(4), 1)
        assertEquals(kamis + 4 * jam, VoiceAlarm.nextOf(listOf(lain, terus), kamis, wib))
        assertEquals(listOf(subuh, terus), VoiceAlarm.dueAt(listOf(terus, lain, subuh), kamis + 4 * jam, wib))
    }

    @Test
    fun situsDanSubdomain() {
        val sites = listOf("contoh.com")
        assertTrue(SiteVpnService.isBlocked("contoh.com", sites))
        assertTrue(SiteVpnService.isBlocked("m.contoh.com", sites))
        assertFalse(SiteVpnService.isBlocked("bukancontoh.com", sites))
    }

    @Test
    fun paketDns() {
        val dns = byteArrayOf(0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0) +
            byteArrayOf(6) + "Contoh".toByteArray() + byteArrayOf(3) + "com".toByteArray() +
            byteArrayOf(0, 0, 1, 0, 1)
        val packet = ByteArray(28 + dns.size)
        packet[0] = 0x45
        packet[9] = 17
        packet[21] = 100 // port asal
        packet[23] = 53
        packet[25] = (8 + dns.size).toByte()
        dns.copyInto(packet, 28)

        val query = DnsPacket.parse(packet, packet.size)!!
        assertEquals("contoh.com", query.name)
        assertTrue(query.isAddressQuery)
        val reply = query.wrap(query.notFound())
        assertEquals(53, reply[21].toInt())
        assertEquals(100, reply[23].toInt())
        assertEquals(3, reply[31].toInt() and 0x0F) // NXDOMAIN
        assertNull(DnsPacket.parse(packet, 20))
    }
}
