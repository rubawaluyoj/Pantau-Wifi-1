package com.contoh.pantauwifi

/**
 * Tabel awalan MAC (OUI) untuk merek-merek umum, disimpan di dalam aplikasi (offline).
 * Cakupannya terbatas, bukan basis data IEEE lengkap, jadi sebagian hasil wajar "Tidak diketahui".
 */
object VendorLookup {
    private val table = mapOf(
        "F8FFC2" to "Samsung", "A0B1C5" to "Samsung", "8C7712" to "Samsung", "5C0A5B" to "Samsung",
        "E8508B" to "Samsung", "3C5AB4" to "Samsung", "CC6D15" to "Samsung", "DC4427" to "Samsung",
        "D4E8B2" to "Apple", "F0DBE2" to "Apple", "A4C361" to "Apple", "BC926B" to "Apple",
        "9C207B" to "Apple", "3C0754" to "Apple", "D0817A" to "Apple", "F82793" to "Apple",
        "40B0FA" to "Apple", "ACBC32" to "Apple", "F437B7" to "Apple",
        "286C07" to "Xiaomi", "9C99A0" to "Xiaomi", "F8A45F" to "Xiaomi", "64CC2E" to "Xiaomi",
        "A4DA32" to "Xiaomi", "7827E6" to "Xiaomi",
        "7CB15D" to "Oppo", "9CD917" to "Oppo", "A4779B" to "Oppo",
        "E05EE2" to "Vivo", "D893AA" to "Vivo",
        "F02F4B" to "Huawei", "6805CA" to "Huawei", "48435A" to "Huawei", "00E0FC" to "Huawei",
        "D0C637" to "OnePlus",
        "9403DF" to "Google", "F4F5D8" to "Google", "3C5A9D" to "Google",
        "FCFC48" to "Amazon", "4C6FE3" to "Amazon",
        "001A11" to "TP-Link", "D4EE07" to "TP-Link", "50C7BF" to "TP-Link",
        "001CF0" to "D-Link", "1C7EE5" to "D-Link",
        "00226B" to "ASUS", "1C872C" to "ASUS", "04D4C4" to "ASUS",
        "D8BBC1" to "Dell", "D067E5" to "Dell", "BC305B" to "Dell",
        "A4BADB" to "HP", "3417EB" to "HP",
        "A434D9" to "Lenovo", "7085C2" to "Lenovo",
        "B827EB" to "Raspberry Pi", "DCA632" to "Raspberry Pi",
        "ECFABC" to "Sonos", "5CAAFD" to "Sonos",
        "A4772F" to "Nintendo", "9893CC" to "Nintendo",
        "001DD8" to "Microsoft", "60458A" to "Microsoft",
        "00096B" to "Cisco", "0023AB" to "Cisco"
    )

    fun vendorFor(mac: String?): String {
        if (mac == null) return "-"
        val normalized = mac.uppercase().replace(":", "").replace("-", "")
        if (!normalized.matches(Regex("[0-9A-F]{12}"))) return "Tidak diketahui"

        // Bit U/L pada oktet pertama menandakan alamat locally administered.
        // Ponsel sering memakai MAC privat/acak sehingga OUI vendor tidak dapat dipastikan.
        val firstOctet = normalized.take(2).toIntOrNull(16) ?: return "Tidak diketahui"
        if ((firstOctet and 0x02) != 0) return "MAC privat/lokal"

        val oui = normalized.take(6)
        return table[oui] ?: "Tidak diketahui"
    }
}
