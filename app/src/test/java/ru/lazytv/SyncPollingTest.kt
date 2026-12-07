package ru.lazytv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * A network drop while the person confirms the code on the phone must not end the sign-in at once: the poll retries
 * quietly (docs/sync.md). The full OAuth exchange needs a real Google account, so the retry policy is tested on its own.
 */
class SyncPollingTest {
    @Test
    fun `the pause after a network drop widens but stays calm`() {
        assertEquals(10, pollRetryDelay(5, 1) ?: -1)
        assertEquals(18, pollRetryDelay(13, 1) ?: -1)
        assertEquals(30, pollRetryDelay(28, 1) ?: -1)
    }

    @Test
    fun `the tries end after the limit, not after the first drop`() {
        for (failures in 1..6) assertTrue(pollRetryDelay(5, failures) != null)
        assertNull(pollRetryDelay(5, 7))
    }

    @Test
    fun `a dropped connection is a transient network error`() {
        assertTrue(Errors.isNetwork(SocketTimeoutException()))
        assertTrue(Errors.isNetwork(UnknownHostException("oauth2.googleapis.com")))
    }
}
