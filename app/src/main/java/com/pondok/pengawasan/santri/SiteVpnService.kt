package com.pondok.pengawasan.santri

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.OsConstants
import com.pondok.pengawasan.data.EventLog
import com.pondok.pengawasan.data.RulesStore
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * VPN lokal KHUSUS DNS. Hanya pertanyaan "alamat situs X di mana?" yang lewat sini.
 * Isi halaman, chat, dan data lain tidak pernah masuk ke VPN ini.
 */
class SiteVpnService : VpnService() {
    private var tunnel: ParcelFileDescriptor? = null
    private var workers: ThreadPoolExecutor? = null
    @Volatile private var upstream: InetAddress? = null
    @Volatile private var upstreamAt = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopTunnel()
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                BlockerService.NOTIF_ID,
                BlockerService.notification(this),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED,
            )
        } else {
            startForeground(BlockerService.NOTIF_ID, BlockerService.notification(this))
        }
        if (tunnel == null) startTunnel()
        return START_STICKY
    }

    private fun startTunnel() {
        val descriptor = runCatching {
            Builder()
                .setSession("Pengawasan Pondok")
                .addAddress(ADDRESS, 32)
                .addDnsServer(DNS)
                .addRoute(DNS, 32) // hanya paket ke DNS palsu ini yang masuk VPN
                .allowFamily(OsConstants.AF_INET6)
                .setBlocking(true)
                .establish()
        }.getOrNull()
        if (descriptor == null) {
            stopSelf()
            return
        }
        tunnel = descriptor
        running = true
        val pool = ThreadPoolExecutor(
            8, 8, 10, TimeUnit.SECONDS,
            ArrayBlockingQueue(128),
            ThreadPoolExecutor.DiscardOldestPolicy(),
        )
        workers = pool

        thread(name = "dns-vpn") {
            val input = FileInputStream(descriptor.fileDescriptor)
            val output = FileOutputStream(descriptor.fileDescriptor)
            val buffer = ByteArray(32767)
            try {
                while (tunnel === descriptor) {
                    val length = input.read(buffer)
                    if (length <= 0) continue
                    val query = DnsPacket.parse(buffer, length) ?: continue
                    pool.execute { runCatching { answer(query, output) } }
                }
            } catch (_: Exception) {
                // Terowongan ditutup.
            }
        }
    }

    private fun answer(query: DnsPacket, output: FileOutputStream) {
        val name = query.name
        val store = RulesStore(this)
        val blocked = name == CANARY ||
            (store.pauseRemainingMs() == 0L && isBlocked(name, store.rules.blockedSites))

        // Hanya nama situs yang dicatat, bukan link lengkap.
        if (name != CANARY && query.isAddressQuery && SITE.matches(name)) {
            EventLog.add(this, "site", name)
        }

        val reply = if (blocked) query.notFound() else forward(query.payload) ?: return
        val packet = query.wrap(reply)
        synchronized(output) { output.write(packet) }
    }

    private fun forward(payload: ByteArray): ByteArray? = DatagramSocket().use { socket ->
        protect(socket) // jangan lewat VPN lagi
        socket.soTimeout = 4000
        val server = upstreamDns()
        socket.connect(server, 53)
        socket.send(DatagramPacket(payload, payload.size))
        val buffer = ByteArray(4096)
        val reply = DatagramPacket(buffer, buffer.size)
        socket.receive(reply)
        buffer.copyOf(reply.length)
    }

    /** DNS milik jaringan asli (WiFi/seluler); cadangan 8.8.8.8. */
    private fun upstreamDns(): InetAddress {
        val now = SystemClock.elapsedRealtime()
        upstream?.let { if (now - upstreamAt < 30_000) return it }
        val manager = getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val found = manager.allNetworks.firstNotNullOfOrNull { network ->
            val caps = manager.getNetworkCapabilities(network)
            if (caps == null ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            ) {
                null
            } else {
                manager.getLinkProperties(network)?.dnsServers?.firstOrNull()
            }
        } ?: InetAddress.getByName("8.8.8.8")
        upstream = found
        upstreamAt = now
        return found
    }

    private fun stopTunnel() {
        running = false
        val old = tunnel
        tunnel = null
        runCatching { old?.close() }
        workers?.shutdownNow()
        workers = null
        stopForeground(STOP_FOREGROUND_DETACH) // notifikasi "HP ini dipantau" tetap ada
    }

    override fun onRevoke() {
        stopTunnel()
        stopSelf()
    }

    override fun onDestroy() {
        stopTunnel()
        super.onDestroy()
    }

    companion object {
        private const val ADDRESS = "10.111.0.1"
        private const val DNS = "10.111.0.2"
        private const val ACTION_STOP = "stop"
        /** Firefox mematikan DNS-over-HTTPS kalau nama ini dijawab "tidak ada". */
        private const val CANARY = "use-application-dns.net"
        private val SITE = Regex("([a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?\\.)+[a-z0-9-]{2,63}")

        @Volatile var running = false
            private set

        fun isBlocked(name: String, sites: List<String>) =
            sites.any { name == it || name.endsWith(".$it") }

        /** Nyalakan/matikan sesuai aturan. Izin VPN harus sudah diberikan lewat menu ustadz. */
        fun sync(context: Context) {
            val store = RulesStore(context)
            val wanted = store.mode == RulesStore.MODE_SANTRI && store.rules.vpnEnabled &&
                store.disabledRemainingMs() == 0L
            val intent = Intent(context, SiteVpnService::class.java)
            runCatching {
                if (wanted && !running && VpnService.prepare(context) == null) {
                    context.startForegroundService(intent)
                } else if (!wanted && running) {
                    context.startService(intent.setAction(ACTION_STOP))
                }
            }
        }
    }
}
