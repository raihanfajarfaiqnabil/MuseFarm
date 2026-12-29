package id.raihanevermore.musefarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PaymentTest {
    @Test fun hanyaUangMasukDenganSatuNominal() {
        assertEquals(15037, incomingAmount("Kamu menerima Rp15.037 dari BUDI"))
        assertEquals(1500250, incomingAmount("Pembayaran QRIS Rp 1.500.250,00 diterima."))
        assertNull(incomingAmount("Kamu berhasil membayar Rp15.037 di Toko"))
        assertNull(incomingAmount("Promo cashback Rp10.000 menunggumu"))
        assertNull(incomingAmount("Kamu menerima Rp15.037, saldo masuk jadi Rp90.000"))
        assertNull(incomingAmount("Uang diterima"))
    }
}
