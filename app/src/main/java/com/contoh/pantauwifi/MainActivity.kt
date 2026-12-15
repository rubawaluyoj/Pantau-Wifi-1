package com.contoh.pantauwifi

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import java.net.Inet4Address
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            update()
            handler.postDelayed(this, 2000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1
            )
        }

        val toggle = findViewById<Switch>(R.id.speedSwitch)
        toggle.isChecked = SpeedService.running
        toggle.setOnCheckedChangeListener { _, on ->
            val intent = Intent(this, SpeedService::class.java)
            if (!on) {
                stopService(intent)
                return@setOnCheckedChangeListener
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                toggle.isChecked = false
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            } else if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            askIgnoreBatteryOptimization()
        }

        findViewById<Button>(R.id.ping).setOnClickListener { ping(it as Button) }
        findViewById<Button>(R.id.scan).setOnClickListener {
            startActivity(Intent(this, DeviceScanActivity::class.java))
        }
    }

    /**
     * Minta HP tidak mematikan aplikasi ini demi hemat baterai. Tanpa ini, banyak HP
     * (Samsung, Xiaomi, Oppo, dll) tetap mematikan layanan status bar walau sudah
     * foreground service, terutama setelah aplikasi ditutup beberapa saat.
     */
    private fun askIgnoreBatteryOptimization() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            try {
                startActivity(Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                ))
            } catch (e: Exception) {
                // Sebagian HP (terutama custom ROM) tidak punya dialog ini; abaikan kalau gagal.
            }
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 2 && results.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            findViewById<Switch>(R.id.speedSwitch).isChecked = true
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    @Suppress("DEPRECATION")
    private fun update() {
        val status = findViewById<TextView>(R.id.status)
        val statusDot = findViewById<android.view.View>(R.id.statusDot)
        val ssidValue = findViewById<TextView>(R.id.ssidValue)
        val signalValue = findViewById<TextView>(R.id.signalValue)
        val signalHint = findViewById<TextView>(R.id.signalHint)
        val bandValue = findViewById<TextView>(R.id.bandValue)
        val bandHint = findViewById<TextView>(R.id.bandHint)
        val linkValue = findViewById<TextView>(R.id.linkValue)
        val standardValue = findViewById<TextView>(R.id.standardValue)
        val ipValue = findViewById<TextView>(R.id.ipValue)
        val gatewayValue = findViewById<TextView>(R.id.gatewayValue)
        val graph = findViewById<SignalGraph>(R.id.graph)
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork
        val caps = cm.getNetworkCapabilities(network)

        if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            status.text = "WiFi terputus"
            status.setTextColor(Color.rgb(255, 125, 137))
            statusDot.backgroundTintList = ColorStateList.valueOf(Color.rgb(255, 125, 137))
            ssidValue.text = "Belum ada jaringan WiFi"
            signalValue.text = "— dBm"
            signalHint.text = "Tidak ada sinyal"
            bandValue.text = "— GHz"
            bandHint.text = "Band WiFi"
            linkValue.text = "— Mbps"
            standardValue.text = "—"
            ipValue.text = "—"
            gatewayValue.text = "—"
            graph.add(null)
            return
        }

        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val w: WifiInfo = wifi.connectionInfo
        val online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        status.text = if (online) "Internet aktif" else "Tanpa internet"
        val stateColor = if (online) Color.rgb(57, 214, 194) else Color.rgb(246, 199, 107)
        status.setTextColor(stateColor)
        statusDot.backgroundTintList = ColorStateList.valueOf(
            if (online) Color.rgb(85, 214, 158) else Color.rgb(246, 199, 107)
        )

        val ssid = w.ssid.trim('"').takeUnless { it == "<unknown ssid>" }
            ?: "(aktifkan Lokasi dan izinkan aksesnya)"
        val quality = when {
            w.rssi >= -50 -> "Sangat baik"
            w.rssi >= -60 -> "Baik"
            w.rssi >= -70 -> "Cukup"
            else -> "Lemah"
        }
        val band = when (w.frequency) {
            in 2400..2500 -> "2,4 GHz"
            in 4900..5924 -> "5 GHz"
            in 5925..7125 -> "6 GHz"
            else -> "?"
        }
        // 4 = 802.11n, 5 = ac, 6 = ax, 7 = ad, 8 = be
        val standard = if (Build.VERSION.SDK_INT < 30) "Perlu Android 11 ke atas" else when (w.wifiStandard) {
            1 -> "802.11a/b/g (lama)"
            4 -> "802.11n (Wi-Fi 4)"
            5 -> "802.11ac (Wi-Fi 5)"
            6 -> if (w.frequency >= 5925) "802.11ax (Wi-Fi 6E)" else "802.11ax (Wi-Fi 6)"
            7 -> "802.11ad (WiGig)"
            8 -> "802.11be (Wi-Fi 7)"
            else -> "Tidak diketahui"
        }
        val link = cm.getLinkProperties(network)
        val ip = link?.linkAddresses?.firstOrNull { it.address is Inet4Address }?.address?.hostAddress ?: "-"
        val gateway = link?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway?.hostAddress ?: "-"

        ssidValue.text = ssid
        signalValue.text = "${w.rssi} dBm"
        signalHint.text = quality
        signalHint.setTextColor(when (quality) {
            "Sangat baik", "Baik" -> Color.rgb(85, 214, 158)
            "Cukup" -> Color.rgb(246, 199, 107)
            else -> Color.rgb(255, 125, 137)
        })
        bandValue.text = band
        bandHint.text = "${w.frequency} MHz"
        linkValue.text = "${w.linkSpeed} Mbps"
        standardValue.text = standard
        ipValue.text = ip
        gatewayValue.text = gateway
        graph.add(w.rssi)
    }

    private fun ping(button: Button) {
        val result = findViewById<TextView>(R.id.pingResult)
        button.isEnabled = false
        result.text = "Sedang menguji..."
        thread {
            val output = try {
                val p = ProcessBuilder("ping", "-c", "4", "-W", "2", "8.8.8.8")
                    .redirectErrorStream(true).start()
                val text = p.inputStream.bufferedReader().readText()
                p.waitFor()
                text
            } catch (e: Exception) {
                "Ping gagal: ${e.message}"
            }
            runOnUiThread {
                result.text = output
                button.isEnabled = true
            }
        }
    }
}
