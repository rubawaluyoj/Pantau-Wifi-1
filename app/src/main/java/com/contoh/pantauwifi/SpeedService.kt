package com.contoh.pantauwifi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.net.TrafficStats
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import java.util.Locale

class SpeedService : Service() {
    companion object {
        var running = false
        private const val CHANNEL = "kecepatan"
        private const val ID = 1
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lastRx = 0L
    private var lastTx = 0L
    private var lastTime = 0L

    private val tick = object : Runnable {
        override fun run() {
            val rx = TrafficStats.getTotalRxBytes()
            val tx = TrafficStats.getTotalTxBytes()
            val now = SystemClock.elapsedRealtime()
            val ms = (now - lastTime).coerceAtLeast(1)
            val down = (rx - lastRx).coerceAtLeast(0) * 1000 / ms
            val up = (tx - lastTx).coerceAtLeast(0) * 1000 / ms
            lastRx = rx
            lastTx = tx
            lastTime = now
            getSystemService(NotificationManager::class.java).notify(ID, build(down, up))
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** START_STICKY: kalau sistem sempat mematikan proses karena kekurangan memori,
     *  Android akan mencoba menjalankan ulang layanan ini begitu memori tersedia lagi. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Kecepatan internet", NotificationManager.IMPORTANCE_LOW)
            )
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID, build(0, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ID, build(0, 0))
        }
        lastRx = TrafficStats.getTotalRxBytes()
        lastTx = TrafficStats.getTotalTxBytes()
        lastTime = SystemClock.elapsedRealtime()
        running = true
        handler.postDelayed(tick, 1000)
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(tick)
        super.onDestroy()
    }

    private fun format(bytes: Long): Pair<String, String> = when {
        bytes >= 1_048_576 -> String.format(Locale.US, "%.1f", bytes / 1_048_576.0) to "MB/s"
        else -> (bytes / 1024).toString() to "KB/s"
    }

    /** Ikon status bar digambar sendiri: angka di atas, satuan di bawah. */
    private fun icon(bytes: Long): Icon {
        val (number, unit) = format(bytes)
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = 54f
        }
        if (paint.measureText(number) > 94f) paint.textSize *= 94f / paint.measureText(number)
        canvas.drawText(number, 48f, 50f, paint)
        paint.textSize = 36f
        canvas.drawText(unit, 48f, 90f, paint)
        return Icon.createWithBitmap(bitmap)
    }

    private fun build(down: Long, up: Long): Notification {
        val d = format(down)
        val u = format(up)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder
            .setSmallIcon(icon(down + up))
            .setContentTitle("↓ ${d.first} ${d.second}   ↑ ${u.first} ${u.second}")
            .setContentText("Pantau WiFi")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }
}
