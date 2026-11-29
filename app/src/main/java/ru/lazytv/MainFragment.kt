package ru.lazytv

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.FocusFinder
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val FAVORITES = "ЗАКЛАДКИ"
private const val SETTINGS = "НАСТРОЙКИ"
const val SUPPORT_URL = "https://tv.sdkcache.ru/donate"
/** Colour of the inactive left-menu icons; the logo under the menu uses the same one. */
private val NAV_INACTIVE_COLOR: Int get() = TEXT_MUTED

/** One section of the settings, shown as its own card on the settings page. */
data class SettingsSection(val title: String, val description: String, val icon: String? = null)

val SETTINGS_SECTIONS = listOf(
    SettingsSection("Поддержать проект", "Помогите развитию LazyTV"),
    SettingsSection("Источники видео", "Сайты и торренты, кэш источников"),
    SettingsSection("Адреса сайтов", "Конфиг с адресами, свои адреса сайтов"),
    SettingsSection("Воспроизведение", "Плеер, качество, озвучка, позиция"),
    SettingsSection("Торренты и адреса", "TorrServe, JacRed, Jackett, минимум сидов"),
    SettingsSection("Каталог", "Язык описаний, рекомендации на ТВ"),
    SettingsSection("Данные", "Копия в файл, кэш, история, сброс"),
    SettingsSection("Синхронизация", "Google Диск: закладки, история, поиск, настройки"),
    SettingsSection("Помощь", "Частые вопросы: сайты, видео, торренты, время"),
    SettingsSection("О приложении", "Версия и условия использования"),
)

/** Opens the settings screen from the tile on the settings page. */
object OpenSettings

class MainFragment : Fragment() {
    // a constant id: after the activity is built again (TV wake-up, a change of the screen mode) the pages restored by
    // the fragment manager look their container up by this id; a fresh random one left them without a view
    private val CONTENT_CONTAINER_ID = R.id.page_container

    private var shown = ""
    private var watchedMarks = ""

    private var currentPage = ""
    /** The page the menu must open after an update; empty when the menu starts as usual (docs/workflow.md). */
    private var pageToRestore = ""
    private var searchPage: SearchPageFragment? = null

    private lateinit var rootLayout: RootLayout
    private lateinit var contentContainer: FrameLayout
    private lateinit var railContainer: LinearLayout
    private val navItems = mutableListOf<NavItemView>()

    private val uiHandler = Handler(Looper.getMainLooper())
    private val switchPageDebounce = Runnable {
        val focusedItem = navItems.firstOrNull { it.isFocused }
        if (focusedItem != null && focusedItem.name != currentPage) {
            openPage(focusedItem.name, requestContentFocus = false)
        }
    }

    fun voiceResult(requestCode: Int, resultCode: Int, data: Intent?) {
        searchPage?.voiceResult(requestCode, resultCode, data)
    }

    fun permissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        searchPage?.permissionsResult(requestCode, permissions, grantResults)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (arguments?.getBoolean(RESTORE, false) == true) {
            pageToRestore = LastScreen.page(requireContext())
        }
        // after the activity is built again the restored pages are shown, so the menu must name the same page
        currentPage = savedInstanceState?.getString(PAGE).orEmpty()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val scale = resources.displayMetrics.widthPixels / 1280f
        val railWidth = (68 * scale).toInt()
        val cell = (44 * scale).toInt()
        val sidePadding = (railWidth - cell) / 2
        val topPadding = (27 * scale).toInt()
        val bottomPadding = (16 * scale).toInt()

        rootLayout = RootLayout(ctx)

        contentContainer = FrameLayout(ctx).apply {
            id = CONTENT_CONTAINER_ID
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        rootLayout.addView(contentContainer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val railPanel = FrameLayout(ctx).apply {
            setBackgroundColor(BACKDROP_PLATE)
        }

        val railScroll = object : ScrollView(ctx) {
            init {
                isVerticalScrollBarEnabled = false
                clipChildren = false
                clipToPadding = false
            }
        }

        railContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(sidePadding, topPadding, sidePadding, bottomPadding + (48 * scale).toInt())
        }
        railScroll.addView(railContainer, FrameLayout.LayoutParams(railWidth, ViewGroup.LayoutParams.WRAP_CONTENT))
        railPanel.addView(railScroll, FrameLayout.LayoutParams(railWidth, ViewGroup.LayoutParams.MATCH_PARENT))

        // the glow of the app icon: it rises from the lower edge of the menu, the brightest at the edge, fading upwards and to the sides
        val railGlow = BottomGlowView(ctx)
        railPanel.addView(railGlow, FrameLayout.LayoutParams(railWidth, (56 * scale).toInt(), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        // the same as on the app icon: white letters and the teal arc under them
        val railLogo = Logo.create(ctx, textSizeSp = 9f, color = Color.WHITE, arcColor = 0xFF00EBC3.toInt()).apply {
            isFocusable = false
            isClickable = false
        }
        railPanel.addView(railLogo, FrameLayout.LayoutParams(railWidth, (36 * scale).toInt(), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = (30 * scale).toInt()  // the logo stands above the glow, as on the icon
        })

        rootLayout.addView(railPanel, FrameLayout.LayoutParams(railWidth, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START or Gravity.TOP))

        return rootLayout
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        buildNavRail()

        // a page saved by an older version (the removed overview) is not in the menu: start from the home page
        val restored = currentPage
        val initialPage = pageToRestore.takeIf { saved -> navItems.any { it.name == saved } }
            ?: restored.takeIf { saved -> navItems.any { it.name == saved } }
            ?: homePage()
        pageToRestore = ""
        openPage(initialPage, requestContentFocus = true)

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (handleBack()) return
                isEnabled = false
                requireActivity().onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        })

        // the lists are warmed in the background: the pages and the rows open with the cards, not with skeletons
        val warmContext = requireContext().applicationContext
        Thread {
            runCatching {
                Tmdb.visibleCategories(warmContext).forEach { category ->
                    if (!CatalogFilter.supports(category.id)) return@forEach
                    val filter = CatalogFilter.load(warmContext, category.id)
                    // only the lists: posters are requested by the cards when they come on screen
                    Tmdb.load(warmContext, category, CatalogFilter.sort(warmContext, category.id).sort, 1, filter.query(category.tv))
                }
            }
        }.start()
    }

    private fun buildNavRail() {
        val ctx = requireContext()
        shown = menuSignature(ctx)
        watchedMarks = Watched.revision(ctx)
        navItems.clear()
        railContainer.removeAllViews()

        val scale = resources.displayMetrics.widthPixels / 1280f
        val cell = (44 * scale).toInt()
        val iconSize = (28 * scale).toInt()
        val gap = (8 * scale).toInt()

        val names = mutableListOf<String>()
        Tmdb.visibleCategories(ctx).forEach { names.add(it.title.uppercase()) }
        names.add(SEARCH_HEADER)
        names.add(FAVORITES)
        names.add(SETTINGS)

        names.forEachIndexed { index, name ->
            val item = NavItemView(ctx, name, cell, iconSize)
            navItems.add(item)
            val lp = LinearLayout.LayoutParams(cell, cell).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                if (index < names.lastIndex) bottomMargin = gap
            }
            railContainer.addView(item, lp)
        }
    }

    private fun rebuildNavRail() {
        val tx = childFragmentManager.beginTransaction()
        childFragmentManager.fragments.forEach { tx.remove(it) }
        tx.commitAllowingStateLoss()
        // done now: otherwise openPage still finds the removed page by its tag, takes it for shown and the screen stays empty
        childFragmentManager.executePendingTransactions()
        buildNavRail()
        val target = if (navItems.any { it.name == currentPage }) currentPage else homePage()
        openPage(target, requestContentFocus = false)
    }

    /** The first page of the menu: the first visible category, bookmarks when every category is hidden. */
    private fun homePage(): String =
        Tmdb.visibleCategories(requireContext()).firstOrNull()?.title?.uppercase() ?: FAVORITES

    private fun currentNavItem(): NavItemView? =
        navItems.firstOrNull { it.name == currentPage } ?: navItems.firstOrNull()

    private fun isDescendant(ancestor: View, descendant: View): Boolean {
        var p = descendant.parent
        while (p != null) {
            if (p === ancestor) return true
            p = p.parent
        }
        return false
    }

    private fun requestContentFocus() {
        if (!::contentContainer.isInitialized) return
        // a catalog page opens on its first card, not on the filter buttons above it. Asked before the check below:
        // on a cold start the system has already put the focus on the first button by then
        val catalog = childFragmentManager.findFragmentByTag(currentPage) as? CatalogPageFragment
        if (catalog != null && catalog.focusFirstCard()) return
        if ((childFragmentManager.findFragmentByTag(currentPage) as? FavoritesPageFragment)?.focusFirst() == true) return
        // the settings page opens on its first tile, not on the one that happens to stand beside the menu item
        if ((childFragmentManager.findFragmentByTag(currentPage) as? SettingsPageFragment)?.focusFirst() == true) return
        if (contentContainer.findFocus() != null) return
        if (currentPage == SEARCH_HEADER) {
            if (searchPage?.focusChosenCard() == true) return
            val mic = searchPage?.micView
            if (mic != null && mic.isShown) {
                mic.requestFocus()
                return
            }
        }
        val railItem = currentNavItem()
        val target = if (railItem != null) {
            FocusFinder.getInstance().findNextFocus(rootLayout, railItem, View.FOCUS_RIGHT)
        } else null
        if (target != null && isDescendant(contentContainer, target)) {
            target.requestFocus()
            return
        }
        contentContainer.requestFocus(View.FOCUS_RIGHT)
    }

    private fun openPage(name: String, requestContentFocus: Boolean = false) {
        if (!isAdded) return
        val currentFrag = childFragmentManager.findFragmentByTag(currentPage)
        if (name == currentPage && currentFrag != null && currentFrag.isVisible) {
            if (requestContentFocus) requestContentFocus()
            return
        }
        currentPage = name
        navItems.forEach { it.updateState() }

        if (pageToRestore.isEmpty()) {
            LastScreen.rememberPage(requireContext(), name)
        }

        val tx = childFragmentManager.beginTransaction()
        val target = childFragmentManager.findFragmentByTag(name)
        // every other page is hidden, not only the ones that report themselves visible: a page whose view is not
        // attached yet (fast switching, slow TV) used to stay shown under the new one, titles drawn over each other
        childFragmentManager.fragments.forEach { f ->
            if (f !== target && !f.isHidden) tx.hide(f)
        }
        if (target != null) {
            tx.show(target)
            if (target is SearchPageFragment) searchPage = target
        } else {
            val fragment = createPageFragment(name)
            tx.add(CONTENT_CONTAINER_ID, fragment, name)
        }
        tx.commitAllowingStateLoss()
        childFragmentManager.executePendingTransactions()

        if (requestContentFocus) {
            contentContainer.post {
                requestContentFocus()
            }
        }
    }

    /**
     * Back button handling:
     * 1. If focus is in page content -> moves focus to the left rail.
     * 2. If focus is already in rail and not on the home page -> switches to the home page and focuses it.
     * 3. If focus is in rail and on the home page -> returns false to let system exit app.
     */
    fun handleBack(): Boolean {
        if (!::contentContainer.isInitialized) return false
        val focused = rootLayout.findFocus()
        if (focused != null && isDescendant(contentContainer, focused)) {
            currentNavItem()?.requestFocus()
            return true
        }
        if (currentPage != homePage()) {
            openPage(homePage(), requestContentFocus = false)
            currentNavItem()?.requestFocus()
            return true
        }
        return false
    }

    inner class NavItemView(
        context: Context,
        val name: String,
        private val cell: Int,
        iconSize: Int
    ) : FrameLayout(context) {
        private val iconView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(MenuIcons.forName(name))
        }

        init {
            isFocusable = true
            isFocusableInTouchMode = true
            contentDescription = name
            val iconLp = LayoutParams(iconSize, iconSize, Gravity.CENTER)
            addView(iconView, iconLp)
            updateState()

            setOnFocusChangeListener { _, _ ->
                // all the plates are repainted at once: the selection follows the focus without waiting for the page to switch
                navItems.forEach { it.updateState() }
                if (isFocused) {
                    uiHandler.removeCallbacks(switchPageDebounce)
                    uiHandler.postDelayed(switchPageDebounce, 100L)
                }
            }
            setOnClickListener {
                uiHandler.removeCallbacks(switchPageDebounce)
                if (currentPage != name) {
                    openPage(name, requestContentFocus = true)
                } else {
                    requestContentFocus()
                }
            }
        }

        fun updateState() {
            // while the focus is in the rail, the item under it is the chosen one (the page follows a moment later):
            // two plates at once, the old page and the new focus, made the menu look like it lagged
            val railFocus = navItems.firstOrNull { it.isFocused }
            val isCur = name == (railFocus?.name ?: currentPage)
            val focused = isFocused
            // the current page is told by the white icon alone (no outline): only the focus gets the plate
            background = when {
                focused -> plate(FOCUS_FILL, cell)
                else -> null
            }
            val iconColor = when {
                focused -> cursorText(context)
                isCur -> Color.WHITE
                else -> NAV_INACTIVE_COLOR
            }
            iconView.setColorFilter(iconColor, PorterDuff.Mode.SRC_IN)
        }

        override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
            if (event?.action != KeyEvent.ACTION_DOWN) return super.onKeyDown(keyCode, event)
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    uiHandler.removeCallbacks(switchPageDebounce)
                    if (currentPage != name) {
                        openPage(name, requestContentFocus = true)
                    } else {
                        requestContentFocus()
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> return true
                KeyEvent.KEYCODE_DPAD_UP -> {
                    val index = navItems.indexOf(this)
                    if (index == 0) return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    val index = navItems.indexOf(this)
                    if (index == navItems.lastIndex) return true
                }
            }
            return super.onKeyDown(keyCode, event)
        }
    }

    fun focusMenu(): Boolean {
        return currentNavItem()?.requestFocus() ?: false
    }

    inner class RootLayout(context: Context) : FrameLayout(context) {
        /** Time of the last "left" key: told apart a held or fast-tapped key from a separate press at the edge. */
        private var lastLeftAt = 0L

        override fun focusSearch(focused: View?, direction: Int): View? {
            if (direction == View.FOCUS_LEFT && focused != null) {
                val content = findViewById<View>(CONTENT_CONTAINER_ID) as? ViewGroup
                if (content != null && isDescendant(content, focused)) {
                    val nextInContent = FocusFinder.getInstance().findNextFocus(content, focused, View.FOCUS_LEFT)
                    if (nextInContent != null) {
                        return nextInContent
                    }
                    return currentNavItem()
                }
            }
            return super.focusSearch(focused, direction)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    // a held or fast-tapped key: the row is still scrolling and the left neighbour may not be laid out yet,
                    // so "nothing on the left" is not the edge; only a separate press at the edge opens the menu
                    val rapid = event.repeatCount > 0 || event.eventTime - lastLeftAt < 350L
                    lastLeftAt = event.eventTime
                    val content = findViewById<View>(CONTENT_CONTAINER_ID) as? ViewGroup
                    val focused = findFocus()
                    if (content != null && focused != null && isDescendant(content, focused)) {
                        val next = FocusFinder.getInstance().findNextFocus(content, focused, View.FOCUS_LEFT)
                        if (next == null) {
                            if (rapid) return true
                            val target = currentNavItem()
                            if (target != null) {
                                target.requestFocus()
                                return true
                            }
                        }
                    }
                }
            }
            return super.dispatchKeyEvent(event)
        }
    }

    private fun plate(color: Int, size: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = size / 4f
    }

    private fun menuSignature(ctx: Context): String =
        Tmdb.visibleCategories(ctx).joinToString(",") { it.id } + "|" +
            Settings.string(ctx, Settings.LANGUAGE, "ru-RU")

    private var clockDialog: android.app.Dialog? = null

    /**
     * A wrong device clock breaks every HTTPS request, so the warning is a window that cannot be closed with Back:
     * it goes away by itself once the clock is right. The check runs again each time the app comes back (from the
     * clock settings, for one). Limit: if the check cannot reach the network, the window stays until a request succeeds.
     */
    private fun checkClock() {
        val app = requireContext().applicationContext
        Thread {
            ClockCheck.checkOnce()
            val host = activity ?: return@Thread
            host.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                if (!ClockCheck.skewed) {
                    clockDialog?.dismiss()
                    clockDialog = null
                } else if (clockDialog == null) {
                    clockDialog = showMessage(host, "Сбились дата и время", message = ClockCheck.MESSAGE, buttons = listOf(
                        // stays open on the press: it goes away by itself once the clock is right
                        DialogButton("Настроить часы", closes = false) {
                            val flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            runCatching { app.startActivity(Intent(android.provider.Settings.ACTION_DATE_SETTINGS).addFlags(flags)) }
                                .onFailure { runCatching { app.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(flags)) } }
                        },
                        DialogButton("Пропустить"),
                    ))
                }
            }
        }.start()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // the page is kept with the rest of the screen: after a wake-up or a screen mode change the menu and the
        // content must name the same page
        outState.putString(PAGE, currentPage)
    }

    override fun onDestroyView() {
        clockDialog?.dismiss()
        clockDialog = null
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        checkClock()
        val ctx = requireContext()
        if (pageToRestore.isEmpty()) LastScreen.rememberPage(ctx, currentPage)
        if (shown != menuSignature(ctx)) {
            rebuildNavRail()
            return
        }
    }

    private fun createPageFragment(name: String): Fragment {
        if (name == SEARCH_HEADER) return SearchPageFragment().also { searchPage = it }
        if (name == SETTINGS) return SettingsPageFragment()
        if (name == FAVORITES) return FavoritesPageFragment()
        val category = Tmdb.visibleCategories(requireContext()).firstOrNull { it.title.uppercase() == name }
        if (category != null) {
            return CatalogPageFragment().apply {
                arguments = Bundle().apply { putString("category", category.id) }
            }
        }
        // a name the menu no longer has (a category hidden in the settings): an empty page until the menu is rebuilt
        return Fragment()
    }

    companion object {
        const val RESTORE = "restore"
        private const val PAGE = "page"
    }
}

fun titleFrom(extras: Bundle) = Title(
    extras.getLong("id"), extras.getString("name").orEmpty(), extras.getString("overview").orEmpty(),
    extras.getString("poster"), extras.getBoolean("tv"), extras.getString("year").orEmpty(),
    extras.getString("rating").orEmpty(),
    genre = extras.getString("genre").orEmpty(),
    backdrop = extras.getString("backdrop"),
)

fun Title.toExtras() = Bundle().apply {
    putLong("id", id)
    putString("name", name)
    putString("overview", overview)
    putString("poster", poster)
    putBoolean("tv", tv)
    putString("year", year)
    putString("rating", rating)
    putString("genre", genre)
    putString("backdrop", backdrop)
}

/** Rating over the poster: just large text with a shadow, no filled plate behind it. */
class BadgeDrawable(private val text: String, color: Int) : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        textSize = 40f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = android.graphics.Paint.Align.CENTER
        setShadowLayer(5f, 0f, 1f, OVERLAY_DENSE)
    }

    override fun draw(canvas: android.graphics.Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        canvas.drawText(text, w / 2, h / 2 - (paint.descent() + paint.ascent()) / 2, paint)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: android.graphics.ColorFilter?) { paint.colorFilter = filter }
    override fun getIntrinsicWidth() = 132
    override fun getIntrinsicHeight() = 52
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}


class SkeletonPresenter(private val cardScale: Float = CARD_SCALE) : Presenter() {
    override fun onCreateViewHolder(parent: ViewGroup): ViewHolder =
        ViewHolder(SkeletonCardView(parent.context, parent.context.uiScale() * cardScale))

    override fun onBindViewHolder(holder: ViewHolder, item: Any) {}

    override fun onUnbindViewHolder(holder: ViewHolder) {}
}

class CardPresenter(private val cardScale: Float = CARD_SCALE, private val onMarked: (() -> Unit)? = null) : Presenter() {
    private companion object {
        val runtimePool: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newFixedThreadPool(3)
    }

    override fun onCreateViewHolder(parent: ViewGroup): ViewHolder =
        ViewHolder(TitleCard(parent.context, parent.context.uiScale() * cardScale))

    override fun onBindViewHolder(holder: ViewHolder, item: Any) {
        val card = holder.view as TitleCard
        val title = item as Title
        card.bind(title)
        card.setOnLongClickListener {
            when (card.toggleWatched()) {
                true -> android.widget.Toast.makeText(card.context, "Отмечено просмотренным", android.widget.Toast.LENGTH_SHORT).show()
                false -> android.widget.Toast.makeText(card.context, "Отметка снята", android.widget.Toast.LENGTH_SHORT).show()
                null -> Unit
            }
            onMarked?.invoke()
            true
        }
        val appContext = card.context.applicationContext
        card.runtimeTask?.cancel(false)
        card.runtimeTask = runtimePool.submit {
            if (card.shownId != title.id) return@submit
            // the short answer (runtime, genres) for every card of a row; the full details only for the focused one below
            val details = runCatching { Tmdb.rowInfo(appContext, title.id, title.tv) }.getOrNull()
            if (card.shownId != title.id) return@submit
            val minutes = details?.runtime ?: 0
            if (minutes > 0) card.post { card.setRuntime(title.id, minutes) }
            val genres = details?.genres?.joinToString(", ").orEmpty()
            if (title.genre.isEmpty() && genres.isNotEmpty()) card.post { card.setGenre(title.id, genres) }
        }
        val warmUp = Runnable {
            if (card.isFocused && card.shownId == title.id) runtimePool.execute {
                val backdrop = title.backdrop?.ifEmpty { null }
                    ?: runCatching { Tmdb.detailsCached(appContext, title.id, title.tv).backdrop }.getOrDefault("")
                if (backdrop.isNotEmpty()) card.post {
                    Glide.with(appContext).load("https://image.tmdb.org/t/p/w1280$backdrop").preload()
                }
            }
        }
        card.onFocused = {
            card.removeCallbacks(warmUp)
            card.postDelayed(warmUp, 300)
        }
        val poster = title.poster
        card.showPoster(poster)
    }

    override fun onUnbindViewHolder(holder: ViewHolder) {
        val card = holder.view as TitleCard
        card.runtimeTask?.cancel(false)
        card.runtimeTask = null
        card.cancelPoster()
    }
}

class PlainTextPresenter : Presenter() {
    override fun onCreateViewHolder(parent: ViewGroup): ViewHolder {
        val scale = parent.context.uiScale()
        val view = TextView(parent.context).apply {
            setTextColor(TEXT_SECONDARY)
            textSize = 18f
            gravity = Gravity.START
            setPadding(0, (18 * scale).toInt(), (24 * scale).toInt(), (18 * scale).toInt())
            isFocusable = false
            isClickable = false
        }
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, item: Any) {
        ((holder.view as TextView).text) = item as String
    }

    override fun onUnbindViewHolder(holder: ViewHolder) {}
}

class SettingsPageFragment : Fragment() {
    private var grid: CardGridView? = null

    fun focusFirst(): Boolean = grid?.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() ?: false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val scale = resources.displayMetrics.widthPixels / 1280f
        fun px(v: Int) = (v * scale).toInt()
        val page = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            // no top and bottom margins: the title keeps its own indent and the tiles go down to the bottom edge
            setPadding(px(92), 0, px(48), 0)
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(resources.displayMetrics.widthPixels, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        page.addView(TextView(requireContext()).apply {
            text = "Настройки"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 28f * scale)
            setPadding(0, px(24), 0, 0)
        })
        val tiles = ItemList(SettingsSectionPresenter()).apply { addAll(0, SETTINGS_SECTIONS) }
        tiles.listener = object : ItemList.Listener() {
            override fun onCreate(holder: ItemList.Holder) {
                holder.itemView.setOnClickListener {
                    (holder.item as? SettingsSection)?.let { section ->
                        if (section.title == "Поддержать проект") {
                            Links.openSupport(requireActivity(), SUPPORT_URL)
                            return@setOnClickListener
                        }
                        startActivity(Intent(requireContext(), SettingsActivity::class.java).putExtra("section", section.title))
                    }
                }
            }
        }
        // the same gap as between the cards of the other grids (tvGridPitch): the cards' top and bottom margins and the spacing
        val gap = ((24f * CARD_SCALE + 6f) * scale).toInt()
        // the same side room as the other grids keep round their cards (Cards.kt)
        val side = (GRID_EDGE_SIDE * scale).toInt()
        val grid = titleCardGrid(requireContext(), scale, tiles, COLUMNS, spacing = gap, titleCards = false, bottom = 0)
        this.grid = grid
        grid.stayWhenShown = true
        val gridWidth = COLUMNS * (px(290) + gap) + 2 * side
        page.addView(grid, LinearLayout.LayoutParams(gridWidth, 0, 1f).apply {
            // half of the gap more to the left: the first tile starts exactly under the caption, like the cards of the other grids
            setMargins(-side - gap / 2, 0, 0, 0)
        })
        return page
    }

    private companion object {
        const val COLUMNS = 3
    }
}

class SettingsSectionPresenter : Presenter() {
    override fun onCreateViewHolder(parent: ViewGroup): ViewHolder {
        val scale = parent.context.uiScale()
        fun dp(v: Int) = (v * scale).toInt()
        val tile = FrameLayout(parent.context)
        tile.layoutParams = ViewGroup.LayoutParams(dp(290), dp(124))
        tile.background = textTilePlate(scale)
        tile.isFocusable = true
        tile.isFocusableInTouchMode = true
        val texts = LinearLayout(parent.context)
        texts.orientation = LinearLayout.VERTICAL
        texts.setPadding(dp(16), dp(16), dp(16), dp(16))
        val title = TextView(parent.context).apply {
            setTextColor(Color.WHITE); textSize = 18f; typeface = Typeface.DEFAULT_BOLD; maxLines = 2
        }
        val description = TextView(parent.context).apply {
            setTextColor(TEXT_MUTED); textSize = 13f; maxLines = 3; setPadding(0, dp(8), 0, 0)
        }
        texts.addView(title)
        texts.addView(description)
        tile.addView(texts, FrameLayout.LayoutParams(-1, -1))
        tile.tag = Pair(title, description)
        return ViewHolder(tile)
    }

    override fun onBindViewHolder(holder: ViewHolder, item: Any) {
        val section = item as SettingsSection
        val tile = holder.view as FrameLayout
        @Suppress("UNCHECKED_CAST")
        val texts = tile.tag as Pair<TextView, TextView>
        // the grey description is unreadable on the focus colour, so it turns white with the focus
        fun paint(focused: Boolean) {
            texts.second.setTextColor(if (focused) Color.WHITE else TEXT_MUTED)
        }
        paint(tile.isFocused)
        tile.setOnFocusChangeListener { _, focused -> paint(focused) }
        texts.first.text = section.title
        val iconSize = (22 * tile.context.uiScale()).toInt()
        val icon = section.icon?.let { PathDrawable(it).apply { setBounds(0, 0, iconSize, iconSize) } }
        texts.first.setCompoundDrawables(icon, null, null, null)
        texts.first.compoundDrawablePadding = (8 * tile.context.uiScale()).toInt()
        texts.second.text = section.description
    }

    override fun onUnbindViewHolder(holder: ViewHolder) {}
}

class FavoriteEpisodePresenter : Presenter() {
    override fun onCreateViewHolder(parent: ViewGroup): ViewHolder {
        val scale = parent.context.uiScale()
        fun dp(v: Int) = (v * scale).toInt()
        val tile = FrameLayout(parent.context)
        tile.layoutParams = ViewGroup.LayoutParams(dp(280), dp(136))
        tile.background = textTilePlate(scale)
        tile.isFocusable = true
        tile.isFocusableInTouchMode = true
        val texts = LinearLayout(parent.context)
        texts.orientation = LinearLayout.VERTICAL
        texts.setPadding(dp(16), dp(16), dp(16), dp(16))
        val series = TextView(parent.context).apply {
            setTextColor(Color.WHITE); textSize = 16f; maxLines = 3; typeface = Typeface.DEFAULT_BOLD
        }
        val episode = TextView(parent.context).apply {
            setTextColor(TEXT_SECONDARY); textSize = 13f; maxLines = 2; setPadding(0, dp(8), 0, 0)
        }
        val mark = TextView(parent.context).apply { setTextColor(RATING_GOLD); textSize = 13f }
        texts.addView(series)
        texts.addView(episode)
        texts.addView(mark)
        tile.addView(texts, FrameLayout.LayoutParams(-1, -1))
        tile.tag = Triple(series, episode, mark)
        return ViewHolder(tile)
    }

    override fun onBindViewHolder(holder: ViewHolder, item: Any) {
        val favorite = item as FavoriteEpisode
        val tile = holder.view as FrameLayout
        @Suppress("UNCHECKED_CAST")
        val texts = tile.tag as Triple<TextView, TextView, TextView>
        texts.first.text = favorite.seriesTitle
        texts.second.text = favorite.episodeTitle
        texts.third.text = "★"
    }

    override fun onUnbindViewHolder(holder: ViewHolder) {}
}

class TorrentCardPresenter : Presenter() {
    override fun onCreateViewHolder(parent: ViewGroup): ViewHolder {
        val scale = parent.context.uiScale()
        fun dp(v: Int) = (v * scale).toInt()
        val tile = FrameLayout(parent.context)
        // wide: the card of a torrent is the same as in the list of torrents (title, name, source, size, seeds, peers, bookmark)
        tile.layoutParams = ViewGroup.LayoutParams(dp(340), dp(112))
        tile.background = textTilePlate(scale)
        tile.isFocusable = true
        tile.isFocusableInTouchMode = true
        return ViewHolder(tile)
    }

    override fun onBindViewHolder(holder: ViewHolder, item: Any) {
        val torrent = item as Torrent
        val tile = holder.view as FrameLayout
        tile.removeAllViews()
        // the plate and the focus come from the tile, the card inside has no background of its own
        val card = torrentRowCard(tile.context, torrent, marked = true, compact = true).apply { background = null }
        tile.addView(card, FrameLayout.LayoutParams(-1, -1))
    }

    override fun onUnbindViewHolder(holder: ViewHolder) {}
}
