package ru.lazytv

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import org.json.JSONArray

/** The "search torrents for this phrase" tile (still referenced by the list presenters). */
data class TorrentQuery(val query: String)

/**
 * The search page of the menu, in the LazyMedia layout: microphone and torrent-mode buttons next to the input, the search
 * history with "clear", and the found titles below. In torrent mode the phrase goes straight to the
 * torrent list. While no phrase is typed the grid shows the viewing history, which can be edited in place.
 * The cards are the ones of the rest of the app ([CardPresenter]), not their own copies.
 */
class SearchPageFragment : Fragment() {
    private lateinit var loader: LoadingView
    private val scale get() = resources.displayMetrics.widthPixels / 1280f
    private fun px(value: Int) = (value * scale).toInt()
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var searchBar: SearchBar
    val micView: View? get() = if (::searchBar.isInitialized) searchBar.mic else null

    private var onCard = false

    private fun View.isDescendantOf(parent: View): Boolean {
        var v: View? = this
        while (v != null) {
            if (v === parent) return true
            v = v.parent as? View
        }
        return false
    }

    /** From the menu: the cursor returns to the card it left; false when it did not stand on a card (the field opens then). */
    fun focusChosenCard(): Boolean {
        if (!::grid.isInitialized || !onCard || cards.size() == 0) return false
        grid.focusChosen()
        return true
    }
    private lateinit var input: EditText
    private lateinit var history: LinearLayout
    private lateinit var historyBlock: LinearLayout
    private lateinit var clearHistory: View
    private lateinit var grid: CardGridView
    private lateinit var message: TextView
    private var pending: Runnable? = null

    /** Titles of the grid: the found ones, or the viewing history while no phrase is typed. */
    private val cards = ItemList(ClassPresenterSelector()
        .addClassPresenter(Title::class.java, CardPresenter(CARD_SCALE)))

    // the viewing history shown under the input while no phrase is typed, and its edit mode
    private lateinit var recentHeader: LinearLayout
    private lateinit var recentActions: LinearLayout
    private var recent: List<Title> = emptyList()
    /** The grid holds the viewing history (no phrase typed): only then the edit mode exists. */
    private var showingRecent = false
    private var editing = false
    private val picked = mutableSetOf<Pair<Boolean, Long>>()

    private fun label(value: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(requireContext()).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * scale)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    /** The button of the design system ([chipButton], the same as "Фильтры"), with an icon. */
    private fun button(icon: String, caption: String, action: () -> Unit) =
        chipButton(requireContext(), scale, caption, icon).apply { setOnClickListener { action() } }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        // the header is a part of the page: it lies over the grid and goes up with the scroll (CardGridView.scrollHeaderAway),
        // as on the catalogue page; nothing stays fixed at the top
        val page = FrameLayout(requireContext())
        // the page sits to the right of the icon rail (the left edge is where the cards of the rows start); there are no
        // top and bottom margins, so the top indent is kept by the search bar and the cards go down to the bottom edge
        page.setPadding(px(92), 0, px(48), 0)
        // the header is cut at the page's top edge while it scrolls away; the grid keeps the glow of the focused card
        // inside the body wrapper below
        page.clipChildren = true
        page.clipToPadding = false

        // microphone and the input
        searchBar = SearchBar(requireActivity(), scale) { submit(it) }
        input = searchBar.input
        // the browse screen does not pass the ids of the next view, so down and up between the field, the buttons and the cards are taken here
        // down from the input goes to the nearest thing below: the "clear" of the search history, then the buttons of the viewing history
        searchBar.onDown = {
            val target = when {
                historyBlock.isShown -> clearHistory
                showingRecent && recentActions.childCount > 0 -> recentActions.getChildAt(0)
                cards.size() > 0 -> grid
                else -> null
            }
            target?.requestFocus()
            true
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                pending?.let { ui.removeCallbacks(it) }
                if (::searchBar.isInitialized && searchBar.listening) return
                val phrase = s?.toString().orEmpty().trim()
                pending = Runnable { searchTitles(phrase) }.also { ui.postDelayed(it, 600) }
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        // the search bar and the history share the whole page width: the cards below spread over the same width
        // history
        historyBlock = LinearLayout(requireContext())
        historyBlock.orientation = LinearLayout.VERTICAL
        // the caption with its "clear" button beside it, as the viewing history below has its own buttons
        val historyHeader = LinearLayout(requireContext())
        historyHeader.gravity = Gravity.CENTER_VERTICAL
        historyHeader.setPadding(0, px(16), 0, px(12))
        historyHeader.addView(label("История поиска", 22f).apply { gravity = Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(-2, px(CHIP_HEIGHT)))
        clearHistory = button(MenuIcons.DELETE, "Очистить") {
            Settings.setString(requireContext(), Settings.SEARCH_HISTORY, "[]")
            showHistory()
            input.requestFocus()
        }
        // right of "clear" there is nothing: the focus must not jump to the microphone; up goes to the microphone,
        // left goes to the menu, down goes to the first phrase
        clearHistory.setOnKeyListener { _, code, event ->
            if (event.action != KeyEvent.ACTION_DOWN) false
            else when (code) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> true
                KeyEvent.KEYCODE_DPAD_LEFT -> { focusMenu(); true }
                KeyEvent.KEYCODE_DPAD_UP -> { searchBar.mic.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    val first = history.getChildAt(0)
                    if (first != null) { first.requestFocus(); revealChip(first) }
                    first != null
                }
                else -> false
            }
        }
        historyHeader.addView(clearHistory, LinearLayout.LayoutParams(-2, px(CHIP_HEIGHT)).apply { leftMargin = px(8) })
        historyBlock.addView(historyHeader)
        history = LinearLayout(requireContext())
        // a slider: up to 12 phrases do not fit the screen, the remote scrolls the row as the focus goes right
        val historyScroll = android.widget.HorizontalScrollView(requireContext())
        historyScroll.isHorizontalScrollBarEnabled = false
        historyScroll.addView(history, FrameLayout.LayoutParams(-2, px(CHIP_HEIGHT)))
        historyBlock.addView(historyScroll, LinearLayout.LayoutParams(-1, -2))
        // the bar and the history use the whole page width, the same edges as the cards below
        val top = LinearLayout(requireContext())
        top.orientation = LinearLayout.VERTICAL
        // the top indent of the page is kept here: the page itself has no top margin any more
        top.setPadding(0, px(24), 0, 0)
        top.addView(searchBar, LinearLayout.LayoutParams(-1, -2))
        top.addView(historyBlock)

        recentHeader = LinearLayout(requireContext())
        recentHeader.gravity = Gravity.CENTER_VERTICAL
        recentHeader.setPadding(0, px(8), 0, px(4))
        recentHeader.visibility = View.GONE
        recentHeader.addView(label("Недавно открытое", 22f), LinearLayout.LayoutParams(-2, -2))
        recentActions = LinearLayout(requireContext())
        recentHeader.addView(recentActions, LinearLayout.LayoutParams(-2, px(CHIP_HEIGHT)).apply { leftMargin = px(8) })
        top.addView(recentHeader)

        message = label("", 16f, TEXT_SECONDARY)
        message.setPadding(0, px(16), 0, 0)
        message.visibility = View.GONE
        top.addView(message)

        cards.listener = object : ItemList.Listener() {
            override fun onCreate(holder: ItemList.Holder) {
                holder.itemView.setOnClickListener { open(holder.item, holder.itemView) }
            }

            override fun onBind(holder: ItemList.Holder) {
                val title = holder.item as? Title
                (holder.itemView as? TitleCard)?.setPicked(title != null && showingRecent && editing && key(title) in picked)
            }
        }
        // no reserved strip under the last row: the cards reach the bottom edge of the page
        grid = titleCardGrid(requireContext(), scale, cards, COLUMNS, bottom = 0)
        grid.stayWhenShown = true
        // up from the first row goes to the nearest controls above instead of getting stuck inside the grid
        grid.keyIntercept = { event ->
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP &&
                grid.selectedPosition in 0 until COLUMNS
            ) {
                val upTarget = when {
                    showingRecent && recentActions.childCount > 0 -> recentActions.getChildAt(0)
                    historyBlock.isShown && history.childCount > 0 -> history.getChildAt(0)
                    else -> input
                }
                upTarget.requestFocus()
            } else false
        }
        loader = LoadingView(requireContext(), scale, "")
        loader.visibility = View.GONE
        // the grid fills the whole page and its first row starts under the header; the header lies over it and goes up
        // with the scroll, the cards are cut at the page's edges here (the grid itself keeps the glow of the focused card)
        val body = FrameLayout(requireContext()).apply {
            clipChildren = true
            clipToPadding = true
            addView(grid, FrameLayout.LayoutParams(-1, -1))
            addView(loader, FrameLayout.LayoutParams(-1, -1))
        }
        page.addView(body, FrameLayout.LayoutParams(-1, -1).apply {
            val side = (GRID_EDGE_SIDE * scale).toInt()
            setMargins(-side, 0, -side, 0)
        })
        page.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        showHistory()
        // the whole top (the field, the search history, the buttons of the viewing history) scrolls away with the cards
        grid.scrollHeaderAway(top)
        // remembers whether the cursor last stood on a card (not on the field or a button): the menu returns there
        page.viewTreeObserver.addOnGlobalFocusChangeListener { _, new ->
            if (new != null && new.isDescendantOf(page)) onCard = new.isDescendantOf(grid)
        }
        // full screen width whatever the menu leaves: while the menu slides, the container changes its width every
        // frame and the grid would be laid out again each time (a jerk); a fixed width lets the page just slide
        page.layoutParams = FrameLayout.LayoutParams(resources.displayMetrics.widthPixels, ViewGroup.LayoutParams.MATCH_PARENT)
        return page
    }

    /** The answer of the voice recognizer arrives at the activity and is passed here by the menu screen. */
    fun voiceResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (::searchBar.isInitialized) searchBar.handleResult(requestCode, resultCode, data)
    }

    fun permissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (::searchBar.isInitialized) searchBar.handlePermissionsResult(requestCode, permissions, grantResults)
    }

    /** Leaving the app (Home button) must not leave the microphone on. */
    override fun onStop() {
        super.onStop()
        if (::searchBar.isInitialized) searchBar.cancelListening()
    }

    private fun focusMenu(): Boolean = (parentFragment as? MainFragment)?.focusMenu() ?: false

    private fun key(title: Title) = title.tv to title.id

    /** A card: opens the title, or in the edit mode of the history marks it for deletion. */
    private fun open(item: Any?, view: View) {
        val title = item as? Title ?: return
        if (showingRecent && editing) {
            if (!picked.remove(key(title))) picked.add(key(title))
            (view as? TitleCard)?.setPicked(key(title) in picked)
            renderRecentActions()
            return
        }
        remember(input.text.toString())
        startActivity(Intent(requireContext(), DetailsActivity::class.java).putExtras(title.toExtras()))
    }

    private fun setCards(items: List<Any>) {
        if (::grid.isInitialized) grid.resetRowSnap()
        cards.clear()
        cards.addAll(0, items)
    }

    /** The history changes while a card is open (a title is watched): the grid keeps its scroll on return. */
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden || !::grid.isInitialized) return
        // the page is left exactly as it stands: a smooth move still on its way must not carry the list further
        // while another page is open, otherwise the returned results would differ from the left ones
        grid.stopScroll()
    }

    override fun onResume() {
        super.onResume()
        showRecent()
    }

    private fun submit(phrase: String) {
        pending?.let { ui.removeCallbacks(it) }
        val text = phrase.trim()
        if (text.length < 2) return
        remember(text)
        searchTitles(text)
    }

    private fun searchTitles(phrase: String) {
        if (phrase.length < 2) {
            showRecent()
            return
        }
        // a phrase replaces the history in the grid, and the edit mode ends with it
        showingRecent = false
        editing = false
        picked.clear()
        recentHeader.visibility = View.GONE
        // the old cards go away and a spinner stands in the middle of the page until the answer comes
        message.visibility = View.GONE
        setCards(emptyList())
        val appContext = context?.applicationContext ?: return
        loader.visibility = View.VISIBLE
        Thread {
            val found = runCatching { Tmdb.search(appContext, phrase) }
            activity?.runOnUiThread {
                if (!isAdded || input.text.toString().trim() != phrase) return@runOnUiThread
                loader.visibility = View.GONE
                val titles = found.getOrDefault(emptyList())
                setCards(titles)
                message.text = if (found.isFailure) Errors.explain(found.exceptionOrNull()!!) else if (titles.isEmpty()) "В каталоге ничего не найдено" else ""
                message.visibility = if (message.text.isEmpty()) View.GONE else View.VISIBLE
            }
        }.start()
    }

    // --- viewing history -----------------------------------------------------------------------

    private fun showRecent() {
        if (input.text.toString().trim().length >= 2) {
            if (cards.size() > 0) cards.notifyArrayItemRangeChanged(0, cards.size())
            return
        }
        loader.visibility = View.GONE
        recent = History.all(context ?: return)
        showingRecent = recent.isNotEmpty()
        if (!showingRecent) {
            editing = false
            picked.clear()
        }
        // marks of titles that are gone from the history make no sense
        picked.retainAll(recent.map { key(it) }.toSet())
        // the same number of cards: they are replaced in place, so the scroll and the focus stay where they were (back from a card)
        if (cards.size() == recent.size && recent.isNotEmpty()) {
            var changed = false
            recent.forEachIndexed { i, t -> if (cards.get(i) != t) { cards.replace(i, t); changed = true } }
            // another list of the same size: the room added under its last row belongs to the old one
            if (changed && ::grid.isInitialized) grid.resetRowSnap()
            cards.notifyArrayItemRangeChanged(0, cards.size())
        } else setCards(recent)
        recentHeader.visibility = if (showingRecent) View.VISIBLE else View.GONE
        message.visibility = View.GONE
        renderRecentActions()
        if (recent.any { it.poster == null }) {
            val appContext = context?.applicationContext ?: return
            Thread {
                val fixed = History.withPosters(appContext, recent)
                activity?.runOnUiThread {
                    if (isAdded && showingRecent && fixed != recent) {
                        recent = fixed
                        // replaced one by one: clearing the grid would take the remote focus off the cards
                        if (cards.size() == fixed.size) fixed.forEachIndexed { i, t -> if (cards.get(i) != t) cards.replace(i, t) }
                        else setCards(fixed)
                    }
                }
            }.start()
        }
    }

    /** "Редактировать" turns into the buttons of the edit mode; the one that deletes the chosen sits next to "Готово". */
    private fun renderRecentActions() {
        recentActions.removeAllViews()
        fun add(view: View) {
            // the remote goes from the buttons straight down to the cards
            view.nextFocusDownId = grid.id
            // and up to the input: the field is wider than the button and the search for the nearest view above may miss it
            if (input.id == View.NO_ID) input.id = View.generateViewId()
            view.nextFocusUpId = input.id
            // left and right walk the buttons of the row; at the ends the focus stays instead of jumping to the microphone
            view.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) false
                else when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        // up goes to the first phrase of the search history when it is there, otherwise back to the field
                        val first = if (historyBlock.isShown) history.getChildAt(0) else null
                        (first ?: input).requestFocus()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        val next = recentActions.getChildAt(recentActions.indexOfChild(view) + 1)
                        if (next != null) next.requestFocus()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        val prev = recentActions.getChildAt(recentActions.indexOfChild(view) - 1)
                        if (prev != null) {
                            prev.requestFocus()
                        } else {
                            focusMenu()
                        }
                        true
                    }
                    else -> false
                }
            }
            recentActions.addView(view, LinearLayout.LayoutParams(-2, -1).apply { leftMargin = px(12) })
        }
        if (editing) {
            add(button(MenuIcons.DELETE, "Очистить всё") { askClearRecent() })
            if (picked.isNotEmpty()) add(button(MenuIcons.DELETE, "Удалить (${picked.size})") { removePicked() })
            add(button(MenuIcons.CHECK, "Готово") { setEditing(false) })
        } else {
            add(button(MenuIcons.DELETE, "Очистить всё") { askClearRecent() })
            add(button(MenuIcons.EDIT, "Редактировать") { setEditing(true) })
        }
    }

    private fun setEditing(on: Boolean) {
        editing = on
        picked.clear()
        cards.notifyArrayItemRangeChanged(0, cards.size())
        renderRecentActions()
        // the buttons were made again: the focus goes to the one that ends or starts the mode
        recentActions.getChildAt(recentActions.childCount - 1)?.requestFocus()
    }

    private fun removePicked() {
        History.remove(requireContext(), recent.filter { key(it) in picked })
        picked.clear()
        showRecent()
        recentActions.getChildAt(recentActions.childCount - 1)?.requestFocus()
    }

    private fun askClearRecent() {
        // "Отмена" first: it takes the focus, so a stray press of OK on the remote deletes nothing
        showMessage(requireActivity(), "Очистить весь список?", message = "Недавно открытое будет удалено.", buttons = listOf(
            DialogButton("Отмена"),
            DialogButton("Очистить") {
                History.clear(requireContext())
                picked.clear()
                editing = false
                showRecent()
                input.requestFocus()
            },
        ))
    }

    // --- search history ------------------------------------------------------------------------

    private fun saved(): List<String> {
        val raw = Settings.string(requireContext(), Settings.SEARCH_HISTORY, "[]")
        val array = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until array.length()).map { array.getString(it) }
    }

    private fun remember(phrase: String) {
        val text = phrase.trim()
        if (text.length < 2) return
        val list = (listOf(text) + saved().filter { !it.equals(text, true) }).take(12)
        Settings.setString(requireContext(), Settings.SEARCH_HISTORY, JSONArray(list).toString())
        showHistory()
    }

    private fun showHistory() {
        val hadFocus = history.hasFocus()
        history.removeAllViews()
        val items = saved()
        historyBlock.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        items.forEachIndexed { index, phrase ->
            val chip = button(MenuIcons.HISTORY, phrase) {
                input.setText(phrase)
                input.setSelection(phrase.length)
                submit(phrase)
            }.also { (it.getChildAt(1) as TextView).apply { maxLines = 1; maxWidth = px(220); ellipsize = android.text.TextUtils.TruncateAt.END } }
            // the row is a slider: the focus walks the phrases itself, also those out of sight, and stays at the ends
            chip.setOnKeyListener { _, code, event ->
                if (event.action != KeyEvent.ACTION_DOWN) false
                else if (code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    val step = if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                    val next = history.getChildAt(index + step)
                    if (next != null) {
                        next.requestFocus()
                        revealChip(next)
                    } else if (step < 0) {
                        focusMenu()
                    }
                    true
                } else if (code == KeyEvent.KEYCODE_DPAD_UP) {
                    // the "clear" stands right above the phrases: up goes to it, as the eye expects
                    clearHistory.requestFocus()
                    true
                } else if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    val downTarget = when {
                        showingRecent && recentActions.childCount > 0 -> recentActions.getChildAt(0)
                        cards.size() > 0 -> grid
                        else -> null
                    }
                    downTarget?.requestFocus()
                    true
                } else false
            }
            history.addView(chip, LinearLayout.LayoutParams(-2, -1).apply { rightMargin = px(12) })
        }
        // rebuilding the chips after clicking one must not drop focus back onto the input (which reopens the keyboard)
        if (hadFocus) history.getChildAt(0)?.requestFocus()
    }

    /** Scrolls the phrase row so the focused chip is fully seen, not cut by the row's edge. */
    private fun revealChip(chip: View) {
        val scroll = history.parent as? android.widget.HorizontalScrollView ?: return
        val pad = px(12)
        val left = chip.left - pad
        val right = chip.right + pad - scroll.width
        when {
            left < scroll.scrollX -> scroll.smoothScrollTo(left.coerceAtLeast(0), 0)
            right > scroll.scrollX -> scroll.smoothScrollTo(right.coerceAtLeast(0), 0)
        }
    }

    override fun onDestroyView() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroyView()
    }

    private companion object {
        // the same grid as the "show all" page of a row
        const val COLUMNS = 6
    }
}
