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
        assertEquals(0, f.effective(tv = false).yearFrom)
        assertEquals(0, f.effective(tv = false).yearTo)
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
        assertEquals(0, f.effective(tv = false).yearFrom)
        assertEquals(2020, f.normalized().yearTo)
        assertEquals("до 2020", f.describe(movies))
    }

    @Test
    fun `soon drops a year bound that can only be in the past`() {
        val f = CatalogFilter(yearFrom = 2015, yearTo = 2020, release = "soon")
        assertEquals(0, f.effective(tv = false).yearTo)
        assertEquals(2015, f.effective(tv = false).yearFrom)
        val q = f.query(tv = false)
        assertFalse(q, q.contains("lte=2020-12-31"))
        assertTrue(q, q.contains("primary_release_date.gte="))
        // exact caption: the remaining "from" bound keeps its own wording next to the release name
        assertEquals("с 2015, Скоро в кино", f.describe(movies))
    }

    @Test
    fun `soon keeps a year bound on the release side`() {
        val f = CatalogFilter(yearTo = now + 1, release = "soon")
        assertEquals(now + 1, f.effective(tv = false).yearTo)
        assertTrue(f.query(tv = false), f.query(tv = false).contains("lte=${now + 1}-12-31"))
    }

    @Test
    fun `out drops a year bound in the future`() {
        val f = CatalogFilter(yearFrom = now + 1, yearTo = now + 1, release = "out")
        assertEquals(0, f.effective(tv = false).yearFrom)
        val q = f.query(tv = false)
        assertFalse(q, q.contains("gte=${now + 1}-01-01"))
        assertTrue(q, q.contains("primary_release_date.lte="))
        assertEquals("до ${now + 1}, Вышло", f.describe(movies))
    }

    @Test
    fun `out keeps a year bound in the past`() {
        val f = CatalogFilter(yearFrom = 2000, release = "out")
        assertEquals(2000, f.effective(tv = false).yearFrom)
        assertTrue(f.query(tv = false), f.query(tv = false).contains("gte=2000-01-01"))
    }

    @Test
    fun `json without genre and country lists keeps the rest of the filter`() {
        val sparse = """{"from":2020,"to":2024,"rfrom":5,"rto":8,"age":"16+","hide":true,"rel":"out"}"""
        assertEquals(
            CatalogFilter(yearFrom = 2020, yearTo = 2024, ratingFrom = 5, ratingTo = 8, age = "16+", hideWatched = true, release = "out"),
            CatalogFilter.parse(sparse),
        )
    }

    @Test
    fun `series get ordered years without the release rules of films`() {
        val serials = Category(id = "serials", title = "Сериалы", tv = true, query = "", color = 0, onByDefault = true)
        val f = CatalogFilter(yearFrom = 2024, yearTo = 2020)
        val q = f.query(tv = true)
        assertTrue(q, q.contains("first_air_date.gte=2020-01-01"))
        assertTrue(q, q.contains("first_air_date.lte=2024-12-31"))
        assertEquals("2020–2024", f.describe(serials))
        // a release word never comes from the series screen: the year bound must survive it
        val stale = CatalogFilter(yearTo = 2020, release = "soon")
        assertEquals(2020, stale.effective(tv = true).yearTo)
        assertEquals(0, stale.effective(tv = false).yearTo)
        assertTrue(stale.query(tv = true), stale.query(tv = true).contains("lte=2020-12-31"))
    }

    @Test
    fun `normalisation is idempotent`() {
        val f = CatalogFilter(yearFrom = 2024, yearTo = 2020, ratingFrom = 8, ratingTo = 5, release = "soon")
        val once = f.normalized()
        assertEquals(once, once.normalized())
        val effective = f.effective(tv = false)
        assertEquals(effective, effective.normalized().effective(tv = false))
    }

    @Test
    fun `soon asks TMDB from the first day after the cinema window`() {
        val f = CatalogFilter(yearFrom = 2015, yearTo = 2020, release = "soon")
        val soonDate = day(4)
        val q = f.query(tv = false)
        assertTrue(q, q.contains("primary_release_date.gte=$soonDate"))
        assertTrue(q, q.contains("release_date.gte=$soonDate"))
    }

    @Test
    fun `every year bound combination has its own caption`() {
        assertEquals("все", CatalogFilter().yearsText())
        assertEquals("2020–2024", CatalogFilter(yearFrom = 2020, yearTo = 2024).yearsText())
        assertEquals("2010", CatalogFilter(yearFrom = 2010, yearTo = 2010).yearsText())
        assertEquals("с 2000", CatalogFilter(yearFrom = 2000).yearsText())
        assertEquals("до 2010", CatalogFilter(yearTo = 2010).yearsText())
        // captions of the same shapes on the filter line must agree with yearsText
        assertEquals("с 2000", CatalogFilter(yearFrom = 2000).describe(movies))
        assertEquals("до 2010", CatalogFilter(yearTo = 2010).describe(movies))
        assertEquals("2010", CatalogFilter(yearFrom = 2010, yearTo = 2010).describe(movies))
        assertEquals("", CatalogFilter().describe(movies))
    }

    @Test
    fun `every rating bound combination has an ordered caption and query`() {
        assertEquals("любой", CatalogFilter().ratingText())
        assertEquals("любой", CatalogFilter(ratingFrom = 0, ratingTo = 11).ratingText())
        assertEquals("6–10", CatalogFilter(ratingFrom = 6).ratingText())
        assertEquals("1–5", CatalogFilter(ratingTo = 5).ratingText())
        assertEquals("7–7", CatalogFilter(ratingFrom = 7, ratingTo = 7).ratingText())
        assertEquals("рейтинг 6–10", CatalogFilter(ratingFrom = 6).describe(movies))
        assertEquals("рейтинг 1–5", CatalogFilter(ratingTo = 5).describe(movies))
        assertEquals("рейтинг 7–7", CatalogFilter(ratingFrom = 7, ratingTo = 7).describe(movies))
        val q = CatalogFilter(ratingFrom = 6).query(tv = false)
        assertTrue(q, q.contains("vote_average.gte=6&vote_average.lte=10"))
    }

    @Test
    fun `a saved film filter is already in the shape its query sends`() {
        val saved = """{"genres":[],"countries":[],"from":2015,"to":2020,"rfrom":1,"rto":10,"age":"","hide":false,"rel":"soon"}"""
        // films: the bound the release rule drops is gone right after reading, offline from prefs
        assertEquals(0, CatalogFilter.parse(saved, tv = false).yearTo)
        assertEquals("с 2015, Скоро в кино", CatalogFilter.parse(saved, tv = false).describe(movies))
        // series never get the release rule, their saved years stay
        assertEquals(2020, CatalogFilter.parse(saved, tv = true).yearTo)
    }

    private fun day(offset: Int) = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        .format(Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, offset) }.time)
}