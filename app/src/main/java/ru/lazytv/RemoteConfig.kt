package ru.lazytv

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What a source answered, and the address that answered it: links inside the answer are built from [base]. */
data class Fetched<T>(val value: T, val base: String)

/**
 * Addresses of the video sites and trackers, kept in a small JSON file on the network.
 *
 * Sites change domains and throw up mirrors; with the addresses compiled in, every such move needs a new build and a
 * manual install on the TV box. Here the file is downloaded once, kept in preferences and used before the built-in
 * addresses, so fixing a move is editing one line of JSON.
 *
 * The file (any HTTPS address that returns it, a gist included; schema and an example in `docs/remote-config.md`):
 * `{"addresses": {"anilibria": {"base": "https://anilibria.top", "alt": ["https://mirror.example"]}}}`
 * Entries are optional: an id that is not named keeps its built-in address. A manually set address in the settings
 * always wins, and the built-in one is tried when both the file and the settings are silent.
 */
object RemoteConfig {
    private const val PREFS = "remote"
    private const val JSON = "json"
    private const val AT = "at"

    /** The address that worked when the source was added, then the spare ones: tried in this order. */
    private val builtIn = linkedMapOf(
        "anilibria" to listOf("https://anilibria.top"),
        "seasonvar" to listOf("https://seasonvar.ru"),
        "hdrezka" to listOf("https://hdrezka-fly.net", "https://hdrezkavktest.org", "https://rezka.ag", "https://hdrezka-home.tv"),
        "kinovibe" to listOf("https://kinovibe.cc"),
        "kinogo" to listOf("https://kinogo.org"),
        // the player embedded in kinogo pages: it answers the signed HLS link
        "cinemar" to listOf("https://cinemar.cc"),
        "rutube" to listOf("https://rutube.ru"),
        "rutor" to listOf("rutor.info", "rutor.is"),
        "octopus" to listOf("https://045.ultradox.click", "https://ultadox.space"),
        "torrentkino" to listOf("https://torrentkino.org"),
        "nnm" to listOf("https://nnmclub.to/forum/"),
        "bitsearch" to listOf("https://bitsearch.to"),
        "snowfl" to listOf("https://snowfl.com"),
        "yts" to listOf("https://yts.am", "https://movies-api.accel.li"),
        "tpb" to listOf("https://apibay.org"),
        "nyaa" to listOf("https://nyaa.si"),
        "jacred" to listOf("https://jr.maxvol.pro", "https://jacred.freebie.tom.ru", "https://jac.stull.xyz"),
    )

    @Volatile
    private var app: Context? = null

    /** Called once from [LazyApp]: the addresses are asked for from screens that have no context of their own. */
    fun init(context: Context) {
        app = context.applicationContext
        loadHealth()
    }

    /**
     * The marks of silent addresses are kept for a short time between starts: the first card after a restart does not pay
     * for a mirror that was found dead a minute ago. Lines: a|address|time|count, s|id|time|count.
     */
    private fun saveHealth() {
        val keep = System.currentTimeMillis() - pauses.last() * 60_000L
        val lines = ArrayList<String>()
        failedAt.forEach { (address, time) -> if (time > keep) lines += "a|$address|$time|${failures[address] ?: 1}" }
        downAt.forEach { (id, time) -> if (time > keep) lines += "s|$id|$time|${failures["source:$id"] ?: 1}" }
        app?.getSharedPreferences("mirrors", 0)?.edit()?.putString("health", lines.joinToString("\n"))?.apply()
    }

    private fun loadHealth() {
        val text = app?.getSharedPreferences("mirrors", 0)?.getString("health", null) ?: return
        for (line in text.split('\n')) {
            val p = line.split('|')
            if (p.size != 4) continue
            val time = p[2].toLongOrNull() ?: continue
            val count = p[3].toIntOrNull() ?: continue
            if (p[0] == "a") { failedAt[p[1]] = time; failures[p[1]] = count }
            else if (p[0] == "s") { downAt[p[1]] = time; failures["source:" + p[1]] = count }
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, 0)

    private fun prefs() = app?.let { prefs(it) }

    /** "site.example" -> "https://site.example"; an address that already carries a scheme is left alone. */
    private fun withScheme(address: String): String {
        val text = address.trim().trimEnd('/')
        if (text.isEmpty()) return text
        return if (text.contains("://")) text else "https://$text"
    }

    private fun document(): JSONObject? = prefs()?.getString(JSON, null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** Addresses of [id] from the downloaded file: the main one first, then the spares; null when it is not named there. */
    private fun fromRemote(id: String): List<String>? {
        val entry = document()?.optJSONObject("addresses")?.optJSONObject(id) ?: return null
        val alt = entry.optJSONArray("alt")?.let { array ->
            (0 until array.length()).map { array.optString(it).trim() }.filter { it.isNotEmpty() }
        }.orEmpty()
        val list = (listOf(entry.optString("base").trim()) + alt).filter { it.isNotEmpty() }.map(::withScheme)
        return list.ifEmpty { null }
    }

    /** The address the user typed for [id] in the settings; empty when there is none. */
    private fun manual(id: String): String = app?.let { Settings.string(it, Settings.baseKey(id), "").trim() }.orEmpty()

    /** Every address of [id], in the order they are tried: the setting, then the file, then the built-in list. */
    fun bases(id: String): List<String> {
        val manual = manual(id)
        if (manual.isNotEmpty()) return listOf(withScheme(manual))
        fromRemote(id)?.let { return it }
        return builtIn[id].orEmpty().map(::withScheme).filter { it.isNotEmpty() }
    }

    fun base(id: String): String = bases(id).firstOrNull().orEmpty()

    /** An address of a site: [id]'s base plus [path], with or without the leading slash. */
    fun url(id: String, path: String): String = base(id).trimEnd('/') + "/" + path.trimStart('/')

    /**
     * When each address last failed and how many times in a row (memory only): a dead mirror is skipped instead of costing its
     * timeout again, for longer after each new failure (1 minute, 5, 30 minutes, then 6 hours); one answer clears the count.
     */
    private val failedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val failures = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val pauses = longArrayOf(1, 5, 30, 360)
    private fun pauseMs(count: Int) = pauses[(count - 1).coerceIn(0, pauses.size - 1)] * 60_000L

    /** No network at all (cable out, wifi down): then a failure says nothing about the site and nothing is marked. */
    private fun online(): Boolean {
        val manager = app?.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return true
        val caps = manager.getNetworkCapabilities(manager.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Runs [block] with the address of [id] and moves to the next one when it throws (a dead domain, a refused
     * connection, an empty body that is not valid JSON). The first answer that came through is returned with its
     * address, so links inside it point to the host that actually answered.
     */
    fun <T> attempt(id: String, block: (String) -> T): Fetched<T> {
        var last: Throwable? = null
        // an address that failed a moment ago is not asked again while others are left; if all failed lately, all are tried;
        // the one that answered last time goes first (it is remembered between starts)
        val now = System.currentTimeMillis()
        val good = app?.getSharedPreferences("mirrors", 0)?.getString(id, null)
        val all = bases(id).sortedBy { if (it == good) 0 else 1 }
        val fresh = all.filter { now - (failedAt[it] ?: 0L) > pauseMs(failures[it] ?: 1) }
        var unreachable = 0
        for (address in fresh.ifEmpty { all }) {
            try {
                val result = Fetched(block(address), address)
                val hadMarks = listOf(failedAt.remove(address), downAt.remove(id)).any { it != null }
                failures.remove(address)
                failures.remove("source:$id")
                if (hadMarks) saveHealth()
                if (address != good) app?.getSharedPreferences("mirrors", 0)?.edit()?.putString(id, address)?.apply()
                return result
            } catch (t: Throwable) {
                // only a site that does not answer is marked: a page that is missing or does not parse says nothing about the mirror
                if (t is java.io.IOException && t !is java.io.FileNotFoundException && online()) {
                    failedAt[address] = System.currentTimeMillis()
                    failures[address] = (failures[address] ?: 0) + 1
                    unreachable++
                }
                android.util.Log.i("LazyTV", "address $address failed: $t")
                last = t
            }
        }
        // every address was tried and none answered: the site is left alone for a while instead of being asked on every search
        if (unreachable > 0 && unreachable == fresh.ifEmpty { all }.size) {
            downAt[id] = System.currentTimeMillis()
            failures["source:$id"] = (failures["source:$id"] ?: 0) + 1
        }
        if (unreachable > 0) saveHealth()
        throw last ?: IllegalStateException("Нет адреса для источника «$id»")
    }

    private val downAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Forgets what is known about the silence of [id] (its addresses and the site mark): the next request asks again. */
    fun forget(id: String) {
        bases(id).forEach { failedAt.remove(it); failures.remove(it) }
        downAt.remove(id)
        failures.remove("source:" + id)
        saveHealth()
    }

    /** True when no address of [id] answered lately: searches skip such a site and try it again after a growing pause. */
    fun isDown(id: String): Boolean =
        System.currentTimeMillis() - (downAt[id] ?: 0L) < pauseMs(failures["source:$id"] ?: 1)

    fun configured(context: Context): String = Settings.string(context, Settings.REMOTE_URL, "").trim()

    /**
     * The config address has to be HTTPS: it names the sites the app reads, so anyone on the way over plain HTTP could
     * rewrite the file. Returns the line to show to the user, or null when the address is accepted.
     */
    fun configProblem(address: String): String? {
        val text = address.trim()
        if (text.isEmpty()) return "Адрес конфига не задан: работают встроенные адреса"
        if (!text.startsWith("https://", ignoreCase = true)) {
            return "Адрес конфига должен начинаться с https://: открытый адрес можно подменить в пути"
        }
        return null
    }

    /**
     * Downloads the file and keeps it for the next start; the previous file stays in place when the download fails.
     * Returns the line to show to the user.
     */
    fun refresh(context: Context): String {
        val address = configured(context)
        configProblem(address)?.let { return it }
        val text = Sources.get(address)
        val doc = JSONObject(text)
        val addresses = doc.optJSONObject("addresses") ?: JSONObject()
        val known = addresses.keys().asSequence().filter { addresses.optJSONObject(it) != null }.toList()
        if (known.isEmpty()) return "В конфиге нет ни одного адреса"
        prefs(context).edit().putString(JSON, text).putLong(AT, System.currentTimeMillis()).apply()
        return "Адреса обновлены: ${known.size} (${known.joinToString(", ")})"
    }

    /** On start: quietly renew a file older than a day; a failure keeps the previous one and is not shown. */
    fun refreshIfStale(context: Context) {
        if (configured(context).isEmpty()) return
        val at = prefs(context).getLong(AT, 0L)
        if (System.currentTimeMillis() - at < 24 * 60 * 60 * 1000L) return
        runCatching { refresh(context) }
    }

    fun loadedAt(context: Context): Long = prefs(context).getLong(AT, 0L)

    /** How many ids the downloaded file names. */
    fun remoteCount(): Int = document()?.optJSONObject("addresses")?.length() ?: 0

    /** What the settings screen says about the current addresses. */
    fun status(context: Context): String {
        val count = remoteCount()
        val at = loadedAt(context)
        if (count == 0) return "Встроенные адреса"
        return "Из конфига: $count, обновлён " + SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(at))
    }

    /** Drops the addresses typed by hand: the file and the built-in list take over again. */
    fun resetManual(context: Context) {
        builtIn.keys.forEach { Settings.remove(context, Settings.baseKey(it)) }
    }
}
