package ru.lazytv

import com.lmd.dpi.DpiBypass

/**
 * The app's way to the bundled DPI bypass: business code names its hosts and asks for a fresh route here instead of
 * reaching into the vendor class. The bypass core decides the way and keeps its own timing; this facade only forwards.
 */
object Bypass {
    const val TMDB_API = "api.themoviedb.org"
    const val TMDB_IMAGES = "image.tmdb.org"

    /** The catalogue and its posters: the hosts reset when TMDB stops answering (the same order as before). */
    val TMDB_HOSTS = listOf(TMDB_API, TMDB_IMAGES)

    /** Forgets the cached route to [host] (and its pause): the next request decides the way again. */
    fun forget(host: String) = DpiBypass.forget(host)

    /** Forgets the routes to the catalogue and the posters: a paused TMDB is asked again for real. */
    fun forgetTmdb() = TMDB_HOSTS.forEach { DpiBypass.forget(it) }

    /** Drops every cached route: called after a change of network or of the bypass settings. */
    fun clearCache() = DpiBypass.clearCache()
}
