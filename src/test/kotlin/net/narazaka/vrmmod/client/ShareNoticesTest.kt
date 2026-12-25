package net.narazaka.vrmmod.client

import net.narazaka.vrmmod.client.ShareBlocker.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ShareNoticesTest {
    private val notices = ShareNotices()

    @Test
    fun `what the user can resolve is told once each`() {
        assertNull(notices.next(null))
        assertEquals(NEED_RELOGIN, notices.next(NEED_RELOGIN))
        assertNull(notices.next(NEED_RELOGIN))
        assertEquals(NEED_RESELECT, notices.next(NEED_RESELECT))
        assertNull(notices.next(null))
        for (blocker in ShareBlocker.entries) assertNull(notices.next(blocker), "$blocker")
    }

    @Test
    fun `what the user chose or cannot change is not told`() {
        for (blocker in listOf(SHARING_OFF, APP_UNSUPPORTED, PRIVATE_MODEL, REJECTED)) assertNull(notices.next(blocker), "$blocker")
    }

    @Test
    fun `every stop is told once`() {
        assertEquals(NEED_RELOGIN, notices.next(NEED_RELOGIN))
        for (stop in listOf(REJECTED, NEED_RELOGIN, REJECTED, NEED_RELOGIN)) {
            notices.onStopped(stop)
            assertEquals(stop, notices.next(stop))
            assertNull(notices.next(stop))
        }
    }

    @Test
    fun `stop is not told twice by being resolvable`() {
        notices.onStopped(NEED_RELOGIN)
        assertEquals(NEED_RELOGIN, notices.next(NEED_RELOGIN))
        assertNull(notices.next(NEED_RELOGIN))
    }

    @Test
    fun `stop is not told while something else blocks sharing`() {
        notices.onStopped(REJECTED)
        assertNull(notices.next(SHARING_OFF))
        assertNull(notices.next(null))
        assertEquals(REJECTED, notices.next(REJECTED))
    }
}
