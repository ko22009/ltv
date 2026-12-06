package ru.lazytv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The relevance filter of the video sources guards the main user path: a wrong answer here offers another film
 * instead of the one that was chosen. The rules below come from real fixes (see git log of Sources.kt), so a
 * regression in any of them fails a test, not a review on a device.
 */
class SourcesRelevantTest {

    private fun variant(title: String, note: String = "", alt: String = "") =
        Variant("HDREZKA", "id-" + title, title, note, "ref-" + title, alt)

    private fun relevant(found: List<Variant>, wanted: String, year: String = "") =
        Sources.relevant(found, listOf(wanted), year).map { it.title }

    @Test
    fun `yo and ye are one letter`() {
        // TMDB writes "Тёмный рыцарь", the site "Темный рыцарь": the film used to be dropped as a mismatch
        val site = listOf(variant("Темный рыцарь (2008)", "2008 • Фильм"))
        assertEquals(listOf("Темный рыцарь (2008)"), relevant(site, "Тёмный рыцарь", "2008"))

        // and the same the other way round: the query may carry the letter the site does not
        val tmdb = listOf(variant("Тёмный рыцарь (2008)", "2008 • Фильм"))
        assertEquals(listOf("Тёмный рыцарь (2008)"), relevant(tmdb, "Темный рыцарь", "2008"))
    }

    @Test
    fun `the alone does not tie another film to the title`() {
        // "The" is not part of a name: it must not make "Thor: The Dark World" a variant of "The Dark Knight"
        val found = listOf(
            variant("The Dark Knight", "2008 • Фильм"),
            variant("Thor: The Dark World", "2013 • Фильм"),
            variant("The", "2008 • Фильм"),
        )
        assertEquals(listOf("The Dark Knight"), relevant(found, "The Dark Knight", "2008"))
    }

    @Test
    fun `Russian stop words do not make another part a match`() {
        // "фильм" and "часть" are service words: another part sharing only them is another film
        val found = listOf(
            variant("Фильм: часть первая", "2020 • Фильм"),
            variant("Фильм: часть вторая", "2021 • Фильм"),
        )
        assertEquals(listOf("Фильм: часть первая"), relevant(found, "Фильм, часть первая", "2020"))

        // a title of service words only matches nothing at all
        assertTrue(Sources.relevant(listOf(variant("Фильм", "2020")), listOf("Фильм"), "2020").isEmpty())
    }

    @Test
    fun `one shared word of a longer name is not enough`() {
        // the 60% rule: "Рыцарь" or "Тёмный" alone is not "Тёмный рыцарь"
        val found = listOf(variant("Рыцарь", "2008"), variant("Тёмный", "2008"))
        assertTrue(Sources.relevant(found, listOf("Тёмный рыцарь"), "2008").isEmpty())
    }

    @Test
    fun `the wanted year comes first and a year off is still offered`() {
        // "Зверь" (2026): sites date one film a year apart, so the 2025 record stays in the list but after the 2026 one
        val found = listOf(
            variant("Зверь", "2025 • Фильм"),
            variant("Зверь", "2026 • Фильм"),
        )
        assertEquals(listOf("2026 • Фильм", "2025 • Фильм"), Sources.relevant(found, listOf("Зверь"), "2026").map { it.note })
    }

    @Test
    fun `a year off counts only for the very same name`() {
        // the live case behind the fix: "Зверь войны" (2025) was shown as the film "Зверь" (2026) because of +-1 year
        assertEquals(0, Sources.yearRank(variant("Зверь", "2025 • Фильм"), "2026", listOf("Зверь")))
        assertEquals(2, Sources.yearRank(variant("Зверь войны", "2025 • Фильм"), "2026", listOf("Зверь")))
        // another name is fine when the year is exact
        assertEquals(0, Sources.yearRank(variant("Зверь войны", "2026 • Фильм"), "2026", listOf("Зверь")))
    }

    @Test
    fun `a Russian query does not match only the English original of another title`() {
        // "Интерстеллар" must not offer a series whose English name carries "Interstellar": the search asks
        // with both names, so the original name alone is enough to pass the word check
        val film = variant("Интерстеллар", "2014 • Фильм")
        val series = variant(
            "Я злой лорд межгалактической империи", "2023 • Сериал",
            alt = "I am the Villainous Lord of the Interstellar Nation",
        )
        assertEquals(
            listOf("Интерстеллар"),
            Sources.relevant(listOf(series, film), listOf("Интерстеллар", "Interstellar"), "2014").map { it.title },
        )
    }

    @Test
    fun `an English title of the same film is still accepted`() {
        // the rule is about a Russian title shown instead of the film, not about a site that names the film in English
        val found = listOf(variant("Interstellar", "2014 • Фильм"))
        assertEquals(
            listOf("Interstellar"),
            Sources.relevant(found, listOf("Интерстеллар", "Interstellar"), "2014").map { it.title },
        )
    }
}
