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

    /**
     * eduroam kampus yang digunakan memiliki dua rentang yang ingin dipantau.
     * Saat HP berada di salah satunya, sertakan keduanya. Untuk WiFi lain,
     * pemindaian tetap terbatas ke subnet /24 tempat HP mendapat alamat IP.
     */
    private fun scanBases(localBase: String): List<String> {
        val campusBases = listOf("10.24.16", "10.24.24")
        return if (localBase in campusBases) campusBases else listOf(localBase)
