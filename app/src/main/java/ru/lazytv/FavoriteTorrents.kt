package ru.lazytv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One film of the bookmarks page with every torrent saved under it: the page draws one card per film, not per release. */
data class SavedFilm(val film: Title, val torrents: List<Torrent>)

/** The key of a film in the bookmarks: the TMDB id alone is not enough, a film and a series may share it. */
fun Title.favoriteKey() = "$id|$tv"

/**
 * Collapses the saved torrents into one entry per film (TMDB id + tv), in the order the records were saved; a record
 * saved without a film is dropped (such a torrent stands only in the torrents screen, as before). Releases of one film
 * differ by their btih hash, so without this they would draw one card each.
 */
fun groupByFilm(entries: List<Pair<Torrent, Title?>>): List<SavedFilm> {
    val groups = LinkedHashMap<String, SavedFilm>()
    entries.forEach { (torrent, film) ->
        if (film == null) return@forEach
        val saved = groups[film.favoriteKey()]
        when {
            saved == null -> groups[film.favoriteKey()] = SavedFilm(film, listOf(torrent))
            // the same release saved twice (an older version could do it) stays one row
            saved.torrents.none { it.identity() == torrent.identity() } ->
                groups[film.favoriteKey()] = saved.copy(torrents = saved.torrents + torrent)
        }
    }
    return groups.values.toList()
}

/**
 * Torrents marked with the star, kept on the device; the magnet (or the topic address) is enough to start them later.
 * A torrent starred from a film card also keeps that film (poster, year, rating from TMDB): the bookmarks draw it as a film card.
 */
object FavoriteTorrents {
    private const val KEY = "favorite_torrents"

    private fun entries(context: Context): List<Pair<Torrent, Title?>> {
        val array = runCatching { JSONArray(Settings.string(context, KEY, "[]")) }.getOrDefault(JSONArray())
        return (0 until array.length()).map { array.getJSONObject(it) }.map {
            // records saved before the separator became a comma still carry " • "
            val torrent = Torrent(it.optString("title").replace(" • ", ", ").removeSuffix(", null"),it.optString("size"), it.optInt("seeds"), it.optInt("leeches"), it.optString("magnet"), it.optString("source"))
            torrent to it.optJSONObject("tmdb")?.let { film -> runCatching { film.toTitle() }.getOrNull() }
        }
    }

    fun all(context: Context): List<Torrent> = entries(context).map { it.first }

    /** The torrents saved with their film, as cards of that film wearing the mark "ТОРРЕНТ" (the phone list draws one row each). */
    fun cards(context: Context): List<Pair<Torrent, Title>> =
        entries(context).mapNotNull { (torrent, film) -> film?.let { torrent to it.copy(torrentKey = torrent.identity()) } }

    /** The same records collapsed by film: what the TV bookmarks draw, one card per film. */
    fun films(context: Context): List<SavedFilm> = groupByFilm(entries(context))

    fun has(context: Context, torrent: Torrent) = all(context).any { it.identity() == torrent.identity() }

    /** Adds the torrent (with its [film] when known) or removes it when it is already there; returns true when it is in the list afterwards. */
    fun toggle(context: Context, torrent: Torrent, film: Title? = null): Boolean {
        val saved = entries(context)
        val now = saved.none { it.first.identity() == torrent.identity() }
        val list = if (now) listOf(torrent to film) + saved else saved.filter { it.first.identity() != torrent.identity() }
        val array = JSONArray()
        list.take(LIMIT).forEach { (it, tmdb) ->
            val o = JSONObject().put("title", it.title).put("size", it.size).put("seeds", it.seeds).put("leeches", it.leeches)
                .put("magnet", it.magnet).put("source", it.source)
            if (tmdb != null) o.put("tmdb", tmdb.toJson())
            array.put(o)
        }
        Settings.setString(context, KEY, array.toString())
        return now
    }

    private const val LIMIT = 100
}
