package ru.lazytv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** Filters come from prefs and backups of older versions: an inverted or out-of-range bound must not empty the list. */
class CatalogFilterTest {
    private val movies = Category(id = "movies", title = "Фильмы", tv = false, query = "", color = 0, onByDefault = true)
    private val now get() = Calendar.getInstance().get(Calendar.YEAR)

    @Test
    fun `inverted years are ordered in the query and in the caption`() {
        val f = CatalogFilter(yearFrom = 2024, yearTo = 2020)
        val q = f.query(tv = false)
        assertTrue(q, q.contains("primary_release_date.gte=2020-01-01"))
        assertTrue(q, q.contains("primary_release_date.lte=2024-12-31"))
        assertTrue(q.indexOf(".gte=") < q.indexOf(".lte="))
        assertEquals("2020–2024", f.describe(movies))
        assertEquals(2020, f.normalized().yearFrom)
        assertEquals(2024, f.normalized().yearTo)
    }

    @Test
    fun `inverted rating is ordered in the query and in the caption`() {
        val f = CatalogFilter(ratingFrom = 8, ratingTo = 5)
        val q = f.query(tv = false)
        assertTrue(q, q.contains("vote_average.gte=5"))
        assertTrue(q, q.contains("vote_average.lte=8"))
        assertTrue(q.indexOf("vote_average.gte=") < q.indexOf("vote_average.lte="))
        assertEquals("рейтинг 5–8", f.describe(movies))
        assertEquals("5–8", f.ratingText())
    }

    @Test
    fun `both inverted ranges keep one caption matching the query`() {
        val f = CatalogFilter(yearFrom = 2024, yearTo = 2020, ratingFrom = 8, ratingTo = 5)
        assertEquals("2020–2024, рейтинг 5–8", f.describe(movies))
        val q = f.query(tv = false)
        assertTrue(q, q.contains("primary_release_date.gte=2020-01-01"))
        assertTrue(q, q.contains("primary_release_date.lte=2024-12-31"))
    }

    @Test
    fun `json round trip keeps every key and value`() {
        val f = CatalogFilter(
            genres = setOf(35, 18), countries = setOf("US", "RU"), yearFrom = 1990, yearTo = 1999,
            ratingFrom = 6, ratingTo = 9, age = "16+", hideWatched = true, release = "now",
        )
        assertEquals(f, CatalogFilter.parse(f.toJson()))
        assertEquals(f.normalized(), CatalogFilter.parse(f.toJson()))
    }

    @Test
    fun `filter saved by an older version without the release key is read as is`() {
        val old = """{"genres":[35],"countries":["US"],"from":2020,"to":2024,"rfrom":5,"rto":8,"age":"16+","hide":true}"""
        assertEquals(
            CatalogFilter(setOf(35), setOf("US"), 2020, 2024, 5, 8, "16+", true, ""),
            CatalogFilter.parse(old),
        )
    }

    @Test
    fun `broken json falls back to an empty filter`() {
        assertEquals(CatalogFilter(), CatalogFilter.parse("not json"))
    }

    @Test
    fun `years out of limits mean no bound and never reach TMDB`() {
        val f = CatalogFilter(yearFrom = -5, yearTo = now + 50)
        assertEquals(0, f.normalized().yearFrom)
        assertEquals(0, f.normalized().yearTo)
        assertFalse(f.query(tv = false), f.query(tv = false).contains("release_date."))
        assertEquals("все", f.yearsText())
        assertEquals("", f.describe(movies))
    }

    @Test
    fun `rating out of limits means no bound`() {
        val f = CatalogFilter(ratingFrom = 0, ratingTo = 11)
        assertEquals(1, f.normalized().ratingFrom)
        assertEquals(10, f.normalized().ratingTo)
        assertFalse(f.query(tv = false), f.query(tv = false).contains("vote_average"))
        assertEquals("любой", f.ratingText())
    }

    @Test
    fun `inverted years past the new year limit are clamped before ordering`() {
        val f = CatalogFilter(yearFrom = now + 5, yearTo = 2020)
        // the future bound is dropped, the real one stays
        assertEquals(0, f.normalized().yearFrom)
        assertEquals(2020, f.normalized().yearTo)
        assertEquals("до 2020", f.describe(movies))
    }

    @Test
    fun `soon drops a year bound that can only be in the past`() {
        val f = CatalogFilter(yearFrom = 2015, yearTo = 2020, release = "soon")
        assertEquals(0, f.normalized().yearTo)
        assertEquals(2015, f.normalized().yearFrom)
        val q = f.query(tv = false)
        assertFalse(q, q.contains("lte=2020-12-31"))
        assertTrue(q, q.contains("primary_release_date.gte="))
        // the caption must not promise a range the query no longer asks for
        assertFalse(f.describe(movies), f.describe(movies).contains("2020"))
    }

    @Test
    fun `soon keeps a year bound on the release side`() {
        val f = CatalogFilter(yearTo = now + 1, release = "soon")
        assertEquals(now + 1, f.normalized().yearTo)
        assertTrue(f.query(tv = false), f.query(tv = false).contains("lte=${now + 1}-12-31"))
    }

    @Test
    fun `out drops a year bound in the future`() {
        val f = CatalogFilter(yearFrom = now + 1, yearTo = now + 1, release = "out")
        assertEquals(0, f.normalized().yearFrom)
        val q = f.query(tv = false)
        assertFalse(q, q.contains("gte=${now + 1}-01-01"))
        assertTrue(q, q.contains("primary_release_date.lte="))
        assertFalse(f.describe(movies), f.describe(movies).contains("с ${now + 1}"))
    }

    @Test
    fun `out keeps a year bound in the past`() {
        val f = CatalogFilter(yearFrom = 2000, release = "out")
        assertEquals(2000, f.normalized().yearFrom)
        assertTrue(f.query(tv = false), f.query(tv = false).contains("gte=2000-01-01"))
    }
}