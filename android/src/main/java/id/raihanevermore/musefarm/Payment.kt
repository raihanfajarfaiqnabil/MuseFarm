package id.raihanevermore.musefarm

/** Nominal uang masuk dari teks notifikasi; `null` bila bukan pemberitahuan uang diterima. */
internal fun incomingAmount(text: String): Int? {
    val lower = text.lowercase()
    if (listOf("menerima", "diterima", "terima", "masuk").none { it in lower }) return null
    // Uang keluar tidak boleh dianggap pembayaran.
    if (listOf("kamu membayar", "anda membayar", "berhasil membayar", "transfer ke", "kirim uang ke", "gagal",
            "dibatalkan").any { it in lower }) return null
    val found = Regex("rp\\s?(\\d{1,3}(?:\\.\\d{3})+|\\d+)(?:,00)?(?![\\d.,]*\\d)").findAll(lower)
        .mapNotNull { it.groupValues[1].replace(".", "").toIntOrNull() }.toSet()
    // Dua nominal berbeda berarti meragukan, jadi dibiarkan untuk disetujui manual.
    return found.singleOrNull()
}
