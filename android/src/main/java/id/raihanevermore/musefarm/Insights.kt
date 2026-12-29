package id.raihanevermore.musefarm

/** Saran singkat dari keadaan akun saat ini. */
internal enum class Hint { Login, Low, Stale, Backup, Lock }

internal data class Insight(val hint: Hint, val text: String, val account: String? = null)

private const val DAY = 24L * 60 * 60 * 1000

internal fun insights(all: List<Account>, linked: Boolean, locked: Boolean, now: Long): List<Insight> {
    if (all.isEmpty()) return emptyList()
    val out = mutableListOf<Insight>()
    val login = all.filter { it.login }
    if (login.isNotEmpty()) out += Insight(Hint.Login, "${login.size} akun perlu masuk ulang.", login.first().id)
    all.filter { !it.login && (it.percent ?: 100) <= 20 }.minByOrNull { it.percent!! }?.let {
        out += Insight(Hint.Low, "Kuota ${it.name} tinggal ${it.percent}%.", it.id)
    }
    val old = all.count { !it.login && it.time > 0 && now - it.time > DAY }
    if (old > 0) out += Insight(Hint.Stale, "Kuota $old akun belum diperbarui lebih dari sehari.")
    if (!linked) out += Insight(Hint.Backup, "Data hanya ada di HP ini. Masuk agar tersimpan terenkripsi.")
    else if (!locked) out += Insight(Hint.Lock, "Nyalakan kunci aplikasi untuk melindungi sesi login.")
    return out
}
