package ru.lazytv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The answer folder used to keep every file for good; the keep rule is checked here without a device or a network. */
class TmdbCacheTest {
    private val now = 1_000_000_000_000L
    private val keep = 3 * 24 * 60 * 60 * 1000L

    @Test
    fun `an answer inside the keep time stays`() {
        val files = listOf("fresh" to now - 60_000, "at-the-edge" to now - keep + 1)
        assertTrue(staleCacheFiles(files, now, keep).isEmpty())
    }

    @Test
    fun `an answer older than the keep time goes`() {
        val files = listOf("old" to now - keep - 1, "fresh" to now)
        assertEquals(listOf("old"), staleCacheFiles(files, now, keep))
    }

    @Test
    fun `a file with no time is dropped, it never counts as fresh`() {
        assertEquals(listOf("broken"), staleCacheFiles(listOf("broken" to 0L), now, keep))
    }

    @Test
    fun `an empty folder is not an error`() {
        assertTrue(staleCacheFiles(emptyList(), now, keep).isEmpty())
    }
}
