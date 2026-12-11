package ru.lazytv

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import kotlin.math.roundToInt

/**
 * The bookmarks page of the TV: plain views in a scroll view, no Leanback rows. A Leanback list scrolls its rows
 * to its own alignment every time the focus goes to another row, so the captions and cards jumped; a scroll view moves
 * only as much as is needed to show the focused card. The cards and tiles are the same ones the rows used.
 */
class FavoritesPageFragment : Fragment() {
    private lateinit var scroll: JumpScrollView
    private lateinit var content: LinearLayout
    private var signature = ""
    private var firstFocus: View? = null
    private val titleHolders = mutableListOf<Presenter.ViewHolder>()
    private var titles = listOf<Title>()
    private val cardPresenter = CardPresenter()
    // the cards of every block in the order they were drawn: after a removal the focus goes to the card in the same place
    private val continueCards = mutableListOf<View>()
    private val bookmarkCards = mutableListOf<View>()
    private val episodeCards = mutableListOf<View>()
    private val watchedCards = mutableListOf<View>()

    private fun state(): String {
        val ctx = requireContext()
        return Settings.string(ctx, "favorites", "[]") + "|" + EpisodeState.revision(ctx) + "|" + Settings.string(ctx, "favorite_torrents", "[]") + "|" + Settings.string(ctx, "title_progress", "[]") + "|" + Watched.revision(ctx)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        scroll = JumpScrollView(ctx).apply {
            ownFocusScroll = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipChildren = false
            clipToPadding = false
            addView(content, ViewGroup.LayoutParams(-1, -2))
        }
        return scroll
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        whenSized { fill() }
    }

    private fun whenSized(block: () -> Unit) {
        if (scroll.width > 0) { block(); return }
        scroll.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                if (v.width > 0) {
                    v.removeOnLayoutChangeListener(this)
                    block()
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        refreshIfChanged()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) refreshIfChanged()
    }

    private fun refreshIfChanged() {
        if (!::scroll.isInitialized || scroll.width == 0) return
        // a changed mark "watched" moves the card between the lists, so it is part of the state
        if (state() != signature) {
            // a return to the page keeps the scroll and the card under the cursor; only a rebuilt list may move them
            val hadFocus = scroll.findFocus() != null
            val scrollY = scroll.scrollY
            fill()
            restorePlace(hadFocus, scrollY)
        }
    }

    /** The card or the tile that was focused before a redraw, by the block it belongs to. */
    private fun placeOf(view: View?): Pair<String, Int>? {
        if (view == null) return null
        val blocks = listOf(
            "continue" to continueCards, "bookmarks" to bookmarkCards,
            "episodes" to episodeCards, "watched" to watchedCards,
        )
        for ((name, views) in blocks) {
            val index = views.indexOf(view)
            if (index >= 0) return name to index
        }
        return if (view === watchedButton) "watchedChip" to 0 else null
    }

    private fun viewAt(place: Pair<String, Int>?): View? {
        if (place == null) return null
        val (name, index) = place
        return when (name) {
            "continue" -> continueCards.getOrNull(index)
            "bookmarks" -> bookmarkCards.getOrNull(index)
            "episodes" -> episodeCards.getOrNull(index)
            "watched" -> watchedCards.getOrNull(index)
            "watchedChip" -> watchedButton
            else -> null
        }
    }

    /** After a redraw the page scrolls back to where it was and, when it had the focus, puts the cursor on the same card. */
    private fun restorePlace(restoreFocus: Boolean, scrollY: Int) {
        val target = lastFocus
        scroll.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                scroll.viewTreeObserver.removeOnGlobalLayoutListener(this)
                if (!isAdded) return
                scroll.scrollTo(0, scrollY)
                if (restoreFocus && !isHidden) target?.requestFocus()
            }
        })
    }

    /** Puts the focus on the first card (or the first tile when there are no titles); false when the page is empty. */
    fun focusFirst(): Boolean = (lastFocus?.takeIf { it.isAttachedToWindow } ?: firstFocus)?.requestFocus() ?: false

    /** The card or tile that held the focus last: "right" from the menu returns to it, the scroll stays as it was (as in the catalog). */
    private var lastFocus: View? = null

    /** The "Просмотренные" toggle, remembered across redraws like the cards. */
    private var watchedButton: View? = null

    /**
     * The focus of a card or a tile on this page: the card wears the accent frame and the tile turns accent by itself, so
     * only the last focused view is remembered here (it takes the focus back from the menu).
     */
    private fun onFocusMark(view: View, onFocused: (() -> Unit)? = null) {
        view.setOnFocusChangeListener { v, focused ->
            if (focused) {
                lastFocus = v
                onFocused?.invoke()
            }
        }
    }

    private fun fill() {
        val ctx = requireContext()
        // the redraw may be caused by a return: the card under the cursor is found again in the new lists
        val place = placeOf(lastFocus)
        signature = state()
        content.removeAllViews()
        lastHeader = null
        watchedButton = null
        titleHolders.clear()
        continueCards.clear()
        bookmarkCards.clear()
        episodeCards.clear()
        watchedCards.clear()
        firstFocus = null
        val scale = resources.displayMetrics.widthPixels / 1280f
        // the same left edge as the title and rows of the other pages ("Фильмы", "Сериалы") and of the settings: the
        // padding is counted from the screen width, so an overridden screen size (a small TV) does not shift the page
        val pad = (92 * scale).toInt()

        content.addView(TextView(ctx).apply {
            text = "Закладки"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 34f * scale)
            // the same distance from the title to the first card as on the pages of the catalog ("Фильмы", "Сериалы")
            setPadding(pad, (16 * scale).toInt(), 0, (18 * scale).toInt())
        })

        val unfinished = TitleProgress.titles(ctx)
        // a title left half-way stands in its own block only, not among the bookmarks again
        // the watched titles (bookmarked or not) stand in their own collapsed list at the end of the page
        val seenTitles = Watched.all(ctx)
        if (Watched.hasMissing(ctx)) {
            val app = ctx.applicationContext
            Thread { if (Watched.complete(app)) activity?.runOnUiThread { if (isAdded) fill() } }.start()
        }
        titles = Favorites.all(ctx).filter { b -> unfinished.none { it.id == b.id && it.tv == b.tv } && !Watched.has(ctx, b) }
        val episodes = EpisodeState.favorites(ctx)
        // torrents saved from a film card stand among the films, one card per film: the releases of one film differ by
        // their btih hash, so a card each drew the same film three times (a bookmark and two releases)
        val savedFilms = FavoriteTorrents.films(ctx)
        if (titles.isEmpty() && savedFilms.isEmpty() && episodes.isEmpty() && unfinished.isEmpty() && seenTitles.isEmpty()) {
            content.addView(TextView(ctx).apply {
                text = "Пока пусто. Добавляйте кнопкой «Закладки» в карточке или «Добавить в избранное» у серии"
                setTextColor(TEXT_MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 18f * scale)
                setPadding(pad, (6 * scale).toInt(), 0, 0)
            })
            lastFocus = viewAt(place)
            return
        }

        // the same spread as the grid of the catalog: six columns over the full page, the last card on the right edge
        val gridWidth = scroll.width - pad - (48 * scale).toInt()
        val pitch = ((gridWidth - tvCardWidth(scale)).toFloat() / 5).roundToInt()
        // the remote has no obvious "remove": the same rule as on the phone, where the holding is written on the block
        content.addView(TextView(ctx).apply {
            text = "Удерживайте OK, чтобы убрать из списка"
            setTextColor(TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 14f * scale)
            setPadding(pad, 0, 0, (12 * scale).toInt())
        })

        if (unfinished.isNotEmpty()) {
            addHeader("Продолжить просмотр", pad, scale, first = true)
            if (unfinished.any { it.rating.isEmpty() && it.genre.isEmpty() }) {
                val app = ctx.applicationContext
                Thread { if (TitleProgress.complete(app)) activity?.runOnUiThread { if (isAdded) fill() } }.start()
            }
            addGrid(unfinished.mapIndexed { index, title ->
                val holder = cardPresenter.onCreateViewHolder(content)
                cardPresenter.onBindViewHolder(holder, title)
                holder.view.setOnClickListener {
                    startActivity(Intent(ctx, DetailsActivity::class.java).putExtras(title.toExtras()))
                }
                // the place stays in "continue watching" until it is removed here or the film is finished
                holder.view.setOnLongClickListener {
                    removeCard(continueCards, index, "Убрано из «Продолжить просмотр»") {
                        TitleProgress.remove(ctx, title.tv, title.id)
                    }
                    true
                }
                continueCards.add(holder.view)
                holder.view
            }, pad, pitch)
            if (titles.isNotEmpty() || savedFilms.isNotEmpty()) addHeader("Закладки", pad, scale)
        }
        if (titles.isNotEmpty() || savedFilms.isNotEmpty()) {
            bookmarkEntries = cardsOf(titles, savedFilms)
            val views = bookmarkEntries.mapIndexed { index, entry ->
                val holder = cardPresenter.onCreateViewHolder(content)
                titleHolders.add(holder)
                bindBookmark(holder, entry, index)
                bookmarkCards.add(holder.view)
                holder.view
            }
            addGrid(views, pad, pitch)
            fixMissingPosters()
        }
        if (episodes.isNotEmpty()) {
            addHeader("Избранные серии", pad, scale)
            val presenter = FavoriteEpisodePresenter()
            addGrid(episodes.mapIndexed { index, item ->
                val holder = presenter.onCreateViewHolder(content)
                presenter.onBindViewHolder(holder, item)
                holder.view.setOnClickListener {
                    startActivity(
                        Intent(ctx, EpisodesActivity::class.java)
                            .putExtra("source", item.source).putExtra("sourceId", item.sourceId)
                            .putExtra("title", item.seriesTitle).putExtra("note", item.note).putExtra("ref", item.ref)
                            .putExtra("alt", item.alt).putExtra("description", item.description)
                            .putExtra("episodeIndex", item.index)
                    )
                }
                holder.view.setOnLongClickListener {
                    removeCard(episodeCards, index, "Убрано из закладок") {
                        EpisodeState.toggleFavorite(ctx, item)
                    }
                    true
                }
                episodeCards.add(holder.view)
                holder.view
            }, pad, pitch)
        }
        if (seenTitles.isNotEmpty()) addWatched(seenTitles.mapIndexed { index, title ->
            val holder = cardPresenter.onCreateViewHolder(content)
            cardPresenter.onBindViewHolder(holder, title)
            holder.view.setOnClickListener {
                startActivity(Intent(ctx, DetailsActivity::class.java).putExtras(title.toExtras()))
            }
            holder.view.setOnLongClickListener {
                removeCard(watchedCards, index, "Отметка снята") {
                    Watched.set(ctx, title, false)
                }
                true
            }
            watchedCards.add(holder.view)
            holder.view
        }, pad, scale, pitch)
        // room under the last row for the focused card that grows
        content.addView(View(ctx), LinearLayout.LayoutParams(1, (24 * scale).toInt()))
        lastFocus = viewAt(place)
    }

    /**
     * Takes the card [index] of a block out of its list, draws the page again and puts the focus on the card that came
     * to its place (the last one when the tail was removed); the remote stays where it was, not back at the menu.
     */
    private fun removeCard(views: MutableList<View>, index: Int, message: String, remove: () -> Unit) {
        val scrollY = scroll.scrollY
        remove()
        Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
        fill()
        // the page is laid out first: then the scroll returns to its place and the focus shows the card that took it
        scroll.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                scroll.viewTreeObserver.removeOnGlobalLayoutListener(this)
                if (!isAdded) return
                scroll.scrollTo(0, scrollY)
                val target = views.getOrNull(index) ?: views.lastOrNull() ?: firstFocus
                if (target != null) {
                    target.requestFocus()
                } else {
                    // the block is gone and there is nothing left on the page: the cursor goes to the menu, not into the void
                    (parentFragment as? MainFragment)?.focusMenu()
                }
            }
        })
    }

    /** A card of the bookmarks grid: the film and the releases saved under it (none for a plain bookmark). */
    private class BookmarkEntry(val title: Title, val torrents: List<Torrent>)

    /** The cards of the grid in the order they are drawn: re-bound in place when a missing poster arrives. */
    private var bookmarkEntries = listOf<BookmarkEntry>()

    /** One card per film: the bookmarked films first (in their order), then the films known only by their saved releases. */
    private fun cardsOf(titles: List<Title>, saved: List<SavedFilm>): List<BookmarkEntry> {
        val byFilm = saved.associateBy { it.film.favoriteKey() }
        val bookmarked = titles.map { entry(it, byFilm[it.favoriteKey()]?.torrents.orEmpty()) }
        val rest = saved.filter { s -> titles.none { it.favoriteKey() == s.film.favoriteKey() } }
            .map { entry(it.film, it.torrents) }
        return bookmarked + rest
    }

    /** The card of the film: with saved releases it wears the mark "ТОРРЕНТ" and the counter of them. */
    private fun entry(film: Title, torrents: List<Torrent>) = BookmarkEntry(
        if (torrents.isEmpty()) film else film.copy(
            torrentKey = torrents.first().identity(),
            torrentCount = torrents.size,
        ),
        torrents,
    )

    /**
     * A bookmarked film: a tap opens the card, or (with saved releases) the preload of the only release or a choice of
     * them; a holding of OK takes the releases out and, without releases, the film itself.
     */
    private fun bindBookmark(holder: Presenter.ViewHolder, entry: BookmarkEntry, index: Int) {
        cardPresenter.onBindViewHolder(holder, entry.title)
        holder.view.setOnClickListener {
            when {
                entry.torrents.isEmpty() -> startActivity(Intent(requireContext(), DetailsActivity::class.java).putExtras(entry.title.toExtras()))
                entry.torrents.size == 1 -> openTorrent(entry.torrents.first())
                else -> chooseTorrent(entry.title, entry.torrents)
            }
        }
        holder.view.setOnLongClickListener {
            removeCard(bookmarkCards, index, "Убрано из закладок") {
                val ctx = requireContext()
                entry.torrents.forEach { FavoriteTorrents.toggle(ctx, it) }
                // a film that was bookmarked keeps its plain card: only its releases are gone
                if (entry.torrents.isEmpty()) Favorites.set(ctx, entry.title, null)
            }
            true
        }
    }

    /** A saved release goes straight to the preload, no new search. */
    private fun openTorrent(torrent: Torrent) {
        val ctx = requireContext()
        startActivity(
            Intent(ctx, TorrentsPopupActivity::class.java).putExtra("name", torrent.title)
                .putExtra("magnet", torrent.magnet).putExtra("size", torrent.size).putExtra("seeds", torrent.seeds)
                .putExtra("leeches", torrent.leeches).putExtra("source", torrent.source)
        )
    }

    /** The choice between the releases of one film: the rows of the torrents screen, a tap opens the preload of that release. */
    private fun chooseTorrent(film: Title, torrents: List<Torrent>) {
        val ctx = requireContext()
        val rows = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        var dialog: android.app.Dialog? = null
        var first: View? = null
        torrents.forEach { torrent ->
            val card = torrentRowCard(ctx, torrent, marked = true)
            // the row is the card of the torrents list; here it is one of the dialog's choices, so it takes the focus itself
            card.isFocusable = true
            card.isFocusableInTouchMode = true
            card.isClickable = true
            card.setOnFocusChangeListener { _, focused -> card.isSelected = focused }
            card.setOnClickListener {
                dialog?.dismiss()
                openTorrent(torrent)
            }
            rows.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (3 * resources.displayMetrics.density).toInt() })
            if (first == null) first = card
        }
        dialog = showMessage(
            requireActivity(), film.name, content = rows,
            buttons = listOf(DialogButton("Отмена")), initialFocus = first,
        )
    }

    /** Kept over redraws: the list stays open if the user opened it. */
    private var watchedOpen = false

    /** A focusable heading that folds the watched titles; the cards sit in a box that is shown or hidden, so the focus and scroll stay. */
    private fun addWatched(views: List<View>, pad: Int, scale: Float, pitch: Int) {
        val ctx = requireContext()
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            visibility = if (watchedOpen) View.VISIBLE else View.GONE
        }
        // a chip like the buttons of the catalog: its own focus state, the same for every button of the app
        val button = chipButton(ctx, scale, "")
        button.chipCaption = "Просмотренные (${views.size})"
        watchedButton = button
        button.setOnClickListener {
            watchedOpen = !watchedOpen
            box.visibility = if (watchedOpen) View.VISIBLE else View.GONE
        }
        button.setOnFocusChangeListener { v, focused ->
            if (focused) {
                lastFocus = v
                val bottom = (v.parent as View).bottom
                if (bottom > scroll.scrollY + scroll.height) scroll.smoothScrollTo(0, bottom - scroll.height)
            }
        }
        val header = FrameLayout(ctx).apply {
            // 12 + the 12 under the card above = 24, the gap between two rows of cards (the heading's 18 made it 30)
            setPadding(pad, (12 * scale).toInt(), 0, (6 * scale).toInt())
            addView(button, FrameLayout.LayoutParams(-2, button.layoutParams.height))
        }
        content.addView(header)
        content.addView(box, LinearLayout.LayoutParams(-1, -2))
        lastHeader = header
        // when the page has nothing else, "right" from the menu lands on this button (the cards below it are hidden)
        if (firstFocus == null) firstFocus = button
        addGrid(views, pad, pitch, target = box)
    }

    /** [first]: right under the page title, which already keeps the distance to the first block (as the cards of a plain list). */
    private var lastHeader: View? = null

    private fun addHeader(text: String, pad: Int, scale: Float, first: Boolean = false) {
        val header = TextView(requireContext()).apply {
            this.text = text
            setTextColor(TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f * scale)
            setPadding(pad, if (first) 0 else (12 * scale).toInt(), 0, (6 * scale).toInt())
        }
        // the heading of the first block is not an anchor: the page scrolls to its very top, to the page title
        lastHeader = if (first) null else header
        content.addView(header)
    }

    /** Lays the views out in rows of [perRow] (five by default), each in a cell of the grid pitch. */
    private fun addGrid(views: List<View>, pad: Int, pitch: Int, perRow: Int = 6, target: LinearLayout = content) {
        // the first row of a block brings its heading into view only when the heading is above the shown part: a page that fits is not moved
        val anchor = lastHeader
        views.chunked(perRow).forEachIndexed { rowIndex, chunk ->
            val row = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                clipChildren = false
                clipToPadding = false
                setPadding(pad, 0, 0, 0)
            }
            chunk.forEach { view ->
                val own = view.layoutParams
                val cell = FrameLayout(requireContext()).apply {
                    clipChildren = false
                    clipToPadding = false
                }
                val lp = FrameLayout.LayoutParams(own?.width ?: -2, own?.height ?: -2)
                (own as? ViewGroup.MarginLayoutParams)?.let { lp.topMargin = it.topMargin; lp.bottomMargin = it.bottomMargin }
                onFocusMark(view) {
                    // the card itself and the first row of a block bring its heading too (the first block: the page title);
                    // a page that already shows all this is not moved
                    val box = android.graphics.Rect()
                    view.getDrawingRect(box)
                    scroll.offsetDescendantRectToMyCoords(view, box)
                    val room = (14 * resources.displayMetrics.density).toInt()
                    var y = scroll.scrollY
                    val topWanted = if (rowIndex == 0) (if (anchor == null || anchor.top < 0) 0 else anchor.top) else box.top - room
                    if (topWanted < y) y = topWanted
                    else if (box.bottom + room > y + scroll.height) y = box.bottom + room - scroll.height
                    if (y != scroll.scrollY) scroll.smoothScrollTo(0, y.coerceAtLeast(0))
                }
                cell.addView(view, lp)
                row.addView(cell, LinearLayout.LayoutParams(pitch, -2))
                if (firstFocus == null) firstFocus = view
            }
            target.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
    }

    /** A bookmark saved without a poster asks TMDB for it once; the cards are rebound in place, so the focus stays. */
    private fun fixMissingPosters() {
        if (titles.none { it.poster == null || it.genre.isEmpty() }) return
        val app = requireContext().applicationContext
        val asked = titles
        Thread {
            val fixed = Favorites.withPosters(app, asked)
            activity?.runOnUiThread {
                if (!isAdded || titles !== asked || fixed == asked) return@runOnUiThread
                // the torrent cards keep the films they were drawn with: an index in [titles] does not match a card of the grid
                val next = bookmarkEntries.toMutableList()
                fixed.forEachIndexed { i, t ->
                    val at = next.indexOfFirst { it.title.id == asked[i].id && it.title.tv == asked[i].tv }
                    if (at < 0 || at >= titleHolders.size) return@forEachIndexed
                    val was = next[at]
                    next[at] = BookmarkEntry(
                        t.copy(torrentKey = was.title.torrentKey, torrentCount = was.title.torrentCount), was.torrents,
                    )
                    bindBookmark(titleHolders[at], next[at], at)
                }
                bookmarkEntries = next
                titles = fixed
                // the new records are in the preferences: the page must not take them for a change and redraw
                signature = state()
            }
        }.start()
    }
}
