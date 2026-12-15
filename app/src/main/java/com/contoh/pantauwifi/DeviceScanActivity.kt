package com.contoh.pantauwifi

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.content.Intent
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Memindai perangkat yang aktif di jaringan WiFi yang SEDANG DIPAKAI HP INI,
 * dan mencoba melengkapi namanya lewat mDNS (iPhone/printer/Chromecast biasanya
 * menyiarkan nama lewat ini; banyak HP Android tidak, jadi sebagian nama
 * wajar tidak ditemukan). Tidak bisa melihat perangkat di jaringan lain atau lokasinya.
 */
class DeviceScanActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var adapter: ArrayAdapter<String>
    private var pool: ExecutorService? = null

    private lateinit var store: DeviceStore
    private data class Row(val key: String, val ip: String, val name: String, val mac: String, val vendor: String)
    private val rows = mutableListOf<Row>()

    private val mdnsTypes = listOf(
        "_device-info._tcp.", "_airplay._tcp.", "_googlecast._tcp.",
        "_raop._tcp.", "_http._tcp.", "_ipp._tcp.", "_workstation._tcp."
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_scan)
        findViewById<TextView>(R.id.backButton).setOnClickListener { finish() }
        store = DeviceStore(this)
        adapter = ArrayAdapter(this, R.layout.item_device, R.id.deviceText, mutableListOf())
        val list = findViewById<ListView>(R.id.list)
        list.adapter = adapter
        list.onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
            val row = rows.getOrNull(position) ?: return@OnItemClickListener
            startActivity(Intent(this, DeviceDetailActivity::class.java).apply {
                putExtra("key", row.key)
                putExtra("ip", row.ip)
                putExtra("name", row.name)
                putExtra("mac", row.mac)
                putExtra("vendor", row.vendor)
            })
        }
        findViewById<Button>(R.id.startScan).setOnClickListener { startScan(it as Button) }
    }

    override fun onDestroy() {
        pool?.shutdownNow()
        super.onDestroy()
    }

    private fun localBaseIp(): String? {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(network) ?: return null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
        val link = cm.getLinkProperties(network) ?: return null
        val ip = link.linkAddresses.firstOrNull { it.address is Inet4Address }?.address?.hostAddress
            ?: return null
        return ip.substringBeforeLast('.')
    }

    /** Membaca tabel ARP kernel untuk mencocokkan MAC dari IP. Tidak selalu bisa dibaca di Android baru. */
    private fun macFor(ip: String): String? = try {
        File("/proc/net/arp").readLines().drop(1).firstOrNull { it.startsWith("$ip ") }
            ?.split(Regex("\\s+"))?.getOrNull(3)
            ?.takeIf { it != "00:00:00:00:00:00" }
    } catch (e: Exception) {
        null
    }

    /** Mencoba NetBIOS Name Service (port 137 UDP) - biasanya hanya dijawab laptop/PC Windows. */
    private fun nbnsName(ip: String): String? = try {
        DatagramSocket().use { socket ->
            socket.soTimeout = 300
            val query = byteArrayOf(
                0x82.toByte(), 0x94.toByte(), 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                0x20,
                0x43, 0x4B, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
                0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
                0x00,
                0x00, 0x21,
                0x00, 0x01
            )
            val addr = InetAddress.getByName(ip)
            socket.send(DatagramPacket(query, query.size, addr, 137))
            val buf = ByteArray(512)
            socket.receive(DatagramPacket(buf, buf.size))
            parseNbns(buf)
        }
    } catch (e: Exception) {
        null
    }

    private fun parseNbns(buf: ByteArray): String? {
        if (buf.size < 58) return null
        val numNames = buf[56].toInt() and 0xFF
        var offset = 57
        var result: String? = null
        for (i in 0 until numNames) {
            if (offset + 18 > buf.size) break
            val name = String(buf, offset, 15, Charsets.US_ASCII).trim(' ', '\u0000')
            val suffix = buf[offset + 15].toInt() and 0xFF
            if (name.isNotBlank()) {
                if (result == null || suffix == 0x00) result = name
            }
            offset += 18
        }
        return result
    }

    /** Mengambil judul halaman web perangkat jika ia punya server web sendiri (router/printer/smart TV). */
    private fun httpTitle(ip: String): String? = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(ip, 80), 250)
            socket.soTimeout = 300
            socket.getOutputStream().write("GET / HTTP/1.0\r\nHost: $ip\r\n\r\n".toByteArray())
            val resp = socket.getInputStream().bufferedReader().readText()
            Regex("<title>(.*?)</title>", RegexOption.IGNORE_CASE)
                .find(resp)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
        }
    } catch (e: Exception) {
        null
    }

    /**
     * Dicek lewat program `ping` bawaan sistem (sama seperti tombol "Tes Ping"), bukan
     * API Java biasa. Alasannya: API Java/soket aplikasi di Android tidak punya izin
     * mengirim ICMP sungguhan, jadi sebelumnya ia hanya mendeteksi perangkat yang
     * kebetulan punya PORT TERBUKA (laptop/Mac sering begitu karena berbagi file/AirDrop),
     * sementara HP yang tidak punya port terbuka lolos dari deteksi padahal hidup.
     * Program ping sistem punya izin ICMP yang sebenarnya sehingga HP pun tetap terdeteksi.
     */
    private fun isUp(ip: String): Boolean {
        // 3x percobaan: iPhone (dan sebagian HP lain) kerap membuat radio WiFi-nya
        // "tidur" sejenak saat layar mati demi hemat baterai, jadi satu ping saja
        // sering lewat tepat saat radionya belum bangun. Beberapa kali percobaan
        // memperbesar peluang menangkapnya saat aktif, meski tetap tidak 100% pasti
        // kalau perangkatnya sudah lama tidak disentuh.
        val pinged = try {
            val p = ProcessBuilder("ping", "-c", "3", "-W", "1", ip).redirectErrorStream(true).start()
            p.waitFor(4000, TimeUnit.MILLISECONDS) && p.exitValue() == 0
        } catch (e: Exception) {
            false
        }
        if (pinged) return true
        // Cadangan untuk perangkat yang memblokir ICMP tapi tetap punya port terbuka.
        val addr = InetAddress.getByName(ip)
        for (port in intArrayOf(80, 443, 445, 22, 8080)) {
            try {
                Socket().use { it.connect(InetSocketAddress(addr, port), 120); return true }
            } catch (e: Exception) { /* port tertutup atau tidak ada respons, coba port lain */ }
        }
        return false
    }

    /** Menyiarkan browse mDNS selama durationMs, lalu mengembalikan peta IP -> nama yang ditemukan. */
    private fun scanMdns(durationMs: Long, callback: (Map<String, String>) -> Unit) {
        val nsd = getSystemService(Context.NSD_SERVICE) as NsdManager
        val found = ConcurrentHashMap<String, String>()
        val listeners = mdnsTypes.map { type ->
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String?) {}
                override fun onServiceFound(service: NsdServiceInfo) {
                    try {
                        nsd.resolveService(service, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(si: NsdServiceInfo?, errorCode: Int) {}
                            override fun onServiceResolved(si: NsdServiceInfo) {
                                si.host?.hostAddress?.let { found[it] = si.serviceName }
                            }
                        })
                    } catch (e: Exception) { /* abaikan, lanjut ke layanan berikutnya */ }
                }
                override fun onServiceLost(service: NsdServiceInfo?) {}
                override fun onDiscoveryStopped(serviceType: String?) {}
                override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            }
            try { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) } catch (e: Exception) {}
            listener
        }
        handler.postDelayed({
            listeners.forEach { try { nsd.stopServiceDiscovery(it) } catch (e: Exception) {} }
            handler.postDelayed({ callback(found) }, 400)
        }, durationMs)
    }

    private fun startScan(button: Button) {
        val base = localBaseIp()
        val progress = findViewById<TextView>(R.id.progress)
        if (base == null) {
            progress.text = "Tidak terhubung ke WiFi."
            return
        }
        button.isEnabled = false
        adapter.clear()
        rows.clear()
        progress.text = "Mencari nama perangkat (mDNS)..."

        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("pantauwifi-mdns").apply { setReferenceCounted(true); acquire() }

        scanMdns(3000) { mdnsNames ->
            try { lock.release() } catch (e: Exception) {}
            runPingSweep(base, mdnsNames, button, progress)
        }
    }

    private fun runPingSweep(base: String, mdnsNames: Map<String, String>, button: Button, progress: TextView) {
        val done = AtomicInteger(0)
        val seenKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        progress.text = "Memindai 0/254..."
        // Tiap pengecekan menjalankan proses `ping` sendiri (3x percobaan, bisa sampai ~4 detik),
        // jadi paralel dijaga secukupnya agar tidak memberatkan HP kelas bawah tapi tetap wajar durasinya.
        val executor = Executors.newFixedThreadPool(32)
        pool = executor
        for (host in 1..254) {
            executor.execute {
                val ip = "$base.$host"
                val found = try { isUp(ip) } catch (e: Exception) { false }
                if (found) {
                    val mac = macFor(ip) ?: "-"
                    val vendor = VendorLookup.vendorFor(mac)
                    val key = store.keyFor(ip, mac)
                    val name = store.labelFor(key)
                        ?: mdnsNames[ip]
                        ?: (try { InetAddress.getByName(ip).canonicalHostName.takeIf { it != ip } } catch (e: Exception) { null })
                        ?: nbnsName(ip)
                        ?: httpTitle(ip)
                        ?: (if (vendor != "Tidak diketahui" && vendor != "-") "Perangkat $vendor" else "Perangkat tidak dikenal")
                    seenKeys.add(key)
                    store.recordSeen(key, ip, System.currentTimeMillis())
                    handler.post {
                        rows.add(Row(key, ip, name, mac, vendor))
                        adapter.add("$ip   ·   $name\n$vendor  •  MAC $mac")
                    }
                }
                val n = done.incrementAndGet()
                handler.post { progress.text = "Memindai $n/254..." }
            }
        }
        executor.shutdown()
        Thread {
            executor.awaitTermination(60, TimeUnit.SECONDS)
            store.recordMissing(seenKeys, System.currentTimeMillis())
            handler.post {
                button.isEnabled = true
                progress.text = "Selesai. Ditemukan ${adapter.count} perangkat aktif. Ketuk salah satu untuk detail riwayatnya."
            }
        }.start()
    }
}
