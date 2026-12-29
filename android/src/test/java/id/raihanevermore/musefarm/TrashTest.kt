package id.raihanevermore.musefarm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrashTest {
    @Test fun sampah_dibuang_setelah_30_hari() {
        assertFalse(expired(0, TRASH_MS - 1))
        assertTrue(expired(0, TRASH_MS))
    }
}
