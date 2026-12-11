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

/** The curve of the move to the focused card (see CardGridView.smoothScrollBy). */
private val SCROLL_CURVE = android.view.animation.DecelerateInterpolator()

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
        /** How many frames the focus of a moved-to card may keep coming back: a recycled or mid-bind holder needs a layout first. */
        const val FOCUS_TRIES = 20
    }
    var onSelected: ((Int) -> Unit)? = null
    var keyIntercept: ((KeyEvent) -> Boolean)? = null

    /** On for the pages that fit the screen (settings, recent titles); the catalog lists keep the stock scrolling. */
    var stayWhenShown = false
    /** The header that goes away with the scroll ([scrollHeaderAway]): the first row brings it back. */
    internal var scrollHeader: View? = null
    /** How far the header goes away ([scrollHeaderAway]): the grid finishes hiding it on a move to a lower row. */
    internal var scrollHeaderHidden = 0
    private var chosen = 0
    /** The card the smooth move is going to: a press while it is set waits for that move, or the rows pile up. */
    private var pendingFocus = RecyclerView.NO_POSITION

    var selectedPosition: Int
        get() = pendingFocus.takeIf { it != RecyclerView.NO_POSITION }
            ?: focusedChild?.let { getChildAdapterPosition(it) }?.takeIf { it >= 0 } ?: chosen
        set(value) {
            chosen = value
            pendingFocus = RecyclerView.NO_POSITION
            scrollToPosition(value)
        }

    /** A row correction of the grid ([fitIntoView]) is on its way: a repeated one would restart the same slide halfway. */
    private var correcting = false
    /** The room added under the last row to let the end of the list reach a row line (see [snapRowTop]). */
    private var bottomExtra = 0
    /** The grid's own bottom padding; the extra room is counted from it, so a rebuilt list starts from zero again. */
    private var baseBottom = -1

    /** A rebuilt list (a new query, a reload) drops the room added under its last row: it is counted from its own end. */
    fun resetRowSnap() {
        if (bottomExtra == 0) return
        bottomExtra = 0
        if (baseBottom >= 0) setPadding(paddingLeft, paddingTop, paddingRight, baseBottom)
    }

    /**
     * The last move was an arrow step between rows: the grid lifts the row only as much as the focused card needs,
     * instead of pulling a row that came from below the screen to the top of the page (a whole screen slide reads as a jump).
     */
    private var gentleFit = false

    init {
        layoutManager = object : GridLayoutManager(context, columns) {
            // RecyclerView asks its layout manager (not its own method) where to scroll for a focused card; the stock amount
            // is kept, only the curve of the move is own (see smoothScrollBy below)
            override fun requestChildRectangleOnScreen(
                parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean,
            ): Boolean {
                if (stayWhenShown && shownWhole(child)) return false
                // a card already wholly on the screen needs no move. The stock method pulls the row down to the grid's top
                // padding (the place of the page header), so a side step after a vertical move slid the whole list by the
                // header's height under the cursor; the row must stay where the vertical move left it
                if (shownOnScreen(child)) return false
                // a page with a header that goes away fits the card itself, in one move together with the header and the
                // row border (CardGridView.fitIntoView); a stock move of its own would restart the slide halfway
                if (!immediate && scrollHeader != null) return true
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
                if (newState != SCROLL_STATE_IDLE) return
                correcting = false
                // the smooth move to the next row has ended: the card it was going to takes the focus
                if (pendingFocus != RecyclerView.NO_POSITION) {
                    focusPending()
                    return
                }
                if (peekPosted) return
                peekPosted = true
                post { peekPosted = false; hideNextRowPeek(); snapRowTop() }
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
        // a hidden page (the menu is open) keeps its place: nothing is moved under the owner's back
        if (!isShown) return
        if (childCount == 0) return
        val manager = layoutManager ?: return
        val last = getChildAt(childCount - 1) ?: return
        // the card's own top edge: the cell's lower gap is empty, and hiding its few pixels at the bottom edge would only
        // push the whole list down for nothing (and pull a sliver of the header back over the top edge)
        val peek = height - paddingBottom - last.top
        if (peek !in 1..MAX_PEEK) return
        // hiding the next strip moves the rows down: the row above must not come into view over the first whole row
        val firstWhole = firstWholeRowPosition()
        if (firstWhole != RecyclerView.NO_POSITION) {
            val above = manager.findViewByPosition(firstWhole - columns)
            if (above != null && manager.getDecoratedBottom(above) + peek > 0) return
        }
        scrollBy(0, -peek)
    }

    /** The strip of the next row is hidden once the page is shown again: a hidden page kept its place untouched. */
    fun settleAfterShow() {
        post { hideNextRowPeek(); snapRowTop() }
    }

    /**
     * A stop between rows leaves the lower edge of the row above over the first whole row: a narrow line at the top edge.
     * The grid snaps to the row border, so the page opens on a whole card, and the room goes under the last row instead.
     */
    private fun snapRowTop() {
        if (!isShown || childCount == 0 || scrollState != SCROLL_STATE_IDLE) return
        val manager = layoutManager ?: return
        // A page with a header that goes away: a stop below the top leaves no cut row at the top edge. The header
        // hides completely and the rows stand on the page's top line, so two whole rows fit and no card of the row
        // above shows over the first one (a strip or a corner of it). The row nearest to that line is taken.
        if (scrollHeader != null && scrollHeaderHidden > 0) {
            // the line the whole rows stand on once the header is gone: the grid's own top padding
            val gridTop = paddingTop - scrollHeaderHidden
            val first = manager.findViewByPosition(0)
            // at the very top the header is shown and the first row stands under it: nothing to snap
            if (first == null || manager.getDecoratedTop(first) < paddingTop - 1) {
                // the nearest row line to the page's top line. At the end of the loaded cards the line is a few pixels
                // out of reach: the list must not step back a whole row, or every swipe down would return to the row
                // above instead of opening the next one
                var bestShift = 0
                var bestDiff = Int.MAX_VALUE
                for (i in 0 until childCount) {
                    val child = getChildAt(i) ?: continue
                    val position = getChildAdapterPosition(child)
                    if (position < 0 || position % columns != 0) continue
                    val shift = manager.getDecoratedTop(child) - gridTop
                    val diff = kotlin.math.abs(shift)
                    if (diff < bestDiff) {
                        bestDiff = diff
                        bestShift = shift
                    }
                }
                if (bestDiff == Int.MAX_VALUE || bestShift == 0) return
                if (bestShift > 0 && !canScrollVertically(1)) {
                    // the last line is a few pixels out of reach: give the list that room (a part of the grid's bottom
                    // padding) and reach it, instead of stepping back a whole row or leaving a strip of the row above.
                    // The room is small and capped, so the bottom edge of the page does not open a visible gap.
                    val cap = (32 * context.uiScale()).toInt()
                    if (bottomExtra + bestShift <= cap) {
                        if (baseBottom < 0) baseBottom = paddingBottom
                        bottomExtra += bestShift
                        setPadding(paddingLeft, paddingTop, paddingRight, baseBottom + bottomExtra)
                        post { if (scrollState == SCROLL_STATE_IDLE) smoothScrollBy(0, bestShift) }
                    }
                    return
                }
                if (bestShift < 0 && !canScrollVertically(-1)) return
                smoothScrollBy(0, bestShift)
                return
            }
        }
        val firstWhole = firstWholeRowPosition()
        if (firstWhole == RecyclerView.NO_POSITION) return
        // the row above is not on the screen: there is no strip to take away
        val above = manager.findViewByPosition(firstWhole - columns) ?: return
        // the card's own edge, not the cell's: the cell's lower gap is empty and its few pixels at the top edge are not seen
        val strip = above.bottom
        if (strip !in 1..MAX_PEEK) return
        // a smooth correction, not an instant jump: on a row change the eye reads one move, not a move and a twitch
        smoothScrollBy(0, strip)
    }

    /** The adapter position of the first row standing whole on the screen (the cells' edges, as the stock layout). */
    private fun firstWholeRowPosition(): Int {
        val manager = layoutManager ?: return RecyclerView.NO_POSITION
        for (i in 0 until childCount) {
            val child = getChildAt(i) ?: continue
            val position = getChildAdapterPosition(child)
            if (position == RecyclerView.NO_POSITION || position % columns != 0) continue
            if (manager.getDecoratedTop(child) >= 0) return position
        }
        return RecyclerView.NO_POSITION
    }

    /**
     * The accent glow round the focused card. The system shadow of the elevation is black and is not seen on the dark
     * page, so the glow is drawn by the grid itself: three thin accent rings just outside the card (the card cuts its own
     * drawing by its outline, so it cannot draw them itself).
     */
    private val glowPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
    }

    // counted once: the scale and the accent are asked for on every frame of a move, and uiScale() reads the settings
    private val glowStep = (3 * context.uiScale()).coerceAtLeast(2f)
    private val glowRgb = FOCUS_FILL and 0x00FFFFFF
    private val glowCardRadius = TITLE_CARD_RADIUS * CARD_SCALE * context.uiScale()

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        super.dispatchDraw(canvas)
        val child = focusedChild ?: return
        // only the film cards wear the glow: a tile is already filled with the accent under the focus (textTilePlate)
        if (child !is TitleCard) return
        glowPaint.strokeWidth = glowStep
        // from the outer ring in: the farther from the card, the weaker the accent
        for (ring in 3 downTo 1) {
            val grow = (ring - 0.5f) * glowStep
            glowPaint.color = glowRgb or ((0x14 + (3 - ring) * 0x12) shl 24)
            val radius = glowCardRadius + grow
            canvas.drawRoundRect(
                child.left - grow, child.top - grow, child.right + grow, child.bottom + grow,
                radius, radius, glowPaint,
            )
        }
    }

    /**
     * The frame and the glow are drawn over the neighbours, so a change of the focus outside the grid (the menu, a button
     * above) must repaint the grid too: otherwise the halo of the last card stays on the screen after the focus left it.
     */
    private val focusWatcher = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { _, _ -> invalidate() }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnGlobalFocusChangeListener(focusWatcher)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnGlobalFocusChangeListener(focusWatcher)
        // a screen change in the middle of a smooth move leaves no card that could take the focus
        pendingFocus = RecyclerView.NO_POSITION
        super.onDetachedFromWindow()
    }

    private var warmPosted = false
    private var peekPosted = false

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (warmPosted) return
        warmPosted = true
        post {
            warmPosted = false
            if (scrollState == SCROLL_STATE_IDLE) {
                warmRow()
                snapRowTop()
            }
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
        val position = getChildAdapterPosition(child)
        // during smooth scroll the platform may hand focus back to a card of the previous row;
        // block it so only the target card (set by focusPending) can take the focus
        if (pendingFocus != RecyclerView.NO_POSITION && position >= 0 && position != pendingFocus) return
        super.requestChildFocus(child, focused)
        if (position >= 0) {
            chosen = position
            onSelected?.invoke(position)
        }
        // the frame and the glow are drawn over the neighbours: the whole grid is repainted on a change of the focus card,
        // otherwise the halo of the card that just lost the focus stays on the edge of its neighbour
        invalidate()
        // the page returns to its top when the focus is back on the first row, and hides its header below: both parts of
        // the same move are counted in fitIntoView, so a row change is one slide, not a slide and a correction after it
        fitIntoView(child)
    }

    /**
     * The focused card is always shown whole: the stock scroll stops at the cell's edge, so a card of the last visible row
     * had its lower line cut by the screen edge. The few pixels left over are moved under the cursor as a part of the same
     * move, not as a separate jump.
     */
    private fun fitIntoView(child: View) {
        if (child.parent !== this) return
        post {
            if (child.parent !== this || !child.hasFocus()) return@post
            // a correction that is already on its way ends on the same row border: a second smooth move would restart the
            // slide in the middle and read as a twitch. A stock move of the list (a row brought in by smoothScrollToPosition)
            // is finished by this correction, so only our own move is waited for
            if (correcting && scrollState != SCROLL_STATE_IDLE) return@post
            // the edge of the cell, not of the card: the half-gap decoration is a part of the row, and the stock layout
            // puts rows on the screen by this line. Comparing the raw card here left the list 4 px off the stock line,
            // and the next focus move (left or right) pulled it back
            val manager = layoutManager ?: return@post
            val position = getChildAdapterPosition(child)
            val top = manager.getDecoratedTop(child)
            val bottom = manager.getDecoratedBottom(child)
            val limit = height - paddingBottom
            var shift = when {
                top < 0 -> top
                bottom > limit -> bottom - limit
                else -> 0
            }
            val first = if (scrollHeader != null) manager.findViewByPosition(0) else null
            if (first != null && position >= 0) {
                // the page header goes away with the scroll:
                if (position < columns) {
                    // back on the first row the page returns to its top, the header is shown again. The list's own offset
                    // counts the header padding and the card's margins, so the rows land exactly where a new page has them;
                    // a sum of the decorated edges stops a few pixels above that place
                    shift = minOf(shift, -computeVerticalScrollOffset())
                } else {
                    // a move to a row below the first finishes its hiding, so the cut line of a half-hidden header does not
                    // stay at the top edge above the rows; a header that was fully shown hides whole, or its lower edge
                    // would be cut by the page's top
                    val offset = paddingTop - manager.getDecoratedTop(first)
                    val headerShift = if (scrollHeaderHidden > 0 && offset < scrollHeaderHidden) scrollHeaderHidden - offset else 0
                    // the previously focused row: the step to the next row keeps it on the screen
                    val above = manager.findViewByPosition(position - position % columns - columns)
                    if (gentleFit && above != null && above.top < height) {
                        // the usual step to the next row: the pair of rows stands at the page's top with one row gap
                        // between them (the previous row whole above, the focused one whole under it), so the page moves
                        // by the row that was already there and a page that already stands so is not moved at all
                        val rowGap = child.top - above.bottom
                        shift = maxOf(shift, headerShift, above.top - rowGap)
                    } else {
                        shift += headerShift
                        // a row from off screen is pulled to the top: the same move takes the row above wholly off the
                        // edge, so the two rows still fit and a separate snap after the move is not read as a second twitch
                        if (shift > 0 && above != null) shift = maxOf(shift, above.bottom)
                    }
                }
            }
            if (shift != 0) {
                correcting = true
                smoothScrollBy(0, shift)
            } else snapRowTop()
        }
    }

    /**
     * The grid keeps room round its cards (padding for the zoom of the focused one) and is not clipped to it. The stock view
     * brings a focused card inside the padding, so a card standing wholly on the screen, but in that room (the first and the
     * last row), still moved the whole grid a little. A card that is wholly inside the view is left where it is.
     */
    /**
     * The card is wholly inside the viewport (the cell edges, the header padding is not counted): a focus change to it
     * must not scroll the grid. The stock move would line it up with the top padding, moving the list on a side step.
     */
    private fun shownOnScreen(child: View): Boolean {
        if (child.parent !== this) return false
        val manager = layoutManager ?: return false
        val top = manager.getDecoratedTop(child)
        val bottom = manager.getDecoratedBottom(child)
        return top >= 0 && bottom <= height
    }

    private fun shownWhole(child: View): Boolean {
        // the card itself, without the gap round it. The last row may stand below the grid's own edge (in the page's bottom
        // padding) and still be wholly on the screen: that counts as shown, so the bottom is checked against the screen.
        // The edge of the cell is compared, as the stock layout does, or a row a half-gap past that edge would be taken
        // for shown and then pulled by the first focus move
        val manager = layoutManager
        val top = manager?.getDecoratedTop(child) ?: child.top
        val bottom = manager?.getDecoratedBottom(child) ?: child.bottom
        val onScreen = IntArray(2).also { child.getLocationOnScreen(it) }
        return top >= -paddingTop && onScreen[1] + child.height + (bottom - child.bottom) <= rootView.height
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (keyIntercept?.invoke(event) == true) return true
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && hasFocus()) {
            // the next row is not made yet while it is off screen, and the platform search then gives up or jumps away:
            // the grid walks down by itself, and from the last row the focus stays. The check is on the grid's own
            // focus, not on the focused card: a row change recycles the card that had the focus, and for a moment no
            // child holds it; the platform then moved the cursor sideways along the same row instead of down
            // a move still on its way answers the previous press: counting from its target would add a row per repeat
            // and the grid would fly over several rows at once, so that move lands before the next step is taken
            if (pendingFocus != RecyclerView.NO_POSITION) return true
            val count = adapter?.itemCount ?: 0
            val from = selectedPosition
            val row = from / columns
            if (row < (count - 1) / columns) moveTo(minOf(from + columns, count - 1), smooth = true, liftOnly = true)
            return true
        }
        // up walks by hand, one row at a time, like down: the row above is often not made yet (or is recycled in the
        // middle of the platform's own scroll), and the platform search then scrolls the grid to the hidden header's
        // padding without moving the focus, leaving a half row at the top and the old card under the cursor
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_UP && hasFocus()) {
            // a move down still on its way (or the slide it left is settling) is dropped before the row above is picked
            if (pendingFocus != RecyclerView.NO_POSITION || scrollState == SCROLL_STATE_SETTLING) {
                pendingFocus = RecyclerView.NO_POSITION
                stopScroll()
            }
            val from = selectedPosition
            if (from >= columns) {
                // the same gentle lift as down: a step up must not pull the page to its top
                moveTo(from - columns, smooth = true, liftOnly = true)
                return true
            }
        }
        // a side key while a row move is still on its way (or its slide is settling): the leftover move reads as the list
        // drifting on past the one step the key asked for; the move is dropped, the side step is the only one that runs
        if (event.action == KeyEvent.ACTION_DOWN && hasFocus() &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) &&
            (pendingFocus != RecyclerView.NO_POSITION || scrollState == SCROLL_STATE_SETTLING)
        ) {
            pendingFocus = RecyclerView.NO_POSITION
            stopScroll()
        }
        return super.dispatchKeyEvent(event)
    }

    /** Back from the menu or another screen: the focus returns to the card that was chosen last (the first one on a new list). */
    fun focusChosen() {
        // a smooth move still on its way is dropped: the focus goes to the card chosen last
        if (pendingFocus != RecyclerView.NO_POSITION) stopScroll()
        pendingFocus = RecyclerView.NO_POSITION
        val count = adapter?.itemCount ?: 0
        if (count == 0) requestFocus() else moveTo(chosen.coerceIn(0, count - 1))
    }

    /** A new list starts: the first card is the chosen one again. */
    fun resetChosen() {
        chosen = 0
        pendingFocus = RecyclerView.NO_POSITION
    }

    /**
     * Puts the focus on the card at [position]. A row that is already attached is focused where it stands; a row off screen
     * is brought in smoothly by the arrow keys (a jump of a whole page was read as a twitch), while a restore after a
     * screen change goes there at once.
     */
    private fun moveTo(position: Int, smooth: Boolean = false, liftOnly: Boolean = false) {
        val ready = findViewHolderForAdapterPosition(position)
        // an arrow step always uses the gentle fit: a row not attached yet is brought in at the bottom edge, and
        // pulling it to the top of the page slides a whole screen of rows on one press
        gentleFit = liftOnly
        if (ready != null && ready.itemView.isAttachedToWindow) {
            // a quick second press found the next row already on its way: its card takes the focus, the old target is dropped
            if (pendingFocus != RecyclerView.NO_POSITION) {
                pendingFocus = RecyclerView.NO_POSITION
                stopScroll()
            }
            focusWhenReady(position)
            return
        }
        if (smooth) {
            pendingFocus = position
            smoothScrollToPosition(position)
            return
        }
        scrollToPosition(position)
        focusWhenReady(position)
    }

    /**
     * Puts the focus on the card at [position], now or over the next frames. Right after a move the holder can be
     * recycled or still mid-bind (the pages arrive under the cursor and the row is being rebuilt), and a request that
     * failed there used to leave the list with no card holding the focus: OK pressed then did nothing. The try repeats
     * until the card can really take the focus, so the card under the cursor always answers.
     */
    private fun focusWhenReady(position: Int, tries: Int = 0) {
        if (position !in 0 until (adapter?.itemCount ?: 0)) return
        val holder = findViewHolderForAdapterPosition(position)
        if (holder != null && holder.itemView.isAttachedToWindow && holder.itemView.requestFocus()) return
        // the owner may have gone to the menu or a button meanwhile: the focus is not pulled back from there
        if (tries >= FOCUS_TRIES || !isAttachedToWindow || !hasFocus()) return
        postOnAnimation { if (isAttachedToWindow) focusWhenReady(position, tries + 1) }
    }

    /** The smooth move has stopped: the row that was its target holds the focus now. */
    private fun focusPending() {
        val position = pendingFocus
        pendingFocus = RecyclerView.NO_POSITION
        // the owner may have left the grid and gone to a button or the menu during the move: the focus stays there
        if (!hasFocus()) {
            stopScroll()
            return
        }
        val holder = findViewHolderForAdapterPosition(position)
        if (holder != null && holder.itemView.isAttachedToWindow) {
            focusWhenReady(position)
            return
        }
        // the row did not get attached by the smooth move: put it on screen and focus it as before
        scrollToPosition(position)
        focusWhenReady(position)
    }
}
