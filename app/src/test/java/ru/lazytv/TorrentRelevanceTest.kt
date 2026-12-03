package ru.lazytv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The relevance filter of the extra sources: a release is about the film only when it carries the words of its name. */
class TorrentRelevanceTest {
    private fun related(title: String, original: String) =
        ExtraTorrents.relatedTitle(title, ExtraTorrents.wantedWords(original))

    @Test
    fun `a stop word alone does not make a release the right film`() {
        assertEquals(setOf("favor"), ExtraTorrents.wantedWords("The Favor"))
        assertTrue(related("The Favor (1994) [BluRay] [1080p] [YTS.LT]", "The Favor"))
        assertTrue(related("The Favor 1994 1080p WEB-DL HEVC x265 BONE", "The Favor"))
        // the live case: a Nyaa anime row and a one-word row passed on "the" alone
        assertFalse(related("[MKV] My Favorite Fairy Tales - The Little Mermaid (Saban Dub) [YouTube-DL]", "The Favor"))
        assertFalse(related("The Little Mermaid (2023).mkv", "The Favor"))
        assertFalse(related("The", "The Favor"))
    }

    @Test
    fun `Russian names are checked by their own words`() {
        assertEquals(setOf("услуга"), ExtraTorrents.wantedWords("Услуга"))
        assertTrue(related("Услуга / The Favor / 1994 / ПД / HDTVRip", "Услуга"))
        assertFalse(related("Часы и очень большая рыба", "Услуга"))
    }

    @Test
    fun `a name of stop words only keeps its words, so the search does not become empty`() {
        assertEquals(setOf("the"), ExtraTorrents.wantedWords("The O.C."))
        assertTrue(related("The O C S03E23 The Party Favor 1080p AMZN WEB-DL", "The O.C."))
    }

    @Test
    fun `a row that names no film is dropped from every source before it reaches the screen`() {
        // the live junk: a release whose whole title is one stop word, the film file inside it is another movie
        assertTrue(ExtraTorrents.junkTitle("The"))
        assertTrue(ExtraTorrents.junkTitle("The / The"))
        assertTrue(ExtraTorrents.junkTitle("  "))
        assertFalse(ExtraTorrents.junkTitle("The Favor (1994) [BluRay] [1080p]"))
        assertFalse(ExtraTorrents.junkTitle("Услуга / The Favor / 1994"))

        val rows = listOf(
            Torrent("The", "45 MB", 2, 0, "magnet:?xt=urn:btih:aa", "Nyaa"),
            Torrent("The Favor (1994) [BluRay] [1080p]", "1.2 GB", 3, 1, "magnet:?xt=urn:btih:bb", "YTS"),
        )
        assertEquals(listOf("The Favor (1994) [BluRay] [1080p]"), ExtraTorrents.cleanRows(rows).map { it.title })
    }
}