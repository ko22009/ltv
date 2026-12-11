package ru.lazytv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The relevance filter must not drop every source when a film name has no word longer than two letters:
 * "Us" (2019) is "Мы" in Russian, so both names are too short for the old word filter and the card found nothing.
 */
class SourcesShortTitleTest {

    @Test
    fun `a short title still finds its variant`() {
        val found = listOf(Variant("HDREZKA", "1", "Up", "2009 • Фильм", "/up"))
        assertEquals(1, Sources.relevant(found, listOf("Up"), "2009").size)
    }

    @Test
    fun `the live case of Us finds a variant`() {
        val found = listOf(
            Variant("HDREZKA", "1", "Мы", "2019 • Фильм", "/us"),
            Variant("HDREZKA", "2", "Другой фильм", "2019 • Фильм", "/other"),
        )
        assertEquals(listOf("Мы"), Sources.relevant(found, listOf("Мы", "Us"), "2019").map { it.title })
    }

    @Test
    fun `short titles still respect stop words`() {
        // the fallback keeps short words, but a stop word must not become a match
        assertTrue(
            Sources.relevant(listOf(Variant("HDREZKA", "1", "Фильм", "2020 • Фильм", "/f")), listOf("Фильм"), "2020").isEmpty(),
        )
        // and a short query does not match a variant that shares no real word with it
        assertTrue(
            Sources.relevant(listOf(Variant("HDREZKA", "1", "Сериал", "2020 • Сериал", "/s")), listOf("Us"), "2020").isEmpty(),
        )
    }
}
