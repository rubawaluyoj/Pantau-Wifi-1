package com.contoh.pantauwifi

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Menyimpan riwayat perangkat yang pernah terlihat, dicatat setiap kali
 * pengguna menekan "Mulai Pindai" (bukan pemantauan latar belakang terus-menerus).
 * Identitas perangkat memakai MAC bila terbaca, kalau tidak jatuh ke alamat IP
 * (kurang bisa diandalkan karena IP bisa berpindah-pindah lewat DHCP).
 */
class DeviceStore(context: Context) {
    private val prefs = context.getSharedPreferences("device_history", Context.MODE_PRIVATE)

    private fun load(): JSONObject =
        try { JSONObject(prefs.getString("data", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    private fun save(obj: JSONObject) {
        prefs.edit().putString("data", obj.toString()).apply()
    }

    fun keyFor(ip: String, mac: String?): String = if (mac != null && mac != "-") "mac:$mac" else "ip:$ip"

    /** Dipanggil untuk tiap perangkat yang ditemukan pada pemindaian ini. */
    fun recordSeen(key: String, ip: String, now: Long) {
        synchronized(this) {
            val root = load()
            val entry = root.optJSONObject(key) ?: JSONObject().apply {
                put("firstSeen", now)
                put("history", JSONArray())
            }.also { root.put(key, it) }
            entry.put("lastIp", ip)
            entry.put("lastSeen", now)
            val wasOnline = entry.optBoolean("online", false)
            if (!wasOnline) appendHistory(entry, now, "online")
            entry.put("online", true)
            save(root)
        }
    }

    /**
     * Dipanggil setelah pemindaian selesai.
     * Perangkat yang tidak terlihat hanya ditandai offline jika subnet terakhirnya
     * terbukti merespons. Ini mencegah seluruh riwayat subnet lain menjadi offline
     * ketika jaringan kampus memblokir routing atau ICMP ke subnet tersebut.
     */
    fun recordMissing(
        seenKeys: Set<String>,
        responsivePrefixes: Set<String>,
        now: Long
    ) {
        synchronized(this) {
            val root = load()
            root.keys().forEach { key ->
                if (key !in seenKeys) {
                    val entry = root.optJSONObject(key) ?: return@forEach
                    val lastIp = entry.optString("lastIp")
                    val lastPrefix = lastIp.substringBeforeLast('.', "")
                    val subnetWasResponsive = lastPrefix.isNotBlank() &&
                        lastPrefix in responsivePrefixes

                    if (subnetWasResponsive && entry.optBoolean("online", false)) {
                        appendHistory(entry, now, "offline")
                        entry.put("online", false)
                    }
                }
            }
            save(root)
        }
    }

    private fun appendHistory(entry: JSONObject, time: Long, status: String) {
        val history = entry.optJSONArray("history") ?: JSONArray().also { entry.put("history", it) }
        history.put(JSONObject().put("t", time).put("s", status))
        while (history.length() > 20) history.remove(0)
        entry.put("history", history)
    }

    data class Info(
        val firstSeen: Long, val lastSeen: Long, val online: Boolean,
        val history: List<Pair<Long, String>>, val label: String?
    )

    fun get(key: String): Info? {
        val entry = load().optJSONObject(key) ?: return null
        val history = entry.optJSONArray("history") ?: JSONArray()
        val list = (0 until history.length()).map {
            val h = history.getJSONObject(it)
            h.getLong("t") to h.getString("s")
        }
        return Info(
            entry.optLong("firstSeen"), entry.optLong("lastSeen"), entry.optBoolean("online"),
            list, entry.optString("label").takeIf { it.isNotBlank() }
        )
    }

    /** Nama yang diberikan pengguna sendiri untuk perangkat ini (lewat layar detail). */
    fun labelFor(key: String): String? = get(key)?.label

    fun setLabel(key: String, label: String?) {
        synchronized(this) {
            val root = load()
            val entry = root.optJSONObject(key) ?: JSONObject().apply {
                put("firstSeen", System.currentTimeMillis())
                put("history", JSONArray())
            }.also { root.put(key, it) }
            if (label.isNullOrBlank()) entry.remove("label") else entry.put("label", label)
            save(root)
        }
    }
}
