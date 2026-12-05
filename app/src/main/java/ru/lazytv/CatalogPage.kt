package ru.lazytv

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.doOnLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

/**
 * A catalogue list ("Фильмы", "Сериалы") as one long grid: the filter and sort buttons on top, the cards under them,
 * the next TMDB page asked for while the cursor nears the end. There are no rows of collections and no
 * "Результаты" tile any more: everything is one list, so the remote only ever scrolls down.
 */
class CatalogPageFragment : Fragment() {
    private val scale get() = resources.displayMetrics.widthPixels / 1280f
    private fun px(value: Int) = (value * scale).toInt()

    /** The catalogue list of this page; the id comes from the menu row. */
    private val category: Category get() = Tmdb.categories.first { it.id == requireArguments().getString("category") }

    private lateinit var filterChip: LinearLayout
    private lateinit var sortChip: LinearLayout
    private lateinit var resetChip: LinearLayout
    private lateinit var filtersText: TextView
    private lateinit var grid: CardGridView
    private lateinit var message: TextView
    private lateinit var retryChip: LinearLayout
    private lateinit var loading: LoadingView
    /** A later page being asked again, or one that did not come: a small line at the bottom edge, over the cards. */
    private lateinit var loadingMore: LoadingView

    private val cards = ItemList(
        ClassPresenterSelector()
            .addClassPresenter(Title::class.java, CardPresenter(CARD_SCALE) { dropWatched() })
            .addClassPresenter(SkeletonCard::class.java, SkeletonPresenter(CARD_SCALE)),
    )

    /** Grey cards stand in the grid until the first page comes (instead of a spinner over an empty page). */
    private var skeletonCards = false

    private fun clearSkeletonCards() {
        if (!skeletonCards) return
        skeletonCards = false
        cards.clear()
    }

    /** With "hide watched" on in this list's filter a title just marked leaves the grid with the item animation. */
    private fun dropWatched() {
        val ctx = context ?: return
        if (!CatalogFilter.load(ctx, category.id).hideWatched) return
        val gone = (0 until cards.size()).filter { (cards.get(it) as? Title)?.let { t -> Watched.has(ctx, t) } == true }
        if (gone.isEmpty()) return
        // the focus goes to the nearest card that stays (next one first) before the removed one fades out, otherwise
        // the platform drops it on the first button of the page
        val held = grid.focusedChild?.let { grid.getChildAdapterPosition(it) } ?: -1
        var target = -1
        if (held in gone) {
            // nobody gets the focus while the card fades (the platform would hand it to the first button, and a card of
            // another row would scroll the grid); the card that takes the removed one's place gets it when the shift is over
            target = held - gone.count { it < held }
            (view as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        // the grid has no item animator (it made the list jump while paging): it is on only for this removal
        grid.itemAnimator = androidx.recyclerview.widget.DefaultItemAnimator().apply { supportsChangeAnimations = false }
        for (i in gone.asReversed()) cards.removeAt(i)
        grid.postDelayed({
            grid.itemAnimator = null
            if (isAdded) {
                (view as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
                if (target >= 0) grid.findViewHolderForAdapterPosition(minOf(target, cards.size() - 1))?.itemView?.requestFocus()
            }
        }, 600)
    }
    /** True while the spinner covers the page and the first page of cards has not come yet. */
    private var skeletons = false
    /** Failed asks in a row: the page is asked again by itself a few times before the error is shown. */
    private var failures = 0
    /** The filter and sort the list was built with: compared on return to know when it has to be asked again. */
    private var signature = ""
    private var nextPage = 1
    private var busy = false
    private var finished = false
    private var loadJob: Job? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        // the header is a part of the page: it lies over the grid and goes up with the scroll (CardGridView.scrollHeaderAway)
        val page = FrameLayout(requireContext())
        // the same left and right edges as the rows of the other pages (to the right of the icon rail); the page has no
        // top and bottom margins, so the cards go down to the bottom edge and the header keeps its own top indent
        page.setPadding(px(92), 0, px(48), 0)
        // the header is cut at the page's top edge while it scrolls away
        page.clipChildren = true
        page.clipToPadding = false
        // the name of the page, the buttons, the line of the chosen filters and the error with its button: the whole header
        val top = LinearLayout(requireContext())
        top.orientation = LinearLayout.VERTICAL
        // the top indent is the header's own: it scrolls away together with the header
        top.setPadding(0, px(21), 0, 0)

        // the name of the page, like the title row of the other pages, and the buttons of the list in the same line
        val header = LinearLayout(requireContext())
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = android.view.Gravity.CENTER_VERTICAL
        top.addView(header)
        header.addView(TextView(requireContext()).apply {
            text = category.title
            setTextColor(android.graphics.Color.WHITE)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 28f * scale)
        })

        // the buttons of the list: the filters and the sort order, made by the one button of the design system
        val buttons = LinearLayout(requireContext())
        buttons.orientation = LinearLayout.HORIZONTAL
        buttons.gravity = android.view.Gravity.CENTER_VERTICAL
        buttons.setPadding(px(24), 0, 0, 0)
        filterChip = chipButton(requireContext(), scale, "Фильтры", MenuIcons.FILTER).apply {
            setOnClickListener {
                startActivity(Intent(requireContext(), FiltersActivity::class.java).putExtra("category", category.id))
            }
        }
        resetChip = chipButton(requireContext(), scale, "Сбросить").apply { setOnClickListener { resetFilters() } }
        sortChip = chipButton(requireContext(), scale, "Сортировка", MenuIcons.SORT).apply { setOnClickListener { chooseSort() } }
        buttons.addView(resetChip, LinearLayout.LayoutParams(-2, px(CHIP_HEIGHT)).apply { rightMargin = px(16) })
        buttons.addView(filterChip, LinearLayout.LayoutParams(-2, px(CHIP_HEIGHT)).apply { rightMargin = px(16) })
        buttons.addView(sortChip, LinearLayout.LayoutParams(-2, px(CHIP_HEIGHT)))
        // a catalogue without its own sort and filters shows only the list
        if (!CatalogFilter.supports(category.id)) buttons.visibility = View.GONE
        // the buttons sit on the right page edge: the last card of a row is pressed to the same edge
        header.addView(View(requireContext()), LinearLayout.LayoutParams(0, 1, 1f))
        header.addView(buttons, LinearLayout.LayoutParams(-2, -2))
        // what is chosen now, one line under the buttons
        filtersText = TextView(requireContext()).apply {
            setTextColor(TEXT_MUTED)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 15f * scale)
            setPadding(0, px(8), 0, 0)
            visibility = View.GONE
        }
        top.addView(filtersText)

        message = TextView(requireContext()).apply {
            setTextColor(TEXT_SECONDARY)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 16f * scale)
            setPadding(0, px(12), 0, 0)
            visibility = View.GONE
        }
        top.addView(message)
        // shown under the error text when the first page could not be fetched even after the automatic tries
        retryChip = chipButton(requireContext(), scale, "Повторить").apply {
            visibility = View.GONE
            setOnClickListener { retryNow() }
        }
        top.addView(retryChip, LinearLayout.LayoutParams(-2, px(CHIP_HEIGHT)).apply { topMargin = px(12) })

        cards.listener = object : ItemList.Listener() {
            override fun onCreate(holder: ItemList.Holder) {
                holder.itemView.setOnClickListener {
                    (holder.item as? Title)?.let {
                        // the card that was opened gets the focus back when the page is shown again
                        openedPosition = holder.adapterPosition
                        startActivity(Intent(requireContext(), DetailsActivity::class.java).putExtras(it.toExtras()))
                    }
                }
            }
        }
        // no reserved strip under the last row: the cards reach the page's bottom edge (the glow of the bottom row is cut
        // by the screen edge)
        grid = titleCardGrid(requireContext(), scale, cards, COLUMNS, bottom = 0)
        // up from the first row of the grid is sent to the buttons by hand
        grid.keyIntercept = { event ->
            val up = event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP && event.action == android.view.KeyEvent.ACTION_DOWN
            if (up && grid.selectedPosition < COLUMNS && filterChip.isShown) nearestChip().requestFocus() else false
        }
        grid.onSelected = { position ->
            // two rows before the end: the next page is asked for
            if (position >= cards.size() - COLUMNS * 2) loadNext()
        }
        // the remote goes from the buttons straight down to the cards
        for (chip in listOf(resetChip, filterChip, sortChip)) chip.nextFocusDownId = grid.id
        // the browse screen does not pass the focus between the neighbours of the header: right and left walk the buttons,
        // at the ends the focus stays instead of jumping to a view that is not beside them
        for (chip in listOf(resetChip, filterChip, sortChip)) chip.setOnKeyListener { view, code, event ->
            if (event.action != android.view.KeyEvent.ACTION_DOWN) false
            else if (code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT || code == android.view.KeyEvent.KEYCODE_DPAD_LEFT) {
                val visible = (0 until buttons.childCount).map { buttons.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
                val step = if (code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                val next = visible.getOrNull(visible.indexOf(view) + step)
                if (next != null) next.requestFocus()
                // left of the first button the menu opens: the platform search would pick a card of the grid below
                else if (step < 0) (parentFragment as? MainFragment)?.focusMenu()
                // right of the last button there is nothing to go to
                true
            } else if (code == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                if (cards.size() > 0 && !skeletons) grid.requestFocus()
                true
            } else false
        }

        val body = FrameLayout(requireContext()).apply {
            // the grid itself does not clip (the glow of the focused card has to show), so the list is cut at the page's
            // edges here; the header lies over the grid and moves with the same scroll, the rows stay below it
            clipChildren = true
            clipToPadding = true
            addView(grid, FrameLayout.LayoutParams(-1, -1))
            // one spinner over the whole page until the first cards come
            loading = LoadingView(requireContext(), scale)
            loading.visibility = View.GONE
            addView(loading, FrameLayout.LayoutParams(-1, -1))
            // a later page that is being asked again, or did not come at all: seen at the bottom edge, not in silence
            loadingMore = LoadingView(requireContext(), scale, "Загружаем…")
            loadingMore.visibility = View.GONE
            addView(
                loadingMore,
                FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(16) },
            )
        }
        // the grid fills the whole page and its first row starts under the header; the header lies over it and goes up
        // with the scroll, so nothing stays fixed at the top
        page.addView(body, FrameLayout.LayoutParams(-1, -1).apply {
            val side = (GRID_EDGE_SIDE * scale).toInt()
            setMargins(-side, 0, -side, 0)
        })
        page.addView(top, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.TOP))
        grid.scrollHeaderAway(top)

        // full screen width whatever the menu leaves: while the menu slides, the container changes its width every
        // frame and the grid would be laid out again each time (a jerk); a fixed width lets the page just slide
        page.layoutParams = FrameLayout.LayoutParams(resources.displayMetrics.widthPixels, ViewGroup.LayoutParams.MATCH_PARENT)
        return page
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        signature = CatalogFilter.signature(requireContext(), category.id)
        renderButtons()
        OfflineCover.listenClose(onPlateClosed)
        startOver()
    }

    /** Set while the menu opened the page before the cards arrived: the focus moves to the first card once they stand. */
    private var wantCardFocus = false

    /**
     * Puts the focus on the card that was left with, instead of the filter buttons. The list keeps its scroll and the
     * header its place, as on the bookmarks and search pages; a page that has never been shown starts on its first card.
     * Returns false when the cards are not there yet (skeletons); the focus is handed over as soon as they arrive.
     */
    fun focusFirstCard(): Boolean {
        // asked before the page is built or filled (a cold start): remembered, done when the cards stand
        if (!::grid.isInitialized || cards.size() == 0 || skeletons) {
            wantCardFocus = true
            return false
        }
        wantCardFocus = false
        // the chosen card is kept between visits (CardGridView.focusChosen); it is reset to the first one only when the
        // list itself starts over (a filter or sort change)
        claimGrid(force = true)
        return true
    }

    /**
     * Gives the focus to the grid when nobody has it, or when a button has it only because the app has just opened (no key
     * pressed yet). A button the user came to keeps the focus: the cards must not pull it away. The menu or another page
     * keeps theirs too.
     * Repeated after the next layout and the frame that follows it: on a fresh page the grid is not laid out yet, the
     * first request does nothing and the system then focuses the first button by itself.
     */
    private fun claimGrid(force: Boolean = false) {
        fun take(always: Boolean = false) {
            val held = activity?.currentFocus
            // a button holds the focus either because the system put it there when the app opened (nobody has pressed a key yet:
            // the first card must be active once the films stand) or because the user came there: that one stays
            val onButton = listOf(resetChip, filterChip, sortChip).any { it.hasFocus() }
            if (always || held == null || (onButton && !userSteered)) grid.focusChosen()
        }
        // [force]: the user pressed "right" or OK on the menu, the focus sits on the menu item and must leave it; the
        // delayed repeats below stay careful so they do not pull the focus back after the user has gone to the menu
        take(force)
        // only the frame of the first layout: a later repeat would pull the focus back from the buttons the user has
        // already reached (there is no browse screen any more that hands the focus to the first button by itself).
        // A list still moving to a row has no card with the focus for a moment: the repeat must not take that for
        // "nobody holds the focus" and pull the cursor back to the card chosen before
        grid.doOnLayout {
            it.post {
                if (isAdded && grid.scrollState == RecyclerView.SCROLL_STATE_IDLE) take()
            }
        }
    }

    /** The button above the focused card (or the closest one to it): the first cards go up to the filters, the next ones to the sort. */
    private fun nearestChip(): View {
        val visible = listOf(resetChip, filterChip, sortChip).filter { it.isShown }
        if (visible.isEmpty()) return filterChip
        val card = grid.focusedChild ?: return visible.first()
        val at = IntArray(2)
        card.getLocationOnScreen(at)
        val x = at[0] + card.width / 2
        fun gap(chip: View): Int {
            chip.getLocationOnScreen(at)
            return if (x < at[0]) at[0] - x else if (x > at[0] + chip.width) x - (at[0] + chip.width) else 0
        }
        return visible.minBy { gap(it) }
    }

    /** The captions of the buttons after a choice on the filters or sort screens. */
    private fun renderButtons() {
        if (!CatalogFilter.supports(category.id)) return
        val ctx = requireContext()
        val filter = CatalogFilter.load(ctx, category.id)
        filterChip.chipCaption = if (filter.count > 0) "Фильтры ${filter.count}" else "Фильтры"
        sortChip.chipCaption = "Сортировка · ${CatalogFilter.sort(ctx, category.id).label.replaceFirstChar { it.lowercase() }}"
        // the reset is only useful when something is chosen; the line under the buttons names what is chosen
        resetChip.visibility = if (filter.count > 0) View.VISIBLE else View.GONE
        val chosen = filter.describe(category)
        filtersText.text = chosen
        filtersText.visibility = if (chosen.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Clears every filter of the list and asks it again. */
    private fun resetFilters() {
        val ctx = requireContext()
        CatalogFilter.save(ctx, category.id, CatalogFilter())
        signature = CatalogFilter.signature(ctx, category.id)
        renderButtons()
        // resetChip hides itself here: hand focus to filterChip so it does not jump back to the menu
        filterChip.requestFocus()
        startOver()
    }

    /** The sort choice is a small window over the page: the list is asked again with the new order at once. */
    private fun chooseSort() {
        val ctx = requireContext()
        val all = CatalogSort.values()
        showChoice(requireActivity(), "Сортировка", all.map { it.label }, all.indexOf(CatalogFilter.sort(ctx, category.id))) { which ->
            CatalogFilter.saveSort(ctx, category.id, all[which])
            signature = CatalogFilter.signature(ctx, category.id)
            renderButtons()
            startOver()
        }
    }

    /** The position of the card that was opened: the focus returns to it, not to the card of the row before. */
    private var openedPosition = -1

    private fun restoreOpenedFocus() {
        val position = openedPosition.takeIf { it in 0 until cards.size() } ?: return
        openedPosition = -1
        fun focus(): Boolean = grid.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus() ?: false
        grid.post {
            if (!isAdded || isHidden) return@post
            if (!focus()) {
                grid.scrollToPosition(position)
                grid.post { focus() }
            }
        }
    }

    /** The filters or the sort could have changed on their own screens: the list is built from the first page again. */
    override fun onResume() {
        super.onResume()
        if (!::grid.isInitialized) return
        val current = CatalogFilter.signature(requireContext(), category.id)
        if (current != signature) {
            signature = current
            renderButtons()
            startOver()
        } else if (cards.size() > 0) {
            // a title marked watched on its card comes back dimmed in this grid too
            cards.notifyArrayItemRangeChanged(0, cards.size())
            dropWatched()
            restoreOpenedFocus()
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!::grid.isInitialized) return
        if (hidden) {
            // the page is left exactly as it stands: a smooth move still on its way must not carry the list further
            // while the menu is open, otherwise the returned page (and its header) would differ from the left one
            grid.stopScroll()
            return
        }
        val current = CatalogFilter.signature(requireContext(), category.id)
        if (current != signature) {
            signature = current
            renderButtons()
            startOver()
        } else if (cards.size() > 0) {
            cards.notifyArrayItemRangeChanged(0, cards.size())
            // the hidden page did not move; the strip of the next row is hidden now, once, instead of under the menu
            grid.settleAfterShow()
        }
    }

    override fun onDestroyView() {
        OfflineCover.unlistenClose(onPlateClosed)
        loadJob?.cancel()
        autoRetry?.cancel()
        super.onDestroyView()
    }

    private var autoRetry: Job? = null

    /** The failure with an empty page, kept while the plate covers the screen; the plate's own words are shown instead. */
    private var lastError: Throwable? = null

    /** Nothing to show and the ask failed: the reason and the way to ask again. Never under the plate. */
    private fun showFailure(error: Throwable) {
        message.text = Errors.explain(error) + "\n" + Errors.details(error, "api.themoviedb.org")
        message.visibility = View.VISIBLE
        retryChip.visibility = View.VISIBLE
        if (activity?.currentFocus == null) retryChip.requestFocus()
        // the page asks again by itself: the owner should not have to press the button (a paused TMDB or a late network);
        // the spinner keeps turning under the error so the empty screen does not look dead
        skeletons = true
        loading.caption("Повторим автоматически…")
        loading.visibility = View.VISIBLE
        autoRetry?.cancel()
        autoRetry = viewLifecycleOwner.lifecycleScope.launch {
            kotlinx.coroutines.delay(AUTO_RETRY_MS)
            if (isAdded && !isHidden && cards.size() == 0) retryNow()
        }
    }

    /** The owner closed the plate while the page had nothing to show: the page says why now. */
    private val onPlateClosed = {
        if (isAdded && !busy && cards.size() == 0) lastError?.let { showFailure(it) }
    }

    /** A "paused" TMDB (nothing opened it earlier) is asked again for real, not read from the pause. */
    private fun retryNow() {
        com.lmd.dpi.DpiBypass.forget("api.themoviedb.org")
        com.lmd.dpi.DpiBypass.forget("image.tmdb.org")
        startOver()
    }

    private fun startOver() {
        autoRetry?.cancel()
        loadJob?.cancel()
        lastError = null
        skeletonCards = false
        cards.clear()
        grid.resetChosen()
        nextPage = 1
        busy = false
        finished = false
        message.visibility = View.GONE
        retryChip.visibility = View.GONE
        failures = 0
        val ctx = requireContext()
        val filter = CatalogFilter.load(ctx, category.id)
        // the first page is warmed at the start of the app: it stands at once, without a spinner
        val cached = Tmdb.peekPage(ctx, category, CatalogFilter.sort(ctx, category.id).sort, 1, filter.query(category.tv))
        if (cached != null) {
            cards.addAll(0, MoreTile.withoutWatched(ctx, cached, filter.hideWatched))
            skeletons = false
            loading.visibility = View.GONE
            nextPage = 2
        } else {
            skeletons = true
            loading.visibility = View.GONE
            skeletonCards = true
            cards.addAll(0, List(COLUMNS * 3) { SkeletonCard })
        }
        loadNext()
    }

    /** Asks TMDB for the next page; pages made up only of watched titles are skipped. */
    private fun loadNext() {
        if (busy || finished || !isAdded) return
        busy = true
        val page = nextPage
        val appContext = requireContext().applicationContext
        val more = MoreTile("${category.title}: Результаты", category = category.id, sort = CatalogFilter.sort(appContext, category.id).sort, filtered = true)
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { more.loadPage(appContext, page) } }
            if (!isActive || !isAdded) return@launch
            busy = false
            // a failed ask is repeated after a pause (the spinner keeps turning): one slow or dropped connection of a
            // set-top box must not leave the page empty or stuck
            // the plate over the screen already says why nothing comes: under it the page asks nothing more and keeps
            // its own words for the moment the plate is closed, so one failure is never shown twice at once
            val underPlate = OfflineCover.blocking
            if (result.isFailure && failures < MAX_RETRIES && !underPlate) {
                failures++
                // the system says "online" even behind a white list, so the page itself tells that the catalogue server is silent
                if (skeletons) {
                    // the plates give way to the words: the owner should see why nothing comes
                    clearSkeletonCards()
                    loading.caption("Каталог не отвечает (возможно, ограничен доступ). Повтор $failures из $MAX_RETRIES…")
                    loading.visibility = View.VISIBLE
                } else {
                    // the cards stand: a portion being asked again is seen at the bottom edge, not in silence
                    loadingMore.caption("Повтор $failures из $MAX_RETRIES")
                    loadingMore.visibility = View.VISIBLE
                }
                kotlinx.coroutines.delay(RETRY_PAUSE_MS)
                if (isActive && isAdded) loadNext()
                return@launch
            }
            if (skeletons) {
                // kept while the next page is asked for at once (only watched titles): hiding it restarts the animation
                if (result.getOrNull()?.let { it.titles.isEmpty() && !it.ended } != true) {
                    loading.visibility = View.GONE
                    skeletons = false
                    clearSkeletonCards()
                }
            }
            if (result.isSuccess) failures = 0
            result.onSuccess { loaded ->
                // a portion that was asked again and has come: the bottom line goes
                loadingMore.visibility = View.GONE
                // titles already shown are not added twice when TMDB repeats one on the next page
                val fresh = loaded.titles.filter { t -> (0 until cards.size()).none { (cards.get(it) as? Title)?.id == t.id } }
                if (loaded.ended) finished = true else nextPage = page + 1
                if (fresh.isNotEmpty()) cards.addAll(cards.size(), fresh)
                // only while nobody has the focus: if the user went elsewhere meanwhile (a button, the menu), it is not taken away
                if (wantCardFocus && cards.size() > 0) {
                    wantCardFocus = false
                    claimGrid()
                }
                if (loaded.ended && cards.size() == 0) {
                    message.text = "Ничего не найдено"
                    message.visibility = View.VISIBLE
                } else if (fresh.isEmpty() && !loaded.ended) {
                    // a page that held only watched titles adds nothing: the next one is asked for at once
                    loadNext()
                }
            }.onFailure { error ->
                failures = 0
                if (cards.size() == 0) {
                    finished = true
                    lastError = error
                    // under the plate the page keeps quiet: the owner closed the plate to see the page's own words
                    if (underPlate) loading.visibility = View.GONE else showFailure(error)
                } else {
                    // the list stands and the next portion did not come: the end of the page says so at once; the next
                    // move of the cursor asks again (loadNext runs from onSelected while the cursor is near the end)
                    loadingMore.caption("Не загрузилось. Повтор при движении курсора")
                    loadingMore.visibility = View.VISIBLE
                }
                // a later page that failed is asked again on the next move of the cursor near the end
            }
        }
    }

    private companion object {
        // the same grid as the "show all" page of a row and the search page
        const val COLUMNS = 5
        const val CARD_SCALE = 0.82f
        const val MAX_RETRIES = 3
        const val RETRY_PAUSE_MS = 2000L
        const val AUTO_RETRY_MS = 8_000L
    }
}
