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

    /** The master switch from Settings.AUTO_BYPASS; it also tells whether the bypass was started. */
    var enabled: Boolean
        get() = DpiBypass.enabled
        set(value) { DpiBypass.enabled = value }

    /** The LazyMedia proxy is the last resort for the catalogue; the torrent sites have a switch of their own. */
    var appProxyAllowed: Boolean
        get() = DpiBypass.appProxyAllowed
        set(value) { DpiBypass.appProxyAllowed = value }

    var appProxyTorrentsAllowed: Boolean
        get() = DpiBypass.appProxyTorrentsAllowed
        set(value) { DpiBypass.appProxyTorrentsAllowed = value }

    /** Development only: a ByeDPI already running elsewhere (the emulator cannot run the bundled one). */
    var externalSocksHost: String?
        get() = DpiBypass.externalSocksHost
        set(value) { DpiBypass.externalSocksHost = value }

    var externalSocksPort: Int
        get() = DpiBypass.externalSocksPort
        set(value) { DpiBypass.externalSocksPort = value }

    /** Path of the catalogue request used by the probe; it carries the TMDB key, so the app sets it. */
    var apiProbePath: String
        get() = DpiBypass.apiProbePath
        set(value) { DpiBypass.apiProbePath = value }

    /** Where the working strategy index is kept next to the dead marks. */
    var strategyFile: java.io.File?
        get() = DpiBypass.strategyFile
        set(value) { DpiBypass.strategyFile = value }

    /** Starts the bypass once, or brings it back after enabling it again; never throws. */
    fun start(nativeLibraryDir: String) = DpiBypass.start(nativeLibraryDir)

    /** Decides the routes in the background after [delayMs], one host at a time. */
    fun warmLater(hosts: Array<String>, delayMs: Long) = DpiBypass.warmLater(hosts, delayMs)

    /** One line for the error screen about what the bypass does for [host]. */
    fun status(host: String) = DpiBypass.status(host)

    /** Forgets the cached route to [host] (and its pause): the next request decides the way again. */
    fun forget(host: String) = DpiBypass.forget(host)

    /** Forgets the routes to the catalogue and the posters: a paused TMDB is asked again for real. */
    fun forgetTmdb() = TMDB_HOSTS.forEach { DpiBypass.forget(it) }

    /** Drops every cached route: called after a change of network or of the bypass settings. */
    fun clearCache() = DpiBypass.clearCache()
}
