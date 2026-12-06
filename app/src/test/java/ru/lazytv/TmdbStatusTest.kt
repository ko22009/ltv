package ru.lazytv

import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A refused key and an exhausted quota used to read as one nameless HTTP error: each now says what to do. */
class TmdbStatusTest {
    @Test
    fun `a refused key names the build, not the network`() {
        val message = tmdbStatusMessage(401)!!
        assertTrue(message.contains("Ключ TMDB"))
        assertTrue(message.contains("сборка"))
    }

    @Test
    fun `an exhausted quota asks to wait, the catalogue comes back by itself`() {
        val message = tmdbStatusMessage(429)!!
        assertTrue(message.contains("квота"))
        assertTrue(message.contains("Подождите"))
    }

    @Test
    fun `the two cases never share the text`() {
        assertNotEquals(tmdbStatusMessage(401), tmdbStatusMessage(429))
    }

    @Test
    fun `every other status keeps its old handling`() {
        assertNull(tmdbStatusMessage(200))
        assertNull(tmdbStatusMessage(204))
        assertNull(tmdbStatusMessage(400))
        assertNull(tmdbStatusMessage(404))
        assertNull(tmdbStatusMessage(500))
        assertNull(tmdbStatusMessage(503))
    }
}
