package id.raihanevermore.musefarm

import org.junit.Assert.*
import org.junit.Test

class AppLockTest {
    @Test fun mengunciSetelahDitinggalSemenit() {
        assertFalse(shouldLock(true, null, 100_000))
        assertFalse(shouldLock(true, 100_000, 159_999))
        assertTrue(shouldLock(true, 100_000, 160_000))
        assertFalse(shouldLock(false, 100_000, 999_000))
    }
}
