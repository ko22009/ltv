package ru.lazytv

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The captions of the source picker: the card and the player read the same rows from one builder, so the commas of the
 * card and the bullets plus the "✓ " mark of the player must stay exactly as they were before it became common.
 */
class SourceRowsTest {
    private val name = "Зверь"
    private val original = "Beast"

    private fun variant(source: String, title: String, note: String) = Variant(source, source, title, note, "$source-1")

    private val own = variant("HDRezka", "Зверь", "2019, 1080p")
    private val sequel = variant("КиноПоиск", "Зверь 2", "2023, 720p")
    private val otherName = variant("Rutube", "Beast", "")
    private val variants = listOf(own, sequel, otherName)

    @Test
    fun `the card keeps the commas and marks no row`() {
        assertEquals(
            listOf("HDRezka, 2019, 1080p", "Другие годы и части (2)", "Торренты (TorrServe)"),
            sourceItems(variants, "2019", false, false, name, original).map { it.label },
        )
        assertEquals(
            listOf("‹ Назад", "КиноПоиск, Зверь 2, 2023, 720p", "Rutube, Beast"),
            sourceItems(variants, "2019", false, true, name, original).map { it.label },
        )
    }

    @Test
    fun `the player keeps the bullets and marks the playing row`() {
        val playing: (SourceRow) -> Boolean = { row ->
            when (row) {
                is SourceRow.Release -> row.variant == own
                SourceRow.Torrents -> true
                else -> false
            }
        }
        fun player(allYears: Boolean) = sourceItems(
            variants, "2019", false, allYears, name, original, separator = " • ", mark = "✓", current = playing,
        ).map { it.label }

        assertEquals(
            listOf("✓ HDRezka • 2019, 1080p", "Другие годы и части (2)", "✓ Торренты (TorrServe)"),
            player(false),
        )
        assertEquals(
            listOf("‹ Назад", "КиноПоиск • Зверь 2 • 2023, 720p", "Rutube • Beast"),
            player(true),
        )
    }

    @Test
    fun `the rows go back, then releases, other years and torrents`() {
        assertEquals(
            listOf<SourceRow>(SourceRow.Release(own), SourceRow.OtherYears(2), SourceRow.Torrents),
            sourceItems(variants, "2019", false, false, name, original).map { it.row },
        )
        assertEquals(
            listOf<SourceRow>(SourceRow.Back, SourceRow.Release(sequel), SourceRow.Release(otherName)),
            sourceItems(variants, "2019", false, true, name, original).map { it.row },
        )
    }
}
