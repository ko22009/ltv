package ru.lazytv

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Settings take effect immediately: screens read them when shown, nothing needs a restart. */
object Settings {
    private const val PREFS = "lazytv"

    const val SHOW_ADULT = "show_adult"
    const val SHOW_HORROR = "show_horror"
    const val LANGUAGE = "language"
    const val SOURCE_MODE = "source_mode"
    const val PLAYER = "player"
    const val TORRSERVE = "torrserve"
    const val QUALITY = "quality"
    const val VOICE = "voice"
    const val REMEMBER_POSITION = "remember_position"
    const val AUTO_BYPASS = "auto_bypass"
    const val APP_PROXY = "app_proxy"
    const val CARD_SIZE = "card_size"
    const val APP_PROXY_TORRENTS = "app_proxy_torrents"
    const val TORRENT_SORT = "torrent_sort"
    const val SEARCH_HISTORY = "search_history"
    const val TORRENT_EXACT = "torrent_exact"
    const val TORRENT_MIN_SEEDS = "torrent_min_seeds"
    /** "internal" streams through TorrServe at [TORRSERVE] as LazyTV always did; "external" hands the magnet to
     *  whatever torrent app is installed (TorrServe, TorrServe MatriX, …), the way LazyMedia Deluxe does it. */
    const val TORRENT_CLIENT = "torrent_client"
    /** Comma-separated JacRed servers; empty means the built-in list. */
    const val JACRED_SERVERS = "jacred_servers"
    /** Own Jackett: base address (for example http://192.168.1.10:9117) and its API key. */
    const val JACKETT_URL = "jackett_url"
    const val JACKETT_KEY = "jackett_key"
    const val PARENTAL_PIN = "parental_pin"
    const val AUTO_NEXT = "auto_next"
    const val CACHE_SOURCES = "cache_sources"
    const val RECOMMENDATIONS = "recommendations"
    /** Address of the JSON that carries the current addresses of sites and trackers (`docs/remote-config.md`). */
    const val REMOTE_URL = "remote_url"

    /** Choices of the "minimum seeders" filter, in the order the chip on the torrent screen cycles through. */
    val MIN_SEEDS = listOf(0, 1, 3, 5, 10)

    fun service(id: String) = "service_$id"

    /** The address the user typed for a source or tracker instead of the one from the config. */
    fun baseKey(id: String) = "base_$id"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, 0)

    /**
     * Calls [onChange] with the changed key, including writes made from the sync thread. The caller keeps the returned
     * listener alive and passes it back to [unwatch] with the view that registered it.
     */
    fun watch(context: Context, onChange: (String) -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null) onChange(key)
        }
        prefs(context).registerOnSharedPreferenceChangeListener(listener)
        return listener
    }

    fun unwatch(context: Context, listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs(context).unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun bool(context: Context, key: String, default: Boolean = true): Boolean =
        prefs(context).getBoolean(key, default)

    fun setBool(context: Context, key: String, value: Boolean) {
        prefs(context).edit().putBoolean(key, value).apply()
        Sync.dataChanged(context, key)
    }

    fun string(context: Context, key: String, default: String): String =
        prefs(context).getString(key, default) ?: default

    fun setString(context: Context, key: String, value: String) {
        prefs(context).edit().putString(key, value).apply()
        Sync.dataChanged(context, key)
    }

    fun remove(context: Context, key: String) {
        prefs(context).edit().remove(key).apply()
        Sync.dataChanged(context, key)
    }

    /** Keys in the shared "lazytv" file that hold user data rather than preferences. */
    private val USER_DATA_KEYS = setOf(
        "favorites", "history", "watched_titles", "favorite_torrents",
        "last_backup_at", "recommendation_ids", "recommendation_channel",
    )

    /** Resets settings, manual addresses and catalog filters while keeping bookmarks, history and watched marks. */
    fun resetSettingsOnly(context: Context) {
        val p = prefs(context)
        val edit = p.edit()
        for (key in p.all.keys) {
            if (key !in USER_DATA_KEYS) edit.remove(key)
        }
        edit.apply()
        context.getSharedPreferences("remote", 0).edit().clear().apply()
        context.getSharedPreferences("catalog_filters", 0).edit().clear().apply()
        Sync.dataChanged(context)
    }

    /** Changes whenever any setting changes; screens compare it to know when to redraw. */
    fun snapshot(context: Context): String = prefs(context).all.toSortedMap().toString()
}

/**
 * Reading and writing of the JSON lists kept in the settings: bookmarks, history, watched cards, positions, favourite
 * episodes, search terms. One place for the shape of every stored list and for its version: a change of the shape is
 * made here, and the reader keeps taking what older builds wrote.
 *
 * Version 1 is a plain JSON array, the shape every build wrote before this module existed. The version stays in the
 * module and is not put into the value on purpose: the text on an installed device must not change, or a build from
 * before this change would read its own data as broken.
 */
object Storage {
    /** Version of the stored list shape; 1 is the plain JSON array of records that earlier builds wrote. */
    const val VERSION = 1

    /** Records of a stored list, in the saved order. A broken text or a foreign shape is an empty list, never a crash. */
    fun objects(raw: String?): List<JSONObject> = runCatching {
        val array = JSONArray(raw ?: "[]")
        (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }.getOrDefault(emptyList())

    /** Plain terms of a stored list (the search history), in the saved order; empty pieces are dropped. */
    fun strings(raw: String?): List<String> = runCatching {
        val array = JSONArray(raw ?: "[]")
        (0 until array.length()).map { array.optString(it) }.filter { it.isNotEmpty() }
    }.getOrDefault(emptyList())

    /** Titles of a stored list, as written by [Title.toJson]; a record that has no id or name is skipped, not guessed. */
    fun titles(raw: String?): List<Title> =
        objects(raw).mapNotNull { runCatching { it.toTitle() }.getOrNull() }

    fun json(items: List<JSONObject>): String = JSONArray().apply { items.forEach { put(it) } }.toString()

    fun plain(items: List<String>): String = JSONArray().apply { items.forEach { put(it) } }.toString()
}
