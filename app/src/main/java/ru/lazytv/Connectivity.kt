package ru.lazytv

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.util.WeakHashMap

/**
 * Whether the device has any network with internet. A connection that only lets some sites through (white lists) still counts
 * as online here; such a case is caught separately from the results of the app's own requests (`report`, `reachable`) and
 * shown as a strip over the screen.
 * Listeners are called on the main thread.
 */
object Connectivity {
    @Volatile var online = true
        private set
    private val main = Handler(Looper.getMainLooper())
    private val networks = HashSet<Network>()
    private val listeners = mutableListOf<(Boolean) -> Unit>()
    private lateinit var app: Application
    /** The last wake-up check; a screen on and off again must not throw away the decided ways to the sites. */
    @Volatile private var lastRefresh = 0L

    fun init(app: Application) {
        this.app = app
        val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        online = manager.allNetworks.any { hasInternet(manager, it) }
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        runCatching {
            manager.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = change { networks.add(network) }
                override fun onLost(network: Network) = change { networks.remove(network) }
            })
        }
    }

    private fun hasInternet(manager: ConnectivityManager, network: Network) =
        manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    /**
     * Back from sleep: the box may have lost and regained its network while nothing of the app ran, and the way to the
     * sites decided before the sleep (direct, the bypass, the proxy) may be dead now. The state is read again and the
     * next request decides the way anew; nothing is pinged here, the network of a woken box is not up at once.
     * A screen that just went on and off again is not a wake-up: the check runs at most once in two minutes, so a phone
     * does not lose the decided ways every time it is unlocked.
     */
    fun refresh() {
        val now = System.currentTimeMillis()
        if (now - lastRefresh < REFRESH_MIN_MS) return
        lastRefresh = now
        val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val current = manager.allNetworks.filter { hasInternet(manager, it) }
        main.post {
            networks.clear()
            networks.addAll(current)
            // only the return of the network is taken: a box that has just woken often has no network for the first
            // seconds, and a false here would put the offline plate over a screen that is fine
            publish(current.isNotEmpty(), allowOffline = false)
            // the first request of the woken app must look at the network, not wait out the 15 s limit of the old screen
            lastCheck = 0L
        }
        runCatching { Bypass.clearCache() }
    }

    /** Applies the new state on the main thread; a wake-up is not allowed to announce the loss of the network at once. */
    private fun publish(now: Boolean, allowOffline: Boolean = true) {
        if (now == online) return
        if (!now && !allowOffline) return
        online = now
        // a new network starts with a clean slate: the old failures say nothing about it
        if (now) { failStreak = 0; if (!reachable) { reachable = true; reachListeners.toList().forEach { it(true) } } }
        listeners.toList().forEach { it(now) }
    }

    private fun change(edit: () -> Unit) {
        main.post {
            edit()
            publish(networks.isNotEmpty())
        }
    }

    /**
     * False while the catalogue server does not answer although the system says "online" (a white list, a blocked site).
     * Asked by a real request: any HTTP answer, even an error one, means the site is reachable.
     */
    @Volatile var reachable = true
        private set
    private val reachListeners = mutableListOf<(Boolean) -> Unit>()
    private var failStreak = 0

    /**
     * The result of a real request of the app (no probes of its own): [ok] after an answer, false after a timeout, a refused
     * connection or an unknown address. Three failures in a row mean the server is shut off; one answer clears it.
     */
    fun report(ok: Boolean) {
        main.post {
            failStreak = if (ok) 0 else failStreak + 1
            val now = failStreak < FAILS_TO_WARN
            if (now != reachable) {
                reachable = now
                reachListeners.toList().forEach { it(now) }
                if (!now) { abortAll(); probeUntilAnswer() }
            }
        }
    }

    private val live: MutableSet<java.net.HttpURLConnection> =
        java.util.Collections.newSetFromMap(java.util.Collections.synchronizedMap(WeakHashMap()))

    /** A request to the internet; it is remembered so that [abortAll] can cut it. Not for the local TorrServe. */
    fun open(address: String): java.net.HttpURLConnection =
        (java.net.URL(address).openConnection() as java.net.HttpURLConnection).also { live.add(it) }

    /** The plate went up: requests that hang on a silent network must not go on waiting, they fail at once. */
    private fun abortAll() {
        val all = synchronized(live) { live.toList() }
        Thread { all.forEach { runCatching { it.disconnect() } } }.start()
    }

    private var probing = false
    @Volatile private var lastCheck = 0L

    /** Until when the catalogue server must not be asked at all: it said its quota is spent (429). */
    @Volatile private var quotaUntil = 0L

    /**
     * TMDB answered 429: the quota is spent, and every request before it refills only delays the answer. The checks of
     * their own go quiet for a while, so a screen opened during the wait does not knock either.
     */
    fun quotaSpent() {
        quotaUntil = System.currentTimeMillis() + QUOTA_PAUSE_MS
    }

    private fun quotaPaused() = System.currentTimeMillis() < quotaUntil

    /** One real request to the server, never from the cache: true after any HTTP answer, even an error one. */
    private fun ping(): Boolean = try {
        val c = java.net.URL("https://api.themoviedb.org/3/configuration?api_key=${BuildConfig.TMDB_KEY}")
            .openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        if (c.responseCode == 429) quotaSpent()
        c.disconnect()
        true
    } catch (e: Exception) {
        !Errors.isNetwork(e)
    }

    /**
     * A real request on every screen opening and every cache hit (answers kept on the device say nothing about the network).
     * At most one in 15 s. One silent answer is enough here: the plate goes up at once.
     */
    fun check() {
        val now = System.currentTimeMillis()
        if (now - lastCheck < 15000 || !online || quotaPaused()) return
        lastCheck = now
        Thread {
            val ok = ping()
            main.post {
                failStreak = if (ok) 0 else FAILS_TO_WARN
                val reach = ok
                if (reach != reachable) {
                    reachable = reach
                    reachListeners.toList().forEach { it(reach) }
                    if (!reach) { abortAll(); probeUntilAnswer() }
                }
            }
        }.start()
    }

    /** The plate blocks the app, so nothing else would ever ask again: knock on the server until any answer comes. */
    private fun probeUntilAnswer() {
        // the quota is spent: knocking now only pushes the answer further away
        if (probing || quotaPaused()) return
        probing = true
        Thread {
            while (!reachable) {
                try {
                    Thread.sleep(8000)
                    if (quotaPaused()) continue
                    if (ping()) report(true)
                } catch (e: Exception) { /* still silent */ }
            }
            probing = false
        }.start()
    }

    private const val FAILS_TO_WARN = 3
    private const val REFRESH_MIN_MS = 2 * 60 * 1000L
    /** TMDB refills its quota by the second: a minute of silence is enough to stop making it worse. */
    private const val QUOTA_PAUSE_MS = 60 * 1000L

    fun listenReach(listener: (Boolean) -> Unit) { reachListeners.add(listener) }

    fun listen(listener: (Boolean) -> Unit) { listeners.add(listener) }
    fun unlisten(listener: (Boolean) -> Unit) { listeners.remove(listener) }
}

/**
 * Phone screens other than the player: while there is no network a plate covers the screen (nothing works without it anyway,
 * and touching a half-loaded screen only confuses); when the network is back the screen is built again, so it loads by itself.
 * The player is not covered: it goes on from the same place (see PlayerActivity).
 */
object OfflineCover {
    private val covers = WeakHashMap<Activity, FrameLayout>()
    private var top: Activity? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        Connectivity.listenReach { ok ->
            if (!ok) dismissed = false
            covers.forEach { (_, cover) -> show(cover) }
            if (ok) top?.takeIf { !it.isFinishing && covers.containsKey(it) }?.recreate()
        }
        Connectivity.listen { online ->
            covers.forEach { (_, cover) -> show(cover) }
            // the screen in front is built again: whatever failed to load while the network was gone loads now
            if (online) top?.takeIf { !it.isFinishing && covers.containsKey(it) }?.recreate()
        }
    }

    fun resumed(activity: Activity) {
        top = activity
        if (activity is PlayerActivity) return
        Connectivity.check()
        val cover = covers.getOrPut(activity) { build(activity) }
        show(cover)
    }

    /** The user closed the plate of a silent server: the cached lists and cards (RUTUBE, torrents) can still be used. Reset by the next loss. */
    @Volatile private var dismissed = false

    /** Told when the owner closes the plate: a page that kept its error quiet under it speaks up now. */
    private val closeListeners = mutableListOf<() -> Unit>()

    fun listenClose(listener: () -> Unit) { closeListeners.add(listener) }
    fun unlistenClose(listener: () -> Unit) { closeListeners.remove(listener) }

    /**
     * No network at all covers every screen for good; a silent catalogue server covers it until the user closes the plate.
     * Read by the pages too: under the plate they keep their own errors to themselves, otherwise one failure reads as two.
     */
    val blocking: Boolean get() = !Connectivity.online || (!Connectivity.reachable && !dismissed)

    private val badges = WeakHashMap<Activity, TextView>()
    private val tips = WeakHashMap<Activity, TextView>()

    /** After the plate is closed a small mark stays in the top right corner while the access is not back. */
    private fun updateBadges() {
        val on = Connectivity.online && !Connectivity.reachable && dismissed
        badges.forEach { (activity, badge) ->
            badge.visibility = if (on) android.view.View.VISIBLE else android.view.View.GONE
            if (!on) tips[activity]?.visibility = android.view.View.GONE
        }
    }

    /** A dark half-transparent circle with a white "!", a bit below the status bar; a tap shows a tip that goes away by itself. */
    private fun buildBadge(activity: Activity) {
        val density = activity.resources.displayMetrics.density
        val size = (36 * density).toInt()
        val decor = activity.window.decorView as ViewGroup
        val tip = TextView(activity).apply {
            text = "Каталог по-прежнему не отвечает"
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding((12 * density).toInt(), (8 * density).toInt(), (12 * density).toInt(), (8 * density).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xE6000000.toInt()); cornerRadius = 8 * density
            }
            visibility = android.view.View.GONE
        }
        val hideTip = Runnable { tip.visibility = android.view.View.GONE }
        val badge = TextView(activity).apply {
            text = "!"
            setTextColor(Color.WHITE)
            textSize = 20f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0x99000000.toInt())
            }
            visibility = android.view.View.GONE
            setOnClickListener {
                tip.visibility = android.view.View.VISIBLE
                tip.removeCallbacks(hideTip)
                tip.postDelayed(hideTip, 3000)
            }
        }
        decor.addView(badge, FrameLayout.LayoutParams(size, size, Gravity.CENTER_VERTICAL or Gravity.END).apply {
            marginEnd = (12 * density).toInt()
        })
        // the tip stands next to the mark, to its left
        decor.addView(tip, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END).apply {
            marginEnd = (12 * density).toInt() + size + (8 * density).toInt()
        })
        badges[activity] = badge
        tips[activity] = tip
    }

    private fun show(cover: FrameLayout) {
        updateBadges()
        // one source for the words: a silent catalogue server is not a lost internet, and telling the owner to switch the
        // internet on then is a lie he cannot act on
        val online = Connectivity.online
        cover.findViewWithTag<TextView?>("head")?.text =
            if (online) "Каталог не отвечает" else "Доступ к интернету потерян"
        cover.findViewWithTag<TextView?>("body")?.text =
            if (online) "Сервер каталога не отвечает.\nПриложение продолжит работу, как только связь с ним появится."
            else "Включите интернет.\nПриложение продолжит работу, как только связь появится."
        // the same technical data the log gets from Errors.details, as a detail under the main words: the cause and what
        // the bypass does for the catalogue; a broken diagnostic line must never take the plate down
        val reason = if (online) "нет ответа сервера" else "нет сети"
        val status = runCatching { Bypass.status(Bypass.TMDB_API) }.getOrDefault("")
        cover.findViewWithTag<TextView?>("detail")?.text = Errors.detailLine(reason, status)
        // the close button only where there is some network: without any, nothing works under the plate
        val close = cover.findViewWithTag<android.view.View>("close")
        close?.visibility = if (online) android.view.View.VISIBLE else android.view.View.GONE
        cover.visibility = if (blocking) android.view.View.VISIBLE else android.view.View.GONE
        // on a TV the cursor must not wander under the plate: the plate holds the focus, and the button takes it when it
        // is there (the plate itself takes the keys before its child, so a focus on the plate would make the button mute)
        if (blocking) {
            val held = close != null && close.visibility == android.view.View.VISIBLE && close.requestFocus()
            if (!held) cover.requestFocus()
        }
    }

    fun paused(activity: Activity) {
        if (top === activity) top = null
    }

    private fun build(activity: Activity): FrameLayout {
        val density = activity.resources.displayMetrics.density
        val close = android.widget.Button(activity).apply {
            tag = "close"
            text = "Закрыть"
            setOnClickListener {
                dismissed = true
                covers.forEach { (_, c) -> show(c) }
                closeListeners.toList().forEach { it() }
            }
        }
        val cover = FrameLayout(activity).apply {
            setBackgroundColor(PAGE_COVER)
            // takes every touch: the screen under the plate is not used
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            // the close button takes the focus first, the plate itself only when there is nothing else
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            visibility = android.view.View.GONE
            // the remote keys are taken too, only Back goes through (the app can still be left) and the keys of the
            // button, otherwise the plate takes the key before its child and "Закрыть" cannot be pressed at all
            setOnKeyListener { _, keyCode, _ ->
                val pressesClose = close.visibility == android.view.View.VISIBLE &&
                    (keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
                        keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
                        keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER ||
                        keyCode == android.view.KeyEvent.KEYCODE_BUTTON_A)
                keyCode != android.view.KeyEvent.KEYCODE_BACK && !pressesClose
            }
        }
        val tv = DeviceType.isTv(activity)
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((32 * density).toInt(), 0, (32 * density).toInt(), 0)
        }
        column.addView(TextView(activity).apply {
            tag = "head"
            text = "Доступ к интернету потерян"
            setTextColor(Color.WHITE)
            textSize = if (tv) 30f else 20f
            gravity = Gravity.CENTER
        })
        column.addView(TextView(activity).apply {
            tag = "body"
            text = "Включите интернет.\nПриложение продолжит работу, как только связь появится."
            setTextColor(TEXT_MUTED)
            textSize = if (tv) 22f else 15f
            gravity = Gravity.CENTER
            setPadding(0, (8 * density).toInt(), 0, (8 * density).toInt())
        })
        column.addView(TextView(activity).apply {
            tag = "detail"
            // the technical line is a detail, not a second message: smaller and dimmer than the body
            setTextColor(TEXT_DIM)
            textSize = if (tv) 16f else 13f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (20 * density).toInt())
        })
        column.addView(ProgressBar(activity).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE) })
        column.addView(close, LinearLayout.LayoutParams(-2, -2).apply { topMargin = (24 * density).toInt() })
        cover.addView(column, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        (activity.window.decorView as ViewGroup).addView(cover, ViewGroup.LayoutParams(-1, -1))
        buildBadge(activity)
        return cover
    }
}
