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
import java.util.Locale

/**
 * Memindai perangkat yang merespons pada jaringan WiFi aktif.
 * Untuk eduroam kampus, bila HP mendapat alamat 10.24.16.x atau 10.24.24.x,
 * pemindaian mencakup kedua rentang /24 tersebut. Jangkauan tetap bergantung
 * pada routing dan kebijakan firewall/client isolation jaringan kampus.
 */
class DeviceScanActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var adapter: ArrayAdapter<String>
    private var pool: ExecutorService? = null

    private lateinit var store: DeviceStore
    private data class Row(val key: String, val ip: String, val name: String, val mac: String, val vendor: String, val type: String)
    private data class HostProbe(val pingResponded: Boolean, val openPorts: Set<Int>)
    private val rows = mutableListOf<Row>()

    private val mdnsTypes = listOf(
        "_device-info._tcp.", "_airplay._tcp.", "_googlecast._tcp.",
        "_raop._tcp.", "_http._tcp.", "_ipp._tcp.", "_workstation._tcp.",
        "_smb._tcp.", "_ssh._tcp.", "_printer._tcp."
    )

    // Port umum dipakai sebagai petunjuk jenis perangkat; tidak ada percobaan login.
    private val fingerprintPorts = intArrayOf(
        22, 23, 53, 80, 139, 443, 445, 515, 554, 631,
        7000, 8008, 8009, 8080, 8443, 9100, 62078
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
                putExtra("type", row.type)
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

    /**
     * eduroam kampus yang digunakan memiliki dua rentang yang ingin dipantau.
     * Saat HP berada di salah satunya, sertakan keduanya. Untuk WiFi lain,
     * pemindaian tetap terbatas ke subnet /24 tempat HP mendapat alamat IP.
     */
    private fun scanBases(localBase: String): List<String> {
        val campusBases = listOf("10.24.16", "10.24.24")
        return if (localBase in campusBases) campusBases else listOf(localBase)
    }

    /** Membaca tabel ARP kernel untuk mencocokkan MAC dari IP. Tidak selalu bisa dibaca di Android baru. */
    private fun macFor(ip: String): String? = try {
        File("/proc/net/arp").readLines().drop(1)
            .asSequence()
            .map { it.trim().split(Regex("\\s+")) }
            .firstOrNull { it.size >= 4 && it[0] == ip }
            ?.get(3)
            ?.takeIf { it.matches(Regex("[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}")) && it != "00:00:00:00:00:00" }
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
    /**
     * Memeriksa host aktif dan mencatat layanan TCP yang terbuka sebagai petunjuk
     * jenis perangkat. Pemeriksaan ini tidak mencoba login atau mengirim kredensial.
     */
    private fun probeHost(ip: String): HostProbe? {
        val pingResponded = try {
            val process = ProcessBuilder("ping", "-c", "2", "-W", "1", ip)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(2600, TimeUnit.MILLISECONDS)
            if (!finished) process.destroyForcibly()
            finished && process.exitValue() == 0
        } catch (e: Exception) {
            false
        }

        val openPorts = linkedSetOf<Int>()
        fingerprintPorts.forEach { port ->
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(ip, port), 90)
                    openPorts.add(port)
                }
            } catch (e: Exception) {
                // Port tertutup atau difilter.
            }
        }

        return if (pingResponded || openPorts.isNotEmpty()) {
            HostProbe(pingResponded, openPorts)
        } else {
            null
        }
    }

    /** Reverse DNS kadang menyediakan hostname saat mDNS/NetBIOS tidak aktif. */
    private fun reverseDnsName(ip: String): String? = try {
        val host = InetAddress.getByName(ip).canonicalHostName.trim().trimEnd('.')
        host.takeIf {
            it.isNotBlank() &&
                it != ip &&
                !it.endsWith(".in-addr.arpa", ignoreCase = true) &&
                !it.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}"))
        }
    } catch (e: Exception) {
        null
    }

    /**
     * Mengklasifikasikan perangkat hanya dari petunjuk layanan dan hostname.
     * Port tunggal yang umum (mis. HTTP/SSH) tidak cukup untuk menyimpulkan
     * merek atau kelas perangkat tertentu, sehingga hasil dibuat konservatif.
     */
    private fun classifyDeviceType(
        ports: Set<Int>,
        serviceName: String?,
        hostName: String?
    ): String {
        val service = serviceName.orEmpty().lowercase(Locale.ROOT)
        val host = hostName.orEmpty().lowercase(Locale.ROOT)
        val combined = "$service $host"

        return when {
            service.contains("printer") || service.contains("_ipp") ||
                combined.contains("printer") || combined.contains("print") ||
                ports.any { it in setOf(515, 631, 9100) } ->
                "Printer"

            service.contains("googlecast") || service.contains("chromecast") ||
                combined.contains("chromecast") || combined.contains("google-home") ||
                combined.contains("nest") || ports.containsAll(setOf(8008, 8009)) ->
                "Perangkat streaming"

            service.contains("airplay") || service.contains("raop") ||
                combined.contains("apple-tv") || combined.contains("homepod") ->
                "Perangkat Apple"

            combined.contains("iphone") || combined.contains("ipad") ||
                combined.contains("android") || combined.contains("galaxy") ||
                combined.contains("pixel") || combined.contains("redmi") ||
                combined.contains("xiaomi") || combined.contains("oppo") ||
                combined.contains("vivo") ->
                "Ponsel / tablet"

            combined.contains("windows") || combined.contains("desktop-") ||
                combined.contains("laptop") || combined.contains("notebook") ||
                combined.contains("macbook") || combined.contains("imac") ||
                service.contains("_workstation") ->
                "Komputer"

            combined.contains("synology") || combined.contains("qnap") ||
                combined.contains("nas") || ports.containsAll(setOf(139, 445)) ->
                "Penyimpanan jaringan"

            combined.contains("hikvision") || combined.contains("dahua") ||
                combined.contains("ip-camera") || combined.contains("camera") ||
                combined.contains("webcam") ->
                "Kamera jaringan"

            service.contains("smb") || ports.containsAll(setOf(139, 445)) ->
                "Komputer / berbagi file"

            ports.contains(554) ->
                "Perangkat video"

            ports.contains(53) ->
                "Server DNS"

            ports.contains(22) ->
                "Perangkat dengan SSH"

            ports.any { it in setOf(80, 443, 8080, 8443) } ->
                "Perangkat dengan layanan web"

            else ->
                "Perangkat jaringan"
        }
    }

    /**
     * Hasil scan hanya ditampilkan jika ada nama/hostname atau jenis yang
     * cukup spesifik. Vendor/MAC tidak dipakai untuk meloloskan perangkat.
     */
    private fun hasUsefulIdentity(
        customLabel: String?,
        hostName: String?,
        deviceType: String
    ): Boolean {
        if (!customLabel.isNullOrBlank()) return true
        if (!hostName.isNullOrBlank()) return true

        return deviceType in setOf(
            "Printer",
            "Perangkat streaming",
            "Perangkat Apple",
            "Ponsel / tablet",
            "Komputer",
            "Penyimpanan jaringan",
            "Kamera jaringan",
            "Komputer / berbagi file",
            "Perangkat video",
            "Server DNS"
        )
    }

    private fun usefulServiceName(value: String?): String? {
        val name = value?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val normalized = name.lowercase(Locale.ROOT)
        if (normalized in setOf("_http", "_ipp", "_ssh", "_smb", "_printer", "_workstation")) return null
        return name.take(64)
    }

    /**
     * Daftar hanya menampilkan perangkat dengan identitas yang cukup berguna.
     * Kategori umum seperti "layanan web", "MAC privat", atau "hostname tidak tersedia"
     * sengaja disembunyikan agar hasil pemindaian tidak dipenuhi entri "tidak dikenal".
     */
    private fun hasUsefulIdentity(
        customLabel: String?,
        hostName: String?,
        vendor: String,
        deviceType: String
    ): Boolean {
        if (!customLabel.isNullOrBlank()) return true
        if (!hostName.isNullOrBlank()) return true

        val hasKnownVendor = vendor.isNotBlank() &&
            vendor != "-" &&
            vendor != "Tidak diketahui" &&
            vendor != "MAC privat/lokal"
        if (hasKnownVendor) return true

        return deviceType.startsWith("Printer jaringan") ||
            deviceType.startsWith("Perangkat streaming / Chromecast") ||
            deviceType.startsWith("Perangkat Apple / AirPlay") ||
            deviceType.startsWith("Kamera IP / perangkat video") ||
            deviceType.startsWith("Komputer / penyimpanan jaringan")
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
        val localBase = localBaseIp()
        val progress = findViewById<TextView>(R.id.progress)
        if (localBase == null) {
            progress.text = "Tidak terhubung ke WiFi."
            return
        }
        val bases = scanBases(localBase)
        button.isEnabled = false
        adapter.clear()
        rows.clear()
        val targetLabel = bases.joinToString(" dan ") { "$it.x" }
        progress.text = "Menyiapkan pemindaian $targetLabel..."

        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("pantauwifi-mdns").apply { setReferenceCounted(true); acquire() }

        scanMdns(3000) { mdnsNames ->
            try { lock.release() } catch (e: Exception) {}
            runPingSweep(bases, mdnsNames, button, progress)
        }
    }

    private fun runPingSweep(
        bases: List<String>,
        mdnsNames: Map<String, String>,
        button: Button,
        progress: TextView
    ) {
        val done = AtomicInteger(0)
        val visibleCount = AtomicInteger(0)
        val hiddenUnknownCount = AtomicInteger(0)
        val seenKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        // Hanya subnet yang terbukti memiliki setidaknya satu host yang merespons
        // dipakai untuk pembaruan status offline; subnet tanpa respons bisa diblokir kampus.
        val responsivePrefixes = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val totalTargets = bases.size * 254
        val targetLabel = bases.joinToString(" + ") { "$it.x" }
        progress.text = "Memindai $targetLabel · 0/$totalTargets..."

        // 32 worker menjaga pemindaian paralel tetap wajar untuk ponsel.
        val executor = Executors.newFixedThreadPool(32)
        pool = executor
        bases.forEach { base ->
            for (host in 1..254) {
                executor.execute {
                    val ip = "$base.$host"
                    val probe = try { probeHost(ip) } catch (e: Exception) { null }
                    if (probe != null) {
                        responsivePrefixes.add(base)
                        val mac = macFor(ip) ?: "-"
                        val vendor = VendorLookup.vendorFor(mac)
                        val key = store.keyFor(ip, mac)
                        val serviceName = usefulServiceName(mdnsNames[ip])
                        val discoveredHostName = serviceName
                            ?: nbnsName(ip)
                            ?: reverseDnsName(ip)
                            ?: httpTitle(ip)
                        val deviceType = classifyDeviceType(probe.openPorts, serviceName, discoveredHostName)
                        val customLabel = store.labelFor(key)
                        val name = customLabel ?: discoveredHostName ?: deviceType

                        // Semua host yang merespons tetap dicatat untuk riwayat/status.
                        // Hanya perangkat yang identitasnya berguna dimasukkan ke daftar UI.
                        seenKeys.add(key)
                        store.recordSeen(key, ip, System.currentTimeMillis())
                        if (hasUsefulIdentity(customLabel, discoveredHostName, deviceType)) {
                            visibleCount.incrementAndGet()
                            handler.post {
                                rows.add(Row(key, ip, name, mac, vendor, deviceType))
                                adapter.add("$ip   ·   $name\nJenis perangkat: $deviceType")
                            }
                        } else {
                            hiddenUnknownCount.incrementAndGet()
                        }
                    }
                    val n = done.incrementAndGet()
                    handler.post {
                        progress.text = "Memindai $targetLabel · $n/$totalTargets · ${visibleCount.get()} dikenali · ${hiddenUnknownCount.get()} disembunyikan"
                    }
                }
            }
        }
        executor.shutdown()
        Thread {
            // 508 alamat dengan ping berulang dapat memerlukan lebih dari 60 detik.
            // Jangan tandai perangkat offline bila pemindaian belum benar-benar selesai.
            val completed = try {
                executor.awaitTermination(120, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
            if (completed) {
                store.recordMissing(seenKeys, responsivePrefixes, System.currentTimeMillis())
            } else {
                executor.shutdownNow()
            }
            handler.post {
                button.isEnabled = true
                progress.text = if (completed) {
                    "Selesai. ${visibleCount.get()} perangkat teridentifikasi ditampilkan. ${hiddenUnknownCount.get()} perangkat tanpa identitas disembunyikan pada $targetLabel."
                } else {
                    "Waktu pemindaian habis. ${seenKeys.size} perangkat merespons; status offline tidak diperbarui karena pemindaian belum lengkap."
                }
            }
        }.start()
    }
}
