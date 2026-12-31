package id.raihanevermore.musefarm

private val parts = Regex("\\d+|\\D+")

/** Urutan nama yang membaca angka sebagai angka: AKUN 2 sebelum AKUN 10. */
internal val nameOrder = Comparator<String> { a, b ->
    val left = parts.findAll(a.lowercase()).map { it.value }.toList()
    val right = parts.findAll(b.lowercase()).map { it.value }.toList()
    left.zip(right).asSequence().map { (x, y) ->
        if (x[0].isDigit() && y[0].isDigit()) x.toBigInteger().compareTo(y.toBigInteger()) else x.compareTo(y)
    }.firstOrNull { it != 0 } ?: left.size.compareTo(right.size)
}
