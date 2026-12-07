package ru.lazytv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * A network drop while the person confirms the code on the phone must not end the sign-in at once: the poll retries
 * quietly (docs/sync.md). The full OAuth exchange needs a real Google account, so the retry wrapper is tested with an
 * injected send, pause and clock, without sleeping or touching the network.
 */
class SyncPollingTest {
    private fun <T> retry(
        active: () -> Boolean = { true },
        now: () -> Long = { 0L },
        until: Long = Long.MAX_VALUE,
        interval: Int = 5,
        send: () -> T,
    ): T? = sendWithRetry(interval, until, now, active, { }, send)

    @Test
    fun `the pause after a network drop widens but never below the server interval`() {
        assertEquals(10, pollRetryDelay(5, 1) ?: -1)
        assertEquals(18, pollRetryDelay(13, 1) ?: -1)
        assertEquals(30, pollRetryDelay(28, 1) ?: -1)
        // a server interval already above the calm cap is not shortened
        assertEquals(38, pollRetryDelay(38, 1) ?: -1)
    }

    @Test
    fun `a network drop is retried and a success ends the tries`() {
        var calls = 0
        val result = retry {
            calls++
            if (calls == 1) throw SocketTimeoutException("drop") else "answer"
        }
        assertEquals("answer", result)
        assertEquals(2, calls)
    }

    @Test
    fun `the try budget resets after every success`() {
        var calls = 0
        fun run(): String? = retry {
            calls++
            if (calls % 7 != 0) throw SocketTimeoutException("drop") else "answer"
        }
        assertEquals("answer", run())
        assertEquals("answer", run())
        assertEquals(14, calls)
    }

    @Test
    fun `the tries end after the limit, not after the first drop`() {
        var calls = 0
        val drop = SocketTimeoutException("drop")
        try {
            retry<String> { calls++; throw drop }
            fail("the network error must be passed up")
        } catch (t: Throwable) {
            assertSame(drop, t)
        }
        assertEquals(7, calls)
    }

    @Test
    fun `a protocol error is passed up at once without a retry`() {
        var calls = 0
        val refused = IllegalStateException("Вход отменён на телефоне")
        try {
            retry<String> { calls++; throw refused }
            fail("the protocol error must be passed up")
        } catch (t: Throwable) {
            assertSame(refused, t)
        }
        assertEquals(1, calls)
    }

    @Test
    fun `a canceled attempt does not retry`() {
        var calls = 0
        var active = true
        val result = retry<String>(active = { active }) {
            calls++
            active = false
            throw SocketTimeoutException("drop")
        }
        assertNull(result)
        assertEquals(1, calls)
    }

    @Test
    fun `an attempt already canceled does not send`() {
        var calls = 0
        assertNull(retry<String>(active = { false }) { calls++; "answer" })
        assertEquals(0, calls)
    }

    @Test
    fun `an attempt past the deadline does not send`() {
        var calls = 0
        assertNull(retry<String>(now = { 1_000L }, until = 1_000L) { calls++; "answer" })
        assertEquals(0, calls)
    }

    @Test
    fun `a dropped connection is a transient network error`() {
        assertTrue(Errors.isNetwork(SocketTimeoutException()))
        assertTrue(Errors.isNetwork(UnknownHostException("oauth2.googleapis.com")))
    }
}
