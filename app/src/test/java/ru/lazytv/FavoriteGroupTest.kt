package ru.lazytv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The map of the bookmarks page: the releases of one film collapse into one card with the counter, so a bookmark and
 * two saved releases of the same film do not draw three identical cards (the owner's case on the set-top box).
 */
class FavoriteGroupTest {
    private fun film(id: Long = 2085, tv: Boolean = false) = Title(id, "Услуга", "", null, tv, year = "1994")

    private fun torrent(hash: String) =
        Torrent("Услуга / The Favor / 1994 / $hash", "1.37 GB", 5, 2, "magnet:?xt=urn:btih:$hash")

    @Test
    fun `two releases of one film become one card with both of them`() {
        val cards = groupByFilm(listOf(torrent("aaa1") to film(), torrent("bbb2") to film()))
        assertEquals(1, cards.size)
        assertEquals(listOf("btih:aaa1", "btih:bbb2"), cards[0].torrents.map { it.identity() })
        assertEquals("Услуга", cards[0].film.name)
    }

    @Test
    fun `a film and a series with the same tmdb id stay apart`() {
        val cards = groupByFilm(listOf(torrent("aaa1") to film(tv = false), torrent("bbb2") to film(tv = true)))
        assertEquals(2, cards.size)
        assertNotEquals(cards[0].film.favoriteKey(), cards[1].film.favoriteKey())
    }

    @Test
    fun `different films keep their own cards`() {
        val cards = groupByFilm(listOf(torrent("aaa1") to film(1), torrent("bbb2") to film(2)))
        assertEquals(listOf(1L, 2L), cards.map { it.film.id })
    }

    @Test
    fun `a torrent saved without a film is dropped`() {
        // such a release stands only in the torrents screen, the bookmarks page never drew it
        val cards = groupByFilm(listOf(torrent("aaa1") to null, torrent("bbb2") to film()))
        assertEquals(1, cards.size)
        assertEquals(1, cards[0].torrents.size)
    }

    @Test
    fun `the same release saved twice stays one row`() {
        val cards = groupByFilm(listOf(torrent("aaa1") to film(), torrent("aaa1") to film()))
        assertEquals(1, cards.size)
        assertEquals(1, cards[0].torrents.size)
    }

    @Test
    fun `the films follow the order of the records`() {
        val cards = groupByFilm(listOf(torrent("bbb2") to film(7), torrent("aaa1") to film(3), torrent("ccc3") to film(7)))
        assertEquals(listOf(7L, 3L), cards.map { it.film.id })
        assertTrue(cards[0].torrents.size == 2)
    }
}