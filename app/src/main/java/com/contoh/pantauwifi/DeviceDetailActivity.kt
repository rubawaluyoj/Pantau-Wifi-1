package com.contoh.pantauwifi

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DeviceDetailActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_device_detail)
        findViewById<TextView>(R.id.backButton).setOnClickListener { finish() }
        val fmt = SimpleDateFormat("dd MMM yyyy HH:mm", Locale("id", "ID"))

        val ip = intent.getStringExtra("ip") ?: "-"
        val name = intent.getStringExtra("name") ?: "-"
        val mac = intent.getStringExtra("mac") ?: "-"
        val vendor = intent.getStringExtra("vendor") ?: "-"
        val deviceType = intent.getStringExtra("type") ?: "Belum dapat diperkirakan"
        val key = intent.getStringExtra("key") ?: ""
        val store = DeviceStore(this)
        val info = store.get(key)

        findViewById<TextView>(R.id.summary).text = buildString {
            append("IP: $ip\n")
            append("Nama terdeteksi: $name\n")
            append("MAC: $mac\n")
            append("Vendor / identifikasi MAC: $vendor\n")
            append("Jenis perangkat (perkiraan): $deviceType\n")
            if (info != null) {
                append("Pertama terdeteksi: ${fmt.format(Date(info.firstSeen))}\n")
                append("Status saat pindai terakhir: ${if (info.online) "Online" else "Offline"}")
            } else {
                append("Belum ada riwayat tersimpan untuk perangkat ini.")
            }
        }

        val labelInput = findViewById<EditText>(R.id.labelInput)
        labelInput.setText(info?.label ?: "")
        findViewById<Button>(R.id.saveLabel).setOnClickListener {
            val label = labelInput.text.toString().trim()
            store.setLabel(key, label.ifEmpty { null })
            Toast.makeText(
                this,
                if (label.isEmpty()) "Nama kustom dihapus, kembali memakai deteksi otomatis" else "Tersimpan: akan muncul sebagai \"$label\" di pindaian berikutnya",
                Toast.LENGTH_SHORT
            ).show()
        }

        findViewById<TextView>(R.id.history).text =
            info?.history?.takeIf { it.isNotEmpty() }
                ?.reversed()
                ?.joinToString("\n") { (t, s) ->
                    val label = if (s == "online") "Online " else "Offline"
                    "${fmt.format(Date(t))} — $label"
                }
                ?: "(belum ada catatan perubahan status)"
    }
}
