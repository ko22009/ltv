package ru.lazytv

import android.content.Context

/**
 * One catalog list as TMDB pages: which category and sort order the row came from, and its filter.
 */
data class MoreTile(val title: String, val category: String = "", val sort: String = "", val filtered: Boolean = false) {
    /** One TMDB page: what is left of it after "hide watched", and whether TMDB had nothing on it at all. */
    class Loaded(val titles: List<Title>, val ended: Boolean)

    fun loadPage(context: Context, page: Int): Loaded {
        val list = Tmdb.categories.first { it.id == category }
        if (!filtered) return Tmdb.load(context, list, sort, page).let { Loaded(withoutWatched(context, it, false), it.isEmpty()) }
        // the filters chosen on the list page are read at the moment of loading, so every page of the grid agrees
        val filter = CatalogFilter.load(context, category)
        val found = Tmdb.load(context, list, sort, page, filter.query(list.tv))
        return Loaded(withoutWatched(context, found, filter.hideWatched), found.isEmpty())
    }

    /** The first titles of the list for a row: pages made up only of watched titles are skipped. */
    fun load(context: Context, page: Int = 1): List<Title> {
        var at = page
        while (at < page + MAX_SKIPPED_PAGES) {
            val loaded = loadPage(context, at++)
            if (loaded.titles.isNotEmpty() || loaded.ended) return loaded.titles
        }
        return emptyList()
    }

    companion object {
        /** Watched titles leave the list when the list's own filter or the global switch in the settings asks for it. */
        fun withoutWatched(context: Context, titles: List<Title>, listAsks: Boolean): List<Title> =
            if (listAsks) titles.filter { !Watched.has(context, it) } else titles

        /** How many pages in a row may hold only watched titles before the row gives up. */
        private const val MAX_SKIPPED_PAGES = 5
    }
}
