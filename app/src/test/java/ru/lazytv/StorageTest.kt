package ru.lazytv

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bookmarks, history, positions and watched cards live as JSON lists in the settings: a broken round trip or a
 * lost field loses them silently, with no error on the device. These tests run the shape on a plain JVM (app/src/test),
 * the same one [Storage] keeps, and check that a list written by an earlier build is still read.
 */
class StorageTest {
    private fun progress() = JSONObject().put("id", 2085L).put("tv", false).put("name", "Услуга / The Favor")
        .put("poster", "/p.jpg").put("year", "1994").put("pos", 41_000L).put("dur", 5_880_000L)
        .put("at", 1_767_000_000_000L)

    @Test
    fun `records survive a round trip in their order`() {
        val items = listOf(
            progress(),
            JSONObject().put("id", 1399L).put("tv", true).put("season", 2).put("episode", 5).put("pos", 0L),
        )
        val again = Storage.objects(Storage.json(items))
        assertEquals(2, again.size)
        assertEquals(2085L, again[0].getLong("id"))
        assertEquals("Услуга / The Favor", again[0].getString("name"))
        assertEquals(41_000L, again[0].getLong("pos"))
        assertEquals(2, again[1].getInt("season"))
    }

    @Test
    fun `fields added after a record was first saved are kept as they are`() {
        // the sync compares the whole record text: a dropped "rating" would look like a change and rewrite the list
        val record = progress().put("rating", "7.1").put("genre", "Драма, Комедия")
        val again = Storage.objects(Storage.json(listOf(record))).single()
        assertEquals(record.toString(), again.toString())
        assertEquals("Драма, Комедия", again.getString("genre"))
    }

    @Test
    fun `quotes and line breaks in a name do not break the list`() {
        val name = "Он сказал: \"да\"\nи ушёл"
        val again = Storage.objects(Storage.json(listOf(JSONObject().put("id", 1L).put("name", name)))).single()
        assertEquals(name, again.getString("name"))
    }

    @Test
    fun `a title card survives a round trip`() {
        val title = Title(2085, "Услуга", "Описание", "/p.jpg", false, "1994", "7.1", "Комедия, Драма", "/b.jpg")
        assertEquals(listOf(title), Storage.titles(Storage.json(listOf(title.toJson()))))
    }

    @Test
    fun `a list written by an earlier build is read as it is`() {
        // the exact shape older builds kept: a plain JSON array, no envelope, no version inside the value
        val old = "[{\"id\":2085,\"name\":\"Услуга\",\"overview\":\"\",\"poster\":\"\",\"tv\":false," +
            "\"year\":\"1994\",\"rating\":\"\",\"backdrop\":\"\",\"genre\":\"\"}]"
        val titles = Storage.titles(old)
        assertEquals(1, titles.size)
        assertEquals(2085L, titles.single().id)
        assertEquals("1994", titles.single().year)
        assertNull(titles.single().poster)
    }

    @Test
    fun `a bookmark saved before the folders existed counts as a favourite`() {
        val old = """[{"id":2085,"name":"Услуга"}]"""
        val record = Storage.objects(old).single()
        assertEquals(Folder.FAVORITES, Folder.of(record.optString("folder", Folder.FAVORITES.key)))
    }

    @Test
    fun `search terms survive a round trip`() {
        val terms = listOf("матрица", "дюна", "он сказал \"да\"")
        assertEquals(terms, Storage.strings(Storage.plain(terms)))
    }

    @Test
    fun `the shape stays a plain array of the first version`() {
        // an older build parses the stored value as a JSON array; an envelope would look like broken data to it
        assertEquals(1, Storage.VERSION)
        val text = Storage.json(listOf(JSONObject().put("id", 1L)))
        assertTrue(text.startsWith("["))
        assertFalse(text.contains("\"v\""))
    }

    @Test
    fun `broken or foreign text reads as an empty list and never throws`() {
        assertTrue(Storage.objects("").isEmpty())
        assertTrue(Storage.objects(null).isEmpty())
        assertTrue(Storage.objects("{это не json").isEmpty())
        assertTrue(Storage.objects("{\"v\":1}").isEmpty())
        assertTrue(Storage.strings("{это не json").isEmpty())
        // a list of mixed values keeps the records and skips the rest
        assertEquals(1, Storage.objects("[1,\"два\",{\"id\":3}]").size)
    }

    @Test
    fun `a record without a name is skipped instead of ending the list`() {
        val raw = """[{"id":1},{"id":2,"name":"Дюна"}]"""
        assertEquals(listOf("Дюна"), Storage.titles(raw).map { it.name })
    }
}
