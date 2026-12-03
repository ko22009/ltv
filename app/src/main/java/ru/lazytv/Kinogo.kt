package ru.lazytv

import org.json.JSONArray
import org.json.JSONObject

/**
 * KINOGO: a DLE search, then the player of cinemar.cc embedded in the page (an `iframe data-src`, not `src`, so the
 * site does not load it before the user opens the film).
 *
 * The player answers an obfuscated playlist token ("PJS"): a JSON array of voice-overs for a film, or of seasons,
 * each holding episodes, each holding voice-overs. The voice-over's `data` blob is not decoded here: it is posted
 * back to the player api, which answers a signed HLS link. The signature lives for a limited time, so a link of an
 * episode is asked for when the episode is opened, not when the list is built.
 */
object Kinogo : VideoSource {
    override val id = "kinogo"
    override val name = "KINOGO"

    private const val FILM = "Фильм"
    private const val UA = "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 Chrome/120 Safari/537.36"
    private val seasonMark = Regex("сезон", RegexOption.IGNORE_CASE)

    /** A series page is named "... (1-5 сезон)", a film "... (1999)": each card gets only its own kind. */
    override fun search(title: String, original: String, year: String, tv: Boolean): List<Variant> =
        search(title, original, year).filter { isSeries(it) == tv }

    private fun isSeries(variant: Variant) = seasonMark.containsMatchIn(variant.note)

    override fun search(title: String, original: String, year: String): List<Variant> {
        val pages = LinkedHashMap<String, Variant>()
        val answers = Sources.parallel(listOf(title, original).filter { it.isNotBlank() }) { query ->
            RemoteConfig.attempt(id) { base ->
                get("$base/?do=search&subaction=search&titleonly=3&story=${Sources.encode(query)}")
            }
        }
        for ((_, answer) in answers) {
            if (answer == null) continue
            val rows = parseSearch(answer.value)
            if (rows.isEmpty()) Sources.noteEmpty(id, answer.value)
            for (variant in rows) pages.putIfAbsent(variant.ref, variant)
        }
        return Sources.relevant(pages.values.toList(), listOf(title, original), year)
    }

    /** Rows of the search page: `<a href="https://kinogo.org/31859-matrica.html" title="Матрица">Матрица (1999)</a>`. */
    private fun parseSearch(html: String): List<Variant> =
        Regex("<a[^>]+href=\"([^\"]+/\\d+-[^\"]+\\.html)\"[^>]*>([^<]{1,160})</a>")
            .findAll(html).mapNotNull { m ->
                val link = m.groupValues[1]
                val text = htmlText(m.groupValues[2]).trim()
                // news and "Смотреть онлайн" repeats carry no brackets: a page is a title with its year or seasons
                val bracket = Regex("\\(([^)]*)\\)").find(text)?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
                val hasYear = Regex("(19|20)\\d{2}").containsMatchIn(bracket)
                if (!hasYear && !seasonMark.containsMatchIn(bracket)) return@mapNotNull null
                val shown = text.substringBefore("(").trim().ifEmpty { text }
                // only the path is kept: it works on every mirror
                val path = "/" + link.substringAfter("://").substringAfter('/', "")
                Variant(name, id, shown, bracket, path)
            }.distinctBy { it.ref }.toList()

    override fun voices(variant: Variant): List<Pair<String, String>> {
        val found = runCatching { voiceTracks(player(variant)) }.getOrDefault(emptyList())
            .map { voiceName(it) }.filter { it.isNotEmpty() }.distinct()
        return if (found.size > 1) found.map { it to it } else emptyList()
    }

    override fun episodes(variant: Variant): List<Episode> {
        val tracks = player(variant)
        val first = tracks.optJSONObject(0) ?: return emptyList()
        val seasons = first.optJSONArray("folder")
        if (seasons == null) {
            // a film: one video, the voice-over of the card
            val track = pick(tracks.objects(), variant.voice) ?: return emptyList()
            val link = load(track) ?: return emptyList()
            return listOf(Episode(FILM, listOf("SD/HD" to link)))
        }
        val list = ArrayList<Episode>()
        for (season in seasons.objects()) {
            val seasonName = season.optString("title").trim()
            val episodes = season.optJSONArray("folder") ?: continue
            for (episode in episodes.objects()) {
                val voices = episode.optJSONArray("folder") ?: continue
                val track = pick(voices.objects(), variant.voice) ?: continue
                val caption = listOf(seasonName, episode.optString("title").trim()).filter { it.isNotEmpty() }
                    .joinToString(" • ").ifEmpty { "Серия" }
                // signed link: asked for when the episode is opened (see LazyLinks)
                list += Episode(caption, emptyList()) {
                    load(track)?.let { listOf("SD/HD" to it) }.orEmpty()
                }
            }
        }
        return list
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

    /** The chosen voice-over by its shown name; the first one when the name is empty or gone. */
    private fun pick(tracks: List<JSONObject>, voice: String): JSONObject? =
        tracks.firstOrNull { voice.isNotEmpty() && voiceName(it) == voice } ?: tracks.firstOrNull()

    /** A track title carries a flag image: only the text is shown and chosen. */
    private fun voiceName(track: JSONObject): String = htmlText(track.optString("title")).trim()

    /** Voice-overs of a film are the top of the playlist; of a series they lie inside the first episode. */
    private fun voiceTracks(tracks: JSONArray): List<JSONObject> {
        val first = tracks.optJSONObject(0) ?: return emptyList()
        val season = first.optJSONArray("folder") ?: return tracks.objects()
        val episode = season.optJSONObject(0)?.optJSONArray("folder") ?: return emptyList()
        return episode.objects()
    }

    /** The playlist token of the page's player, decoded. */
    private fun player(variant: Variant): JSONArray {
        val page = RemoteConfig.attempt(id) { base -> get(base + variant.ref) to base }
        val html = page.value.first
        val src = Regex("<iframe[^>]*?(?:data-src|src)=\"([^\"]+)\"").find(html)?.groupValues?.get(1)
            ?: error("На странице нет плеера")
        val embed = if (src.startsWith("//")) "https:$src" else src
        val body = get(embed, referer = page.value.second)
        val token = Regex("\"file\"\\s*:\\s*\"(#2[^\"]+)\"").find(body)?.groupValues?.get(1)
            ?: error("Плеер не отдал плейлист")
        return JSONArray(decodePjs(token))
    }

    /** POST of the voice-over's blob: the player answers the signed HLS link of the video. */
    private fun load(track: JSONObject): String? = runCatching {
        val blob = track.optString("data")
        if (blob.isEmpty()) return null
        val body = JSONObject.quote(blob)
        val answer = RemoteConfig.attempt("cinemar") { base -> post("$base/api/playlist/load", body, base) }.value
        JSONObject(answer).optString("file").ifEmpty { null }
    }.getOrNull()

    private fun get(address: String, referer: String = ""): String {
        val c = Connectivity.open(address)
        c.connectTimeout = 15000
        c.readTimeout = 25000
        c.setRequestProperty("User-Agent", UA)
        if (referer.isNotEmpty()) c.setRequestProperty("Referer", referer)
        return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun post(address: String, body: String, origin: String): String {
        val c = Connectivity.open(address)
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 15000
        c.readTimeout = 25000
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Origin", origin)
        c.setRequestProperty("Referer", "$origin/")
        c.setRequestProperty("User-Agent", UA)
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /**
     * Decodes the player's playlist token (player.js load/loadFromString/slice/readString, `_ml` = 32).
     *
     * `#2` then two digits: the code of the separator character; every part carries the count of characters that
     * were moved from its head to its tail as its last digit. JS `substr(start, LENGTH)` is a length, not an end
     * index: reading it as a slice cuts the tail and the base64 then decodes into garbage.
     */
    fun decodePjs(token: String): String {
        require(token.startsWith("#2") && token.length > 4) { "не токен плеера" }
        val separator = token.substring(2, 4)
        require(separator.all { it.isDigit() }) { "не токен плеера" }
        val parts = token.substring(4).split(separator.toInt().toChar())
        val text = StringBuilder()
        for (part in parts) {
            var p = part
            val shift = if (p.isNotEmpty() && p.last().isDigit()) p.last() - '0' else 0
            if (p.length > 32) {
                val start = 2 * shift
                val end = p.length - shift - 1
                if (shift > 0 && start in 0..end) p = p.substring(start, end) + p.substring(0, shift)
            }
            text.append(p)
        }
        var base = text.toString()
        while (base.length % 4 != 0) base += "="
        return String(base64(base), Charsets.UTF_8)
    }

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /** Base64 without the platform decoder: the token is decoded in unit tests too, off the device. */
    private fun base64(text: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(text.length * 3 / 4)
        var buffer = 0
        var bits = 0
        for (ch in text) {
            if (ch == '=') break
            val value = ALPHABET.indexOf(ch)
            if (value < 0) continue
            buffer = (buffer shl 6) or value
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }
}