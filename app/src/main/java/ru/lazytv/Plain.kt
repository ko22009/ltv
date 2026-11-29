package ru.lazytv

import android.content.Context
import android.graphics.Rect
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/*
 * The small plain replacements of what the app used from Leanback: a presenter that makes and fills a view, a list of items
 * for a RecyclerView and the grid of cards with the TV focus. No library below this file moves the screen by itself.
 */

/** Makes the view of an item and fills it; one presenter for one kind of item. */
abstract class Presenter {
    class ViewHolder(@JvmField val view: View)

    abstract fun onCreateViewHolder(parent: ViewGroup): ViewHolder
    abstract fun onBindViewHolder(holder: ViewHolder, item: Any)
    open fun onUnbindViewHolder(holder: ViewHolder) {}
}

/** Chooses the presenter by the class of the item. */
class ClassPresenterSelector {
    private val map = LinkedHashMap<Class<*>, Presenter>()
    val presenters: List<Presenter> get() = map.values.distinct()

    fun addClassPresenter(cls: Class<*>, presenter: Presenter): ClassPresenterSelector {
        map[cls] = presenter
        return this
    }

    fun presenterFor(item: Any): Presenter =
        map[item.javaClass] ?: map.entries.first { it.key.isAssignableFrom(item.javaClass) }.value
}

/** How much the card under the cursor grows, the same for the grids and the pages of cards. */
const val FOCUS_ZOOM = 1.14f

private val SCROLL_CURVE = android.view.animation.DecelerateInterpolator()

/** The card or tile under the cursor grows and comes over its neighbours: the only focus mark of the cards. */
fun zoomOnFocus(view: View) {
    view.setOnFocusChangeListener { v, focused ->
        val to = if (focused) FOCUS_ZOOM else 1f
        v.animate().scaleX(to).scaleY(to).translationZ(if (focused) 8f else 0f).setDuration(150).start()
    }
}

/** The items of a list or a grid, shown by the presenters; the methods are the ones the pages used. */
class ItemList(private val selector: ClassPresenterSelector) : RecyclerView.Adapter<ItemList.Holder>() {
    constructor(presenter: Presenter) : this(ClassPresenterSelector().addClassPresenter(Any::class.java, presenter))

    class Holder(val inner: Presenter.ViewHolder, val presenter: Presenter) : RecyclerView.ViewHolder(inner.view) {
        var item: Any? = null
    }

    /** The pages hook their click and focus handlers here, once for a made view and again on every fill. */
    open class Listener {
        open fun onCreate(holder: Holder) {}
        open fun onBind(holder: Holder) {}
        open fun onAttachedToWindow(holder: Holder) {}
    }

    var listener: Listener? = null
    /** Cards grow under the focus on a TV (a touch screen has no cursor). */
    var zoom = false

    private val items = mutableListOf<Any>()

    fun size() = items.size
    fun get(index: Int): Any = items[index]

    fun add(item: Any) {
        items.add(item)
        notifyItemInserted(items.lastIndex)
    }

    fun addAll(index: Int, more: List<Any>) {
        items.addAll(index, more)
        notifyItemRangeInserted(index, more.size)
    }

    fun clear() {
        val count = items.size
        items.clear()
        notifyItemRangeRemoved(0, count)
    }

    /** The stock item animator fades the removed card out and slides the rest into its place. */
    fun removeAt(index: Int) {
        items.removeAt(index)
        notifyItemRemoved(index)
    }

    fun replace(index: Int, item: Any) {
        items[index] = item
        notifyItemChanged(index)
    }

    fun notifyArrayItemRangeChanged(start: Int, count: Int) = notifyItemRangeChanged(start, count)

    override fun getItemCount() = items.size

    override fun getItemViewType(position: Int): Int = selector.presenters.indexOf(selector.presenterFor(items[position]))

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val presenter = selector.presenters[viewType]
        val holder = Holder(presenter.onCreateViewHolder(parent), presenter)
        if (zoom) zoomOnFocus(holder.itemView)
        listener?.onCreate(holder)
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.item = items[position]
        holder.presenter.onBindViewHolder(holder.inner, items[position])
        listener?.onBind(holder)
    }

    override fun onViewRecycled(holder: Holder) {
        holder.presenter.onUnbindViewHolder(holder.inner)
        super.onViewRecycled(holder)
    }

    override fun onViewAttachedToWindow(holder: Holder) {
        super.onViewAttachedToWindow(holder)
        listener?.onAttachedToWindow(holder)
    }
}

/**
 * A vertical grid of cards: the focus walks through the views by the arrows, the grid scrolls only as far as the focused card needs.
 * [onSelected] tells which position took the focus, [keyIntercept] sees the keys first (a page leads the arrows out of the grid by hand).
 */
open class CardGridView(context: Context, private val columns: Int, private val gap: Int, private val hGap: Int = gap) : RecyclerView(context) {
    private companion object {
        /** A part of the next row smaller than this is hidden; a bigger one reads as a hint that there is more to scroll. */
        const val MAX_PEEK = 24
    }
    var onSelected: ((Int) -> Unit)? = null
    var keyIntercept: ((KeyEvent) -> Boolean)? = null

    /** On for the pages that fit the screen (settings, recent titles); the catalog lists keep the stock scrolling. */
    var stayWhenShown = false
    private var chosen = 0

    var selectedPosition: Int
        get() = focusedChild?.let { getChildAdapterPosition(it) }?.takeIf { it >= 0 } ?: chosen
        set(value) {
            chosen = value
            scrollToPosition(value)
        }

    init {
        layoutManager = object : GridLayoutManager(context, columns) {
            // RecyclerView asks its layout manager (not its own method) where to scroll for a focused card; the stock amount
            // is kept, only the curve of the move is own (see smoothScrollBy below)
            override fun requestChildRectangleOnScreen(
                parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean,
            ): Boolean {
                if (stayWhenShown && shownWhole(child)) return false
                return super.requestChildRectangleOnScreen(parent, child, rect, immediate, focusedChildVisible)
            }
        }
        itemAnimator = null
        isFocusable = true
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
        // the focused card grows past its cell: the grid itself must not cut it, the padding round the cards is the room
        // for that growth (otherwise the rating plate of the last card of a row is cut on the right)
        clipChildren = false
        // a whole row of cards keeps its views when it leaves the screen: the next row is then re-bound in a few
        // milliseconds instead of being built again, and the move to it is not delayed by that build
        setItemViewCacheSize(columns * 3)
        addOnScrollListener(object : OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState != SCROLL_STATE_IDLE || peekPosted) return
                peekPosted = true
                post { peekPosted = false; hideNextRowPeek() }
            }
        })
        addItemDecoration(object : ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: State) {
                outRect.set(hGap / 2, gap / 2, hGap / 2, gap / 2)
            }
        })
    }

    /**
     * The move to the focused card: a short smooth move with the card's own growth under the focus. The row that is about
     * to come into view is prepared in advance (see [warmRow]): building cards during the move stalls it on a set-top box.
     */
    override fun smoothScrollBy(dx: Int, dy: Int) = smoothScrollBy(dx, dy, SCROLL_CURVE, 180)

    /**
     * A strip of the next row peeking under the last one reads as a line across the screen: when only a small part of it
     * is visible, the grid is moved down by exactly that part (a few pixels, not seen as a move of its own), so the next
     * row starts outside the page.
     */
    private fun hideNextRowPeek() {
        if (childCount == 0) return
        val last = getChildAt(childCount - 1) ?: return
        val peek = height - paddingBottom - last.top
        if (peek in 1..MAX_PEEK) scrollBy(0, -peek)
    }

    private var warmPosted = false
    private var peekPosted = false

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (warmPosted) return
        warmPosted = true
        post {
            warmPosted = false
            if (scrollState == SCROLL_STATE_IDLE) warmRow()
        }
    }

    /**
     * A row of cards is made while the grid stands still: building a card takes about 60 ms on a set-top box, and five of
     * them made in the middle of a move stall its animation for a third of a second. The made views wait in the pool and
     * are only bound when the next row comes.
     */
    private fun warmRow() {
        val a = adapter ?: return
        val count = a.itemCount
        if (count == 0) return
        val pool = recycledViewPool
        for (type in (maxOf(0, count - columns) until count).map { a.getItemViewType(it) }.distinct()) {
            val short = columns - pool.getRecycledViewCount(type)
            if (short <= 0) continue
            pool.setMaxRecycledViews(type, columns * 3)
            repeat(short) { pool.putRecycledView(a.createViewHolder(this, type)) }
        }
    }

    override fun requestChildFocus(child: View, focused: View?) {
        super.requestChildFocus(child, focused)
        val position = getChildAdapterPosition(child)
        if (position >= 0) {
            chosen = position
            onSelected?.invoke(position)
        }
    }

    /**
     * The grid keeps room round its cards (padding for the zoom of the focused one) and is not clipped to it. The stock view
     * brings a focused card inside the padding, so a card standing wholly on the screen, but in that room (the first and the
     * last row), still moved the whole grid a little. A card that is wholly inside the view is left where it is.
     */
    private fun shownWhole(child: View): Boolean {
        // the card itself, without the gap round it. The last row may stand below the grid's own edge (in the page's bottom
        // padding) and still be wholly on the screen: that counts as shown, so the bottom is checked against the screen
        val onScreen = IntArray(2).also { child.getLocationOnScreen(it) }
        return child.top >= -paddingTop && onScreen[1] + child.height <= rootView.height
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (keyIntercept?.invoke(event) == true) return true
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && focusedChild != null) {
            // the next row is not made yet while it is off screen, and the platform search then gives up or jumps away:
            // the grid walks down by itself, and from the last row the focus stays
            val count = adapter?.itemCount ?: 0
            val from = selectedPosition
            val row = from / columns
            if (row < (count - 1) / columns) moveTo(minOf(from + columns, count - 1))
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** Back from the menu or another screen: the focus returns to the card that was chosen last (the first one on a new list). */
    fun focusChosen() {
        val count = adapter?.itemCount ?: 0
        if (count == 0) requestFocus() else moveTo(chosen.coerceIn(0, count - 1))
    }

    /** A new list starts: the first card is the chosen one again. */
    fun resetChosen() {
        chosen = 0
    }

    /** Puts the focus on the card at [position], making it first when it is off screen. */
    private fun moveTo(position: Int) {
        val ready = findViewHolderForAdapterPosition(position)
        if (ready != null) {
            ready.itemView.requestFocus()
            return
        }
        scrollToPosition(position)
        addOnLayoutChangeListener(object : OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                removeOnLayoutChangeListener(this)
                findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
            }
        })
    }
}
