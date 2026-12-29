package id.raihanevermore.musefarm

import org.junit.Assert.assertEquals
import org.junit.Test

class InsightsTest {
    @Test fun tanpa_akun_tidak_ada_saran() {
        assertEquals(emptyList<Insight>(), insights(emptyList(), linked = false, locked = false, now = 0))
    }
}
