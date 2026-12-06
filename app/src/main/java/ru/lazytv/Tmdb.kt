package ru.lazytv

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Title(
    val id: Long,
    val name: String,
    val overview: String,
    val poster: String?,
    val tv: Boolean,
    val year: String = "",
    val rating: String = "",
    /** Up to two genre names taken from the list answer; empty when the list carries none. */
    val genre: String = "",
    val backdrop: String? = null,
    /** Set only on the card of a saved torrent (the identity of the torrent): it wears the mark "ТОРРЕНТ" and opens the preload. */
    val torrentKey: String = "",
    /** How many releases of the film are saved: the mark of a collapsed card reads "ТОРРЕНТ ×N" ([Cinema.caption]). */
    val torrentCount: Int = 0,
)

/** A list or a service category: what to ask TMDB for. */
data class Category(val id: String, val title: String, val tv: Boolean, val query: String, val color: Int, val onByDefault: Boolean)

/** A video source the lists draw from; switched on or off in the settings. */
data class Service(val id: String, val name: String)

object Tmdb {
    private const val BASE = "https://api.themoviedb.org/3"

    /**
     * Lists on the left menu: films and series only. There is no list per genre and no "18+": the genre, country,
     * years, age mark and the rest are picked with the filters of films and series.
     */
    val categories = listOf(
        Category("movies", "Фильмы", false, "", 0xFF0555A0.toInt(), true),
        Category("serials", "Сериалы", true, "", 0xFF673AB7.toInt(), true),
    )

    val services = listOf(
        Service("encyclopedia", "ENCYCLOPEDIA"),
        Service("hdrezka", "HDREZKA"),
        Service("kinodb", "KINODB"),
        Service("zetflix", "ZETFLIX"),
        Service("seasonvar", "SEASONVAR"),
        Service("octopus", "OCTOPUS"),
        Service("lordfilm", "LORDFILM"),
        Service("kinogo", "KINOGO"),
        Service("lostfilm", "LOSTFILM"),
        Service("anilibria", "ANILIBRIA"),
        Service("torrentino", "TORRENTINO"),
    )

    /** Rows shown inside every category, named like the Kinopoisk collections: title to sort order. */
    val rows = listOf(
        "Популярное" to "popularity.desc",
        "Лучшее за всё время" to "vote_average.desc&vote_count.gte=2000",
        "Новинки" to "primary_release_date.desc&vote_count.gte=50",
        "Лучшее в этом году" to "vote_average.desc&vote_count.gte=200&year=THIS_YEAR",
    )

    /** A ready-made TMDB list: title, kind (movie/tv), list path, extra query. */
    class Collection(val title: String, val tv: Boolean, val path: String, val extra: String = "")

    fun loadCollection(context: Context, collection: Collection, page: Int = 1): List<Title> {
        val language = Settings.string(context, Settings.LANGUAGE, "ru-RU")
        val kind = if (collection.tv) "tv" else "movie"
        val url = "$BASE/$kind/${collection.path}?api_key=${BuildConfig.TMDB_KEY}&language=$language${collection.extra}&page=$page"
        cachedList(url)?.let { return it }
        return parse(download(context, url), collection.tv).also { rememberList(url, it) }
    }

    /** Both lists (films and series) are always on the left menu: there is no setting for them any more. */
    @Suppress("UNUSED_PARAMETER")
    fun visibleCategories(context: Context): List<Category> = categories

    fun load(context: Context, category: Category, sort: String, page: Int = 1, extra: String = ""): List<Title> {
        val url = listUrl(context, category, sort, page, extra)
        cachedList(url)?.let { return it }
        return parse(download(context, url), category.tv).also { rememberList(url, it) }
    }

    /** The page already fetched: it stands at once, without skeletons. */
    fun peekPage(context: Context, category: Category, sort: String, page: Int = 1, extra: String = ""): List<Title>? =
        cachedList(listUrl(context, category, sort, page, extra))

    private fun listUrl(context: Context, category: Category, sort: String, page: Int, extra: String): String {
        val kind = if (category.tv) "tv" else "movie"
        val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val yearParam = if (category.tv) "first_air_date_year" else "primary_release_year"
        val sortKey = (if (category.tv) sort.replace("primary_release_date", "first_air_date") else sort)
            .replace("year=THIS_YEAR", "$yearParam=$year")
        val language = Settings.string(context, Settings.LANGUAGE, "ru-RU")
        val raw = "api_key=${BuildConfig.TMDB_KEY}&language=$language&sort_by=$sortKey${category.query}$extra&page=$page"
        return "$BASE/discover/$kind?${cleanParams(raw)}"
    }

    /** Deduplicates query keys; keeps the highest threshold for vote_count.gte to prevent TMDB 400 Bad Request. */
    private fun cleanParams(raw: String): String {
        val params = raw.split('&').filter { it.isNotEmpty() }
        val map = linkedMapOf<String, String>()
        for (p in params) {
            val idx = p.indexOf('=')
            if (idx == -1) continue
            val key = p.substring(0, idx)
            val value = p.substring(idx + 1)
            if (key == "vote_count.gte") {
                val current = map[key]?.toIntOrNull() ?: 0
                val incoming = value.toIntOrNull() ?: 0
                map[key] = maxOf(current, incoming).toString()
            } else {
                map[key] = value
            }
        }
        return map.entries.joinToString("&") { "${it.key}=${it.value}" }
    }

    private fun parse(json: String, tv: Boolean): List<Title> {
        val results = JSONObject(json).getJSONArray("results")
        return (0 until results.length()).mapNotNull { toTitle(results.getJSONObject(it), tv) }
    }

    private fun toTitle(item: JSONObject, tv: Boolean): Title? {
        val name = item.str("title").ifEmpty { item.str("name") }
        val date = item.str("release_date").ifEmpty { item.str("first_air_date") }
        return if (name.isEmpty()) null
        else Title(
            item.getLong("id"), name, item.str("overview"),
            item.str("poster_path").ifEmpty { null }, tv,
            date.take(4), String.format(java.util.Locale.US, "%.1f", item.optDouble("vote_average", 0.0)),
            genreText(item.optJSONArray("genre_ids")),
            item.str("backdrop_path").ifEmpty { null },
        )
    }

    /** Short Russian names of TMDB genre ids (films and series use different ids for a few genres). */
    private val genreNames = mapOf(
        28 to "Боевик", 12 to "Приключения", 16 to "Мультфильм", 35 to "Комедия", 80 to "Криминал",
        99 to "Документальный", 18 to "Драма", 10751 to "Семейный", 14 to "Фэнтези", 36 to "История",
        27 to "Ужасы", 10402 to "Музыка", 9648 to "Детектив", 10749 to "Мелодрама", 878 to "Фантастика",
        10770 to "Телефильм", 53 to "Триллер", 10752 to "Военный", 37 to "Вестерн",
        10759 to "Боевик и приключения", 10762 to "Детский", 10764 to "Реалити", 10765 to "Фантастика",
        10766 to "Мыльная опера", 10767 to "Ток-шоу", 10768 to "Политика",
    )

    private fun genreText(ids: org.json.JSONArray?): String {
        if (ids == null) return ""
        return (0 until ids.length()).mapNotNull { genreNames[ids.optInt(it)] }.take(2).joinToString(", ")
    }

    /** Movies and series matching the typed or spoken words (people are skipped). */
    fun search(context: Context, query: String): List<Title> {
        val language = Settings.string(context, Settings.LANGUAGE, "ru-RU")
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        val results = JSONObject(download(context, "$BASE/search/multi?api_key=${BuildConfig.TMDB_KEY}&language=$language&include_adult=false&query=$encoded"))
            .getJSONArray("results")
        return (0 until results.length()).mapNotNull { i ->
            val item = results.getJSONObject(i)
            when (item.str("media_type")) {
                "movie" -> toTitle(item, false)
                "tv" -> toTitle(item, true)
                else -> null
            }
        }
    }

    class Details(
        val originalTitle: String, val tagline: String, val genres: List<String>, val countries: List<String>,
        val runtime: Int, val age: String, val date: String, val director: String, val cast: List<String>,
        val seasons: Int, val backdrop: String,
        /** The next announced episode of a series, already formatted; empty for films and finished series. */
        val nextEpisode: String = "",
        /** The same cast with TMDB person ids, so a name can open the actor page. */
        val castPeople: List<Person> = emptyList(),
        /** Poster path from TMDB; used when the list did not pass a poster to the card. */
        val poster: String = "",
        /** Directors (or series creators) with TMDB person ids, so the card can link to their pages too. */
        val directors: List<Person> = emptyList(),
        /** Up to 5 backdrops (covers) from TMDB for the rotating banner on the card. */
        val backdrops: List<String> = emptyList(),
        /** All poster paths from TMDB for the gallery. */
        val posters: List<String> = emptyList(),
        /** All backdrop paths from TMDB for the gallery. */
        val allBackdrops: List<String> = emptyList(),
        val overview: String = "",
        /** A film shown again in the cinemas of Russia years after its premiere: the date of that run ("yyyy-MM-dd"); empty otherwise. */
        val cinemaDate: String = "",
        /** The title in the app language: the card shows it as the heading when the list gave the original-script one. */
        val title: String = "",
    )

    /** An actor of the cast: the TMDB id of the person page, the name, the photo path and the role played. */
    data class Person(val id: Long, val name: String, val photo: String = "", val role: String = "")

    private val detailCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Details>>()
    private val detailPending = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.FutureTask<Details>>()
    private const val DETAIL_TTL_MS = 15 * 60 * 1000L

    private fun detailKey(context: Context, id: Long, tv: Boolean) =
        "$tv:$id:${Settings.string(context, Settings.LANGUAGE, "ru-RU")}"

    /** True when the details are already in the memory cache: the card opens without waiting for the network. */
    fun isCached(context: Context, id: Long, tv: Boolean): Boolean =
        detailCache[detailKey(context, id, tv)]?.let { System.currentTimeMillis() - it.first < DETAIL_TTL_MS } ?: false

    /** Card details if they are already in the memory cache; null otherwise. */
    fun peekDetails(context: Context, id: Long, tv: Boolean): Details? {
        val key = detailKey(context, id, tv)
        val hit = detailCache[key] ?: return null
        if (System.currentTimeMillis() - hit.first < DETAIL_TTL_MS) return hit.second
        detailCache.remove(key)
        return null
    }

    /**
     * Card details with a short memory cache: when the user only moves through the lists, the card is prefetched
     * on focus, so opening it does not wait for the network a second time.
     */
    fun detailsCached(context: Context, id: Long, tv: Boolean): Details {
        val key = detailKey(context, id, tv)
        detailCache[key]?.let { (time, details) ->
            if (System.currentTimeMillis() - time < DETAIL_TTL_MS) return details
        }
        val task = java.util.concurrent.FutureTask { details(context, id, tv) }
        val pending = detailPending.putIfAbsent(key, task)
        if (pending != null) return pending.get()
        try {
            task.run()
            val details = task.get()
            detailCache[key] = System.currentTimeMillis() to details
            // the cache is only for fast card opening: never let it grow without a limit
            if (detailCache.size > 80) {
                detailCache.entries.sortedBy { it.value.first }.take(detailCache.size - 80)
                    .forEach { detailCache.remove(it.key) }
            }
            return details
        } finally {
            detailPending.remove(key)
        }
    }

    /** What a card in a row shows besides the list data: the runtime and the genres. */
    /** The rating ("7.4", empty when TMDB has none) and up to two genres of a title: what a card of a list shows besides the poster. */
    fun cardInfo(context: Context, id: Long, tv: Boolean): Pair<String, String> {
        val kind = if (tv) "tv" else "movie"
        val language = Settings.string(context, Settings.LANGUAGE, "ru-RU")
        val o = JSONObject(download(context, "$BASE/$kind/$id?api_key=${BuildConfig.TMDB_KEY}&language=$language"))
        val rating = o.optDouble("vote_average", 0.0).takeIf { it > 0 }?.let { String.format(java.util.Locale.US, "%.1f", it) }.orEmpty()
        val genres = o.optJSONArray("genres")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it).str("name") }.filter { it.isNotEmpty() }
        }.orEmpty().take(2).joinToString(", ")
        return rating to genres
    }

    class RowInfo(val runtime: Int, val genres: List<String>)

    private val rowInfoCache = java.util.concurrent.ConcurrentHashMap<String, RowInfo>()

    /**
     * Runtime and genres for a card in a row. The list answer has no runtime, and the full details (cast, ratings, images)
     * are far heavier than one number, so a row asks for the short answer; the full details are loaded when a card is opened
     * or focused. Details already in memory are used as they are. The number of requests is the same, only each answer is smaller.
     */
    fun rowInfo(context: Context, id: Long, tv: Boolean): RowInfo {
        peekDetails(context, id, tv)?.let { return RowInfo(it.runtime, it.genres) }
        val key = detailKey(context, id, tv)
        rowInfoCache[key]?.let { return it }
        val kind = if (tv) "tv" else "movie"
        val language = Settings.string(context, Settings.LANGUAGE, "ru-RU")
        val o = JSONObject(download(context, "$BASE/$kind/$id?api_key=${BuildConfig.TMDB_KEY}&language=$language"))
        val genres = o.optJSONArray("genres")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it).str("name") }.filter { it.isNotEmpty() }
        } ?: emptyList()
        val runtime = if (tv) o.optJSONArray("episode_run_time")?.optInt(0) ?: 0 else o.optInt("runtime")
        val info = RowInfo(runtime, genres)
        // small entries, but still never unbounded
        if (rowInfoCache.size > 400) rowInfoCache.clear()
        rowInfoCache[key] = info
        return info
    }

    /** Full card data: original title, genres, countries, runtime, age rating, director and cast. */
    fun details(context: Context, id: Long, tv: Boolean): Details {
        val kind = if (tv) "tv" else "movie"
        val language = Settings.string(context, Settings.LANGUAGE, "ru-RU")
        val extra = if (tv) "credits,content_ratings,images" else "credits,release_dates,images"
        val langCode = language.take(2).lowercase()
        val o = JSONObject(download(context, "$BASE/$kind/$id?api_key=${BuildConfig.TMDB_KEY}&language=$language&append_to_response=$extra&include_image_language=$langCode,en,null"))
        fun names(key: String): List<String> {
            val a = o.optJSONArray(key) ?: return emptyList()
            return (0 until a.length()).map { a.getJSONObject(it).str("name") }.filter { it.isNotEmpty() }
        }
        val credits = o.optJSONObject("credits")
        val castPeople = credits?.optJSONArray("cast")?.let { a ->
            (0 until minOf(a.length(), 20)).mapNotNull { i ->
                val p = a.getJSONObject(i)
                val name = p.str("name")
                if (name.isEmpty()) null else Person(p.optLong("id"), name, p.str("profile_path"), p.str("character"))
            }
        } ?: emptyList()
        val cast = castPeople.map { it.name }
        val crew = credits?.optJSONArray("crew")
        val directorPeople = mutableListOf<Person>()
        if (crew != null) {
            for (i in 0 until crew.length()) {
                val member = crew.getJSONObject(i)
                val name = member.str("name")
                if (member.str("job") == "Director" && name.isNotEmpty()) {
                    directorPeople.add(Person(member.optLong("id"), name, member.str("profile_path"), "Режиссёр"))
                }
            }
        }
        if (directorPeople.isEmpty()) {
            o.optJSONArray("created_by")?.let { creators ->
                for (i in 0 until creators.length()) {
                    val c = creators.getJSONObject(i)
                    val name = c.str("name")
                    if (name.isNotEmpty()) {
                        directorPeople.add(Person(c.optLong("id"), name, c.str("profile_path"), "Создатель"))
                    }
                }
            }
        }
        val uniqueDirectors = directorPeople.distinctBy { if (it.id > 0L) it.id else it.name }
        val director = uniqueDirectors.joinToString(", ") { it.name }
        var age = ""
        // the American mark, used only when TMDB has no Russian one
        var usAge = ""
        var cinemaDate = ""
        if (tv) {
            val a = o.optJSONObject("content_ratings")?.optJSONArray("results")
            if (a != null) for (i in 0 until a.length()) {
                val r = a.getJSONObject(i)
                if (r.str("iso_3166_1") == "RU") age = r.str("rating")
                else if (r.str("iso_3166_1") == "US" && usAge.isEmpty()) usAge = r.str("rating")
            }
        } else {
            val a = o.optJSONObject("release_dates")?.optJSONArray("results")
            // the latest theatrical date in Russia that has already come (or comes within the "now playing" window, 3 days)
            val limit = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(
                java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, 3) }.time)
            var theatrical = ""
            if (a != null) for (i in 0 until a.length()) {
                val r = a.getJSONObject(i)
                if (r.str("iso_3166_1") == "US" && usAge.isEmpty()) {
                    val list = r.optJSONArray("release_dates")
                    if (list != null) for (j in 0 until list.length()) {
                        val c = list.getJSONObject(j).str("certification")
                        if (usAge.isEmpty() && c.isNotEmpty()) usAge = c
                    }
                }
                if (r.str("iso_3166_1") == "RU") {
                    val list = r.optJSONArray("release_dates")
                    if (list != null) for (j in 0 until list.length()) {
                        val item = list.getJSONObject(j)
                        val c = item.str("certification")
                        if (age.isEmpty() && c.isNotEmpty()) age = c
                        val date = item.str("release_date").take(10)
                        if ((item.optInt("type") == 2 || item.optInt("type") == 3) && date <= limit && date > theatrical) theatrical = date
                    }
                }
            }
            // a re-release: the cinema date is years after the first premiere ("Донни Дарко", 2001, in the cinemas again in 2026)
            val first = o.str("release_date").take(4).toIntOrNull()
            val again = theatrical.take(4).toIntOrNull()
            if (first != null && again != null && again - first >= 2) cinemaDate = theatrical
        }
        if (age.isEmpty()) age = ageFromUs(usAge)
        val runtime = if (tv) o.optJSONArray("episode_run_time")?.optInt(0) ?: 0 else o.optInt("runtime")
        // TMDB names the countries in English whatever the language is: take the name from the country code instead
        val countries = o.optJSONArray("production_countries")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map { c ->
                java.util.Locale("", c.str("iso_3166_1")).getDisplayCountry(java.util.Locale.forLanguageTag(language))
                    .ifEmpty { c.str("name") }
            }
        } ?: emptyList()
        val next = o.optJSONObject("next_episode_to_air")
        val nextEpisode = if (next == null) "" else {
            val season = next.optInt("season_number")
            val episode = next.optInt("episode_number")
            listOf(
                if (season > 0 && episode > 0) "S${season}E$episode" else "",
                next.str("name"), next.str("air_date"),
            ).filter { it.isNotEmpty() }.joinToString(" • ")
        }
        val images = o.optJSONObject("images")
        val backdropList = mutableListOf<String>()
        val mainBackdrop = o.str("backdrop_path")
        if (mainBackdrop.isNotEmpty()) backdropList.add(mainBackdrop)
        val rawBackdrops = images?.optJSONArray("backdrops")
        if (rawBackdrops != null) {
            for (i in 0 until rawBackdrops.length()) {
                val b = rawBackdrops.getJSONObject(i)
                val path = b.str("file_path")
                if (path.isNotEmpty()) backdropList.add(path)
            }
        }
        val posterList = mutableListOf<String>()
        val mainPoster = o.str("poster_path")
        if (mainPoster.isNotEmpty()) posterList.add(mainPoster)
        val rawPosters = images?.optJSONArray("posters")
        if (rawPosters != null) {
            for (i in 0 until rawPosters.length()) {
                val p = rawPosters.getJSONObject(i)
                val path = p.str("file_path")
                if (path.isNotEmpty()) posterList.add(path)
            }
        }
        val allPosters = posterList.distinct()
        val allBackdrops = backdropList.distinct()
        val distinctBackdrops = allBackdrops.take(5)
        return Details(
            o.str("original_title").ifEmpty { o.str("original_name") }, o.str("tagline"),
            names("genres"), countries, runtime, age,
            o.str("release_date").ifEmpty { o.str("first_air_date") }, director, cast,
            o.optInt("number_of_seasons"), mainBackdrop, nextEpisode, castPeople,
            o.str("poster_path"), uniqueDirectors, distinctBackdrops,
            allPosters, allBackdrops, o.str("overview"), cinemaDate,
            o.str("title").ifEmpty { o.str("name") },
        )
    }

    /** One acting or directing credit of a person: a catalog title and the role. */
    class Credit(val title: Title, val role: String)

    /** The person page (actor or director): photo, facts, biography and the best-known films and series. */
    class PersonPage(
        val name: String, val biography: String, val birthday: String, val place: String,
        val photo: String?, val credits: List<Credit>, val role: String = "",
    )

    fun person(context: Context, id: Long): PersonPage {
        val language = Settings.string(context, Settings.LANGUAGE, "ru-RU")
        val o = JSONObject(download(context, "$BASE/person/$id?api_key=${BuildConfig.TMDB_KEY}&language=$language&append_to_response=combined_credits"))
        val department = o.str("known_for_department")
        val roleName = when (department) {
            "Directing" -> "Режиссёр"
            "Acting" -> "Актёр"
            "Writing" -> "Сценарист"
            "Production" -> "Продюсер"
            "Creator" -> "Создатель"
            else -> ""
        }
        fun parseCredit(c: JSONObject, role: String, weightBoost: Double = 1.0): Pair<Credit, Double>? {
            val tv = c.str("media_type") == "tv"
            val name = c.str("title").ifEmpty { c.str("name") }
            if (name.isEmpty()) return null
            val date = c.str("release_date").ifEmpty { c.str("first_air_date") }
            val title = Title(
                c.optLong("id"), name, c.str("overview"), c.str("poster_path").takeIf { it.isNotEmpty() }, tv,
                date.take(4), String.format(java.util.Locale.US, "%.1f", c.optDouble("vote_average", 0.0)),
                genreText(c.optJSONArray("genre_ids")),
                c.str("backdrop_path").takeIf { it.isNotEmpty() },
            )
            return Credit(title, role) to (c.optDouble("popularity", 0.0) * weightBoost)
        }
        val combined = o.optJSONObject("combined_credits")
        val crewArray = combined?.optJSONArray("crew")
        val directJobs = setOf("Director", "Series Director", "Co-Director", "Creator")
        val crewCredits = if (crewArray == null) emptyList() else (0 until crewArray.length()).mapNotNull { i ->
            val c = crewArray.getJSONObject(i)
            val job = c.str("job")
            if (job in directJobs || c.str("department") == "Directing") {
                // boost directing works so a director's own films stand ahead of minor cameo appearances
                parseCredit(c, if (job == "Creator") "Создатель" else "Режиссёр", if (department == "Directing") 100.0 else 2.0)
            } else null
        }
        val castArray = combined?.optJSONArray("cast")
        val selfRoles = setOf("self", "himself", "herself", "играет самого себя", "играет саму себя")
        val castCredits = if (castArray == null) emptyList() else (0 until castArray.length()).mapNotNull { i ->
            val c = castArray.getJSONObject(i)
            val character = c.str("character").trim()
            if (crewCredits.isNotEmpty() && character.lowercase() in selfRoles) return@mapNotNull null
            parseCredit(c, character)
        }
        val credits = (crewCredits + castCredits)
            .sortedByDescending { it.second }
            .distinctBy { it.first.title.tv to it.first.title.id }
            .take(40)
            .map { it.first }
        return PersonPage(
            o.str("name"), o.str("biography"), o.str("birthday"), o.str("place_of_birth"),
            o.str("profile_path").takeIf { it.isNotEmpty() }, credits, roleName,
        )
    }

    /** YouTube key of the first trailer, trying the catalog language first and English after it. */
    fun trailerKey(context: Context, id: Long, tv: Boolean): String? {
        val kind = if (tv) "tv" else "movie"
        for (language in listOf(Settings.string(context, Settings.LANGUAGE, "ru-RU"), "en-US").distinct()) {
            val results = JSONObject(download(context, "$BASE/$kind/$id/videos?api_key=${BuildConfig.TMDB_KEY}&language=$language"))
                .getJSONArray("results")
            for (i in 0 until results.length()) {
                val video = results.getJSONObject(i)
                if (video.str("site") == "YouTube" && video.str("type") == "Trailer") {
                    return video.getString("key")
                }
            }
        }
        return null
    }

    /**
     * The answers are kept on the device: the lists and the cards are opened again and again, and every opening used to
     * ask TMDB. Half a day old data is still better than a spinner; the lifetime is one number to tune later.
     */
    private fun download(context: Context, address: String): String {
        cleanCacheIfDue(context)
        val file = cacheFile(context, address)
        if (file.isFile && System.currentTimeMillis() - file.lastModified() < CACHE_MS) {
            Connectivity.check() // a cached answer says nothing about the network: ask the server for real
            return file.readText()
        }
        var attempt = 0
        var answer: String? = null
        while (answer == null) {
            attempt++
            val connection = Connectivity.open(address)
            connection.connectTimeout = 8000
            connection.readTimeout = 20000
            try {
                // a refused key and an exhausted quota arrive as a bare status line: read it before the body, otherwise
                // both turn into a nameless HTTP error and the 429 keeps the app knocking on TMDB
                val status = connection.responseCode
                tmdbStatusMessage(status)?.let { message ->
                    if (status == 429) Connectivity.quotaSpent()
                    throw IllegalStateException(message)
                }
                answer = connection.inputStream.use {
                    ClockCheck.observe(connection.date)
                    it.readBytes().toString(Charsets.UTF_8)
                }
            } catch (e: Exception) {
                android.util.Log.w("LazyTvTmdb", "attempt $attempt failed: $e | " + Errors.details(e, java.net.URL(address).host))
                // a failed connect drops the cached route (DpiBypass.connectFailed): one more try picks the route again,
                // and the "no internet" plate waits for the last answer
                if (attempt < 2 && Errors.isNetwork(e)) {
                    Thread.sleep(1500)
                    continue
                }
                // only a silent server counts (timeout, refused, no address): an HTTP error code is an answer
                if (Errors.isNetwork(e)) Connectivity.report(false) else Connectivity.report(true)
                throw e
            }
        }
        val body: String = answer
        Connectivity.report(true)
        runCatching { file.apply { parentFile?.mkdirs(); writeText(body) } }
        return body
    }

    /** Lists already fetched: a page opened again stands at once instead of waiting for the network and showing skeletons. */
    private class CachedList(val titles: List<Title>, val at: Long)
    private val listCache = java.util.concurrent.ConcurrentHashMap<String, CachedList>()
    private const val LIST_TTL_MS = 10 * 60 * 1000L
    private const val LIST_CACHE_MAX = 60

    private fun cachedList(url: String): List<Title>? {
        val hit = listCache[url] ?: return null
        if (System.currentTimeMillis() - hit.at > LIST_TTL_MS) {
            listCache.remove(url)
            return null
        }
        return hit.titles
    }

    private fun rememberList(url: String, titles: List<Title>) {
        listCache[url] = CachedList(titles, System.currentTimeMillis())
        // every filter and page adds an entry: never let the memory cache grow with them
        if (listCache.size > LIST_CACHE_MAX) {
            listCache.entries.sortedBy { it.value.at }.take(listCache.size - LIST_CACHE_MAX)
                .forEach { listCache.remove(it.key) }
        }
    }

    private fun cacheFile(context: Context, address: String): java.io.File {
        val hash = java.security.MessageDigest.getInstance("SHA-1").digest(address.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return java.io.File(java.io.File(context.cacheDir, "tmdb"), hash)
    }

    private const val CACHE_MS = 12 * 60 * 60 * 1000L
    /** An answer this old is never read again (the TTL is half a day): its file only takes space. */
    private const val CACHE_KEEP_MS = 3 * 24 * 60 * 60 * 1000L
    /** How rarely the folder is listed: the cleanup must not turn every opening into a walk over the cache. */
    private const val CACHE_CLEAN_MS = 6 * 60 * 60 * 1000L
    private val lastClean = java.util.concurrent.atomic.AtomicLong(0)

    private fun cleanCacheIfDue(context: Context) {
        val now = System.currentTimeMillis()
        val was = lastClean.get()
        if (now - was < CACHE_CLEAN_MS || !lastClean.compareAndSet(was, now)) return
        runCatching {
            val dir = java.io.File(context.cacheDir, "tmdb")
            val files = dir.listFiles()?.map { it.name to it.lastModified() } ?: return@runCatching
            staleCacheFiles(files, now, CACHE_KEEP_MS).forEach { java.io.File(dir, it).delete() }
        }
    }
}

/** TMDB sends `null` for missing fields: `optString` would turn it into the text "null" (a "null" poster path, "null • null"). */
internal fun JSONObject.str(name: String): String = if (isNull(name)) "" else optString(name)

/**
 * The TMDB statuses the owner can act on: a refused key means this build is wrong, an exhausted quota means the
 * catalogue comes back by itself after a wait. Null for the rest, they keep their old handling.
 */
internal fun tmdbStatusMessage(code: Int): String? = when (code) {
    401 -> "Ключ TMDB не принят сервером. Эта сборка не сможет загрузить каталог: нужна сборка с правильным ключом."
    429 -> "TMDB временно ограничил число запросов: исчерпана квота. Подождите немного, каталог загрузится позже."
    else -> null
}

/**
 * Files of the answer folder whose answer is too old to be read again. The file time is the time of the answer; the
 * clock is passed in, so the rule is checked on the desk instead of waiting days for a real cache to expire.
 */
internal fun staleCacheFiles(entries: List<Pair<String, Long>>, now: Long, keepMs: Long): List<String> =
    entries.filter { now - it.second > keepMs }.map { it.first }

/** The American mark of a film or a series as the Russian age mark; empty when there is none or it is unknown. */
fun ageFromUs(mark: String): String = when (mark.trim().uppercase()) {
    "G", "TV-G", "TV-Y" -> "0+"
    "PG", "TV-PG", "TV-Y7", "TV-Y7-FV" -> "6+"
    "PG-13" -> "12+"
    "TV-14" -> "16+"
    "R", "NC-17", "TV-MA" -> "18+"
    else -> ""
}
