package ru.lazytv

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The height of a title card is fixed (poster + the plate under it), and the skeleton and the "show all" tile take the same:
 * a row is as tall as its tallest card, so a tile or a card that is a few pixels taller makes the rows below jump while it scrolls in and out.
 */
const val TITLE_POSTER_HEIGHT = 360f
const val TITLE_INFO_HEIGHT = 100f
/** Corner of the card, the skeleton and the "show all" tile: the same rounding everywhere. */
const val TITLE_CARD_RADIUS = 12f
/** The small radius: buttons, chips, thin bars, skeletons, small plates over a picture (the only other corner size besides [TITLE_CARD_RADIUS]). */
const val SMALL_RADIUS = 6f
/**
 * Text size and inner padding of the small marks over a TV poster (rating, series, cinema, bookmark) in design units:
 * one look for all of them, the card scale is applied at the call site (docs/design-system.md).
 */
const val MARK_TEXT_SIZE = 18f
const val MARK_PAD_H = 12f
const val MARK_PAD_V = 8f
/**
 * Scale of the whole card (poster, plate, text and the cell): 0.74 gives six cards a row and keeps two rows on a 16:9 TV
 * screen with room for the focus glow. At 0.82 the pair was taller than the screen, and the move to the lower row cut
 * the upper one at the top edge.
 */
const val CARD_SCALE = 0.74f

/** Card scale for a phone grid of [columns] columns: the card (240 units wide) fills its cell of the 480-unit screen, so nothing is clipped at the right. */
fun mobileCardScale(columns: Int) = ((480f - 32f) / columns - 6f) / 240f

/**
 * The mark of a series: a dark plate with the TV icon, as tall as the rating plate beside it. The icon size and the
 * corner come from the caller, so the TV card and the phone card keep their own scale (docs/design-system.md).
 */
fun styleSeriesMark(view: ImageView, plateHeight: Int, iconPx: Int, cornerPx: Float) {
    view.setImageDrawable(PathDrawable(MenuIcons.TV).apply {
        setColorFilter(Color.WHITE, android.graphics.PorterDuff.Mode.SRC_IN)
    })
    // the plate is as tall as the rating plate, so the two marks stand evenly
    val pad = ((plateHeight - iconPx) / 2).coerceAtLeast(0)
    view.setPadding(pad, pad, pad, pad)
    view.background = GradientDrawable().apply {
        cornerRadius = cornerPx
        setColor(OVERLAY_DENSE)
    }
    view.visibility = View.GONE
}

/** Stand-in for a card of a row that is still loading: it keeps the row's height, so nothing jumps when the real cards come. */
object SkeletonCard

/** Grey card of the size of [TitleCard] with a light band running over it (shimmer); it takes no focus. */
class SkeletonCardView(context: Context, scale: Float, posterHeight: Float = TITLE_POSTER_HEIGHT, infoHeight: Float = TITLE_INFO_HEIGHT) : LinearLayout(context) {
    /** 0..1: where the band is on its way from the left edge to the right one. */
    private var phase = 0f
    private val sweep = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1400
        repeatCount = android.animation.ValueAnimator.INFINITE
        interpolator = android.view.animation.LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }
    private val bandPaint = android.graphics.Paint()

    init {
        orientation = VERTICAL
        isFocusable = false
        layoutParams = LayoutParams((240 * scale).toInt(), LayoutParams.WRAP_CONTENT).apply {
            rightMargin = (17 * scale).toInt()
            topMargin = (8 * scale).toInt()
            bottomMargin = (8 * scale).toInt()
        }
        background = GradientDrawable().apply {
            setColor(PLATE_FILL)
            cornerRadius = TITLE_CARD_RADIUS * scale
        }
        // the same heights as the poster and the text plate of a real card
        addView(View(context), LayoutParams(-1, (posterHeight * scale).toInt()))
        addView(View(context).apply { setBackgroundColor(PLATE_FILL) }, LayoutParams(-1, (infoHeight * scale).toInt()))
        // the band must not stick out of the rounded corners
        clipToOutline = true
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        super.dispatchDraw(canvas)
        drawSkeletonBand(canvas, bandPaint, width, height, phase)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        sweep.start()
    }

    override fun onDetachedFromWindow() {
        sweep.cancel()
        super.onDetachedFromWindow()
    }
}

/** The running light band of a skeleton: one look for a card and for a backdrop, only the size differs. */
private fun drawSkeletonBand(
    canvas: android.graphics.Canvas, paint: android.graphics.Paint, width: Int, height: Int, phase: Float,
) {
    if (width <= 0 || height <= 0) return
    val band = width * 0.6f
    val left = -band + (width + band) * phase
    paint.shader = android.graphics.LinearGradient(
        left, 0f, left + band, 0f,
        intArrayOf(0x00FFFFFF, 0x26FFFFFF, 0x00FFFFFF), null, android.graphics.Shader.TileMode.CLAMP,
    )
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
}

/**
 * The grey plate with the same running band as a skeleton card: it fills the place of a picture that is still on the
 * way (the film's backdrop on the card screen). The caller shows it after a short delay, so a cached picture never
 * flashes it, and hides it on the error as well: the plain stub is the error state, not an endless loader.
 */
class SkeletonBackdrop(context: Context) : View(context) {
    private var phase = 0f
    private val sweep = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1400
        repeatCount = android.animation.ValueAnimator.INFINITE
        interpolator = android.view.animation.LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }
    private val bandPaint = android.graphics.Paint()

    init {
        background = GradientDrawable().apply { setColor(PLATE_FILL) }
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        super.dispatchDraw(canvas)
        drawSkeletonBand(canvas, bandPaint, width, height, phase)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        sweep.start()
    }

    override fun onDetachedFromWindow() {
        sweep.cancel()
        super.onDetachedFromWindow()
    }
}

/**
 * Card of a title in a list: the poster, then the name, and under it the year with the rating on the right.
 * The rating is no bigger than the year — the poster stays the main thing on the screen.
 */
class TitleCard(context: Context, private val scale: Float) : LinearLayout(context) {
    private fun px(value: Float) = (value * scale).toInt()

    val poster = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        // a title without a poster shows the dark surface, not a hole that looks like a failed load; the plate is dropped
        // as soon as a real picture is on the view (showPoster), so a loaded poster costs no fill under itself
        setBackgroundColor(PLATE_FILL)
    }

    /** Shown over the poster while it loads (only when the poster is not in the cache, so a cached one never flashes it). */
    private val posterSpinner = Spinner(context, px(SPINNER_CARD.toFloat())).apply {
        visibility = View.GONE
        isFocusable = false
        isClickable = false
    }

    /** Cancels pending poster load if the card is recycled or unbound. */
    fun cancelPoster() {
        poster.cancelPosterLoad(posterSpinner)
    }

    /** Shows the poster. */
    fun showPoster(path: String?) {
        cancelPoster()
        if (path.isNullOrEmpty()) {
            plate(true)
            poster.showPoster(null)
            return
        }
        val url = "https://image.tmdb.org/t/p/w500$path"
        if (poster.getTag(R.id.tag_poster_url) == url && poster.drawable != null) {
            plate(false)
            return
        }
        // the dark surface is here while the picture loads: a card must not flash a hole. Once the picture is on the
        // view (TMDB posters are opaque JPEGs) the fill under it is only wasted work on every frame.
        plate(true)
        poster.showPoster(path, posterSpinner) { loaded -> plate(!loaded) }
    }

    /** The plate behind the poster, drawn only while there is no picture to cover it. */
    private fun plate(on: Boolean) {
        poster.setBackgroundColor(if (on) PLATE_FILL else Color.TRANSPARENT)
    }

    // The plate of the whole card. A normal card needs none: the poster and the info plate cover it completely, so the
    // fill would be painted under them on every frame for nothing. A watched card is drawn at 0.3 alpha, its children
    // let the page through and the card would read darker than before, so only that state gets the fill back.
    private val cardPlate = GradientDrawable().apply {
        setColor(PLATE_FILL)
        cornerRadius = px(TITLE_CARD_RADIUS).toFloat()
    }

    /** The "watched" mark in the corner of the poster: a bright tick on a dark disc, it is never dimmed. */
    private val badge = ImageView(context).apply {
        setImageDrawable(PathDrawable(MenuIcons.CHECK).apply {
            setColorFilter(Color.WHITE, android.graphics.PorterDuff.Mode.SRC_IN)
        })
        setPadding(px(4f), px(4f), px(4f), px(4f))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(OVERLAY_DENSE)
        }
        visibility = View.GONE
    }

    /** The one source of the sizes of the marks over the poster: the text, the inner padding and the height they share. */
    private val markTextSize = MARK_TEXT_SIZE * scale
    private val markPadH = px(MARK_PAD_H)
    private val markPadV = px(MARK_PAD_V)
    /** The height of the rating plate: the bookmark and the series mark beside it are as tall (docs/design-system.md). */
    private val ratingPlateHeight = RatingBadge.plateHeight(context, markTextSize, markPadH, markPadV)

    /** The bookmark in the lower left corner of the poster: the title is saved in the favorites. The plate of the rating, with the icon instead of the text. */
    private val fav = TextView(context).apply {
        RatingBadge.style(this, markTextSize, markPadH, markPadV)
        height = ratingPlateHeight
        gravity = Gravity.CENTER_VERTICAL
        // the icon is as tall as the rating text, so the plate has the height of the rating plate
        val icon = PathDrawable(MenuIcons.BOOKMARK).apply {
            setColorFilter(Color.WHITE, android.graphics.PorterDuff.Mode.SRC_IN)
            setBounds(0, 0, markTextSize.toInt(), markTextSize.toInt())
        }
        setCompoundDrawables(icon, null, null, null)
        visibility = View.GONE
    }

    private fun applyMarks() {
        val title = shown ?: return
        fav.visibility = if (title.torrentKey.isNotEmpty() || Favorites.contains(context, title)) View.VISIBLE else View.GONE
    }

    /** "В КИНО" over the top left corner of the poster of a film that is in the cinemas now (not dimmed with the poster). */
    private val cinema = Cinema.label(context) { px(it) }

    /** The mark of a card chosen for deletion (edit mode of the history): a teal veil and a big tick. */
    private val pick = android.widget.FrameLayout(context).apply {
        setBackgroundColor((cursorFill(context) and 0x00FFFFFF) or OVERLAY_LIGHT)
        visibility = View.GONE
        // a square of its own: the icon is drawn by width, a stretched view would cut it
        addView(ImageView(context).apply {
            setImageDrawable(PathDrawable(MenuIcons.CHECK).apply {
                setColorFilter(cursorText(context), android.graphics.PorterDuff.Mode.SRC_IN)
            })
        }, android.widget.FrameLayout.LayoutParams(px(72f), px(72f), Gravity.CENTER))
    }

    fun setPicked(on: Boolean) {
        pick.visibility = if (on) View.VISIBLE else View.GONE
    }

    // the plate under the poster holds the name (the main line), the genre and, as a footer, the year with the runtime
    private val name = TextView(context).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f * scale)
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    /** "2008, 2 ч 32 мин": the last line of the plate under the poster, white; off the poster, so it never fights with the picture. */
    private val year = TextView(context).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 17f * scale)
        maxLines = 1
        includeFontPadding = false
    }

    private val genre = TextView(context).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 18f * scale)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private var year0 = ""
    private var runtime0 = 0
    /** Id of the title the card shows now: a late runtime answer for a recycled card is dropped. */
    var shownId = -1L
        private set
    /** Pending runtime fetch for this card, cancelled when the card scrolls off screen or is rebound. */
    var runtimeTask: java.util.concurrent.Future<*>? = null

    /** The rating plate in the lower right corner of the poster (the same look as everywhere); hidden when TMDB has no rating. */
    private val rating = TextView(context).apply {
        RatingBadge.style(this, markTextSize, markPadH, markPadV)
        visibility = View.GONE
    }

    /**
     * The mark of a series: a small dark plate with the TV icon left of the rating. An element of its own, not a part of
     * [RatingBadge]: the rating keeps its text and colour (docs/design-system.md).
     */
    private val series = ImageView(context).apply {
        // the icon is 22 units; the plate itself is as tall as the rating plate, so the two marks stand evenly
        styleSeriesMark(this, ratingPlateHeight, px(22f), px(SMALL_RADIUS).toFloat())
    }

    /** The series mark and the rating stand side by side with the gap of the design; the pair keeps the rating's place in the corner. */
    private val ratingRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = false
        addView(series, LayoutParams(ratingPlateHeight, ratingPlateHeight))
        addView(rating, LayoutParams(-2, -2).apply { leftMargin = px(4f) })
    }

    private val info = LinearLayout(context).apply {
        orientation = VERTICAL
        // the same quiet plate the rows use, so the title and the year read on any poster
        setBackgroundColor(PLATE_FILL)
        setPadding(px(16f), px(12f), px(16f), px(10f))
        addView(name, LayoutParams(-1, -2))
        addView(genre, LayoutParams(-1, -2).apply { topMargin = px(5f) })
        addView(year, LayoutParams(-1, -2).apply { topMargin = px(5f) })
    }

    init {
        orientation = VERTICAL
        isFocusable = true
        isFocusableInTouchMode = true
        // the gap goes on the right: the first card then starts exactly under the row caption
        // small vertical room for the focus glow, so the rows stay close together
        layoutParams = LayoutParams(px(240f), LayoutParams.WRAP_CONTENT).apply {
            rightMargin = px(17f)
            topMargin = px(8f)
            bottomMargin = px(8f)
        }
        addView(android.widget.FrameLayout(context).apply {
            addView(poster, android.widget.FrameLayout.LayoutParams(-1, -1))
            addView(posterSpinner, android.widget.FrameLayout.LayoutParams(px(36f), px(36f), Gravity.CENTER))
            addView(pick, android.widget.FrameLayout.LayoutParams(-1, -1))
            addView(badge, android.widget.FrameLayout.LayoutParams(px(36f), px(36f), Gravity.END or Gravity.TOP).apply {
                topMargin = px(10f)
                rightMargin = px(10f)
            })
            addView(fav, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.BOTTOM).apply {
                bottomMargin = px(10f)
                leftMargin = px(10f)
            })
            addView(ratingRow, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply {
                bottomMargin = px(10f)
                rightMargin = px(10f)
            })
            addView(cinema, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.TOP).apply {
                topMargin = px(10f)
                leftMargin = px(10f)
            })
        }, LayoutParams(-1, px(TITLE_POSTER_HEIGHT)))
        addView(info, LayoutParams(-1, px(TITLE_INFO_HEIGHT)))
        // the card's rounded shape: it is what the poster and the plate are clipped by. A filled plate would be painted
        // over by both of them (they cover the whole card) and cost one more draw op per card on every frame, so only
        // the outline is set, not a background. The focus frame and its glow are drawn by hand (dispatchDraw, the grid).
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                if (view.width <= 0 || view.height <= 0) return
                outline.setRoundRect(0, 0, view.width, view.height, px(TITLE_CARD_RADIUS).toFloat())
            }
        }
        clipToOutline = true
    }

    // the focused card is marked with an accent frame and a shadow, it does not grow: growing made the text blurry and
    // pushed the rows around
    private val framePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = px(4f).toFloat()
        color = cursorFill(context)
    }

    /** The frame goes over the poster and the plate, so it reads as one mark of the focused card (docs/design-system.md). */
    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        super.dispatchDraw(canvas)
        if (!isFocused) return
        val inset = framePaint.strokeWidth / 2f
        // the inner curve of the card's outline: the frame's outer edge then follows the card's own rounded corner
        val radius = (px(TITLE_CARD_RADIUS) - inset).coerceAtLeast(0f)
        canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, framePaint)
    }

    private var watched = false

    /** Called when the card gets the focus; the list uses it to warm up the card screen of this title. */
    var onFocused: (() -> Unit)? = null

    private fun restAlpha() = if (watched) 0.3f else 1f

    // a watched card is just as dim under the cursor as at rest: the accent frame is what shows the focus
    private fun focusAlpha() = restAlpha()

    // the poster and the text plate are dimmed, the card itself and the tick badge are not
    private fun dim(value: Float, animated: Boolean) {
        for (part in listOf<View>(poster, info, ratingRow)) {
            if (animated) part.animate().alpha(value).setDuration(150).start() else part.alpha = value
        }
    }

    // the focused card is marked with the accent frame and the glow round it (drawn by the grid), see dispatchDraw
    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (gainFocus) { onFocused?.invoke(); applyMarks() }
        dim(if (gainFocus) focusAlpha() else restAlpha(), true)
        invalidate()
    }

    private var shown: Title? = null

    /** Long press on OK: the watched mark of the shown title is switched, the card redraws at once. */
    fun toggleWatched(): Boolean? {
        val title = shown ?: return null
        val now = !Watched.has(context, title)
        Watched.set(context, title, now)
        applyWatched(title)
        return now
    }

    private fun applyWatched(title: Title) {
        watched = Watched.has(context, title)
        // the dimmed card keeps the plate behind it, so its 0.3 alpha mixes with the same surface as before
        background = if (watched) cardPlate else null
        dim(if (isFocused) focusAlpha() else restAlpha(), false)
        badge.visibility = if (watched) View.VISIBLE else View.GONE
    }

    fun bind(title: Title) {
        if (shownId != title.id) {
            cancelPoster()
            poster.setImageDrawable(null)
            poster.setTag(R.id.tag_poster_url, null)
        }
        name.text = title.name
        shownId = title.id
        shown = title
        applyWatched(title)
        applyMarks()
        val mark = Cinema.caption(title)
        cinema.text = mark.orEmpty()
        cinema.visibility = if (mark != null) View.VISIBLE else View.GONE
        year0 = title.year
        runtime0 = 0
        genre.text = title.genre
        // the line keeps its place while empty: a saved record gets the genre a moment later and the year below must not jump
        genre.visibility = if (title.genre.isEmpty()) View.INVISIBLE else View.VISIBLE
        showYear()
        val ratingLabel = RatingBadge.label(title.rating)
        rating.text = ratingLabel
        rating.visibility = if (ratingLabel != null) View.VISIBLE else View.GONE
        series.visibility = if (title.tv) View.VISIBLE else View.GONE
    }

    /** The list answer has no runtime: it arrives later from the card details and is added to the year line. */
    fun setRuntime(id: Long, minutes: Int) {
        if (id != shownId || minutes <= 0) return
        runtime0 = minutes
        showYear()
    }

    /** A saved record (the history, the bookmarks) keeps no genre: the card details bring it a moment later. */
    fun setGenre(id: Long, value: String) {
        if (id != shownId || value.isEmpty()) return
        genre.text = value
        genre.visibility = View.VISIBLE
    }

    private fun showYear() {
        year.text = listOf(year0, formatRuntime(runtime0)).filter { it.isNotEmpty() }.joinToString(", ")
    }
}

/** "2 ч 32 мин" reads faster than "152 мин"; empty when the runtime is unknown. */
/** "2026-12-16" as "16 декабря 2026"; empty when TMDB gave no full date. */
fun formatReleaseDate(date: String): String = runCatching {
    val parsed = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(date) ?: return@runCatching ""
    java.text.SimpleDateFormat("d MMMM yyyy", java.util.Locale("ru")).format(parsed)
}.getOrDefault("")

fun formatRuntime(minutes: Int): String = when {
    minutes <= 0 -> ""
    minutes < 60 -> "$minutes мин"
    minutes % 60 == 0 -> "${minutes / 60} ч"
    else -> "${minutes / 60} ч ${minutes % 60} мин"
}
/**
 * Room around a grid of cards (design units): the accent frame and its glow of the focused card go into it, and the grid
 * cuts what goes past it. The card does not grow any more, so the room is only what the frame and the glow need.
 */
internal const val GRID_EDGE_SIDE = 12
/** The grid's top padding: room for the glow of the focused card of the first row. */
private const val GRID_EDGE_TOP = 10
/** The grid's bottom padding: room for the glow of the focused card of the last visible row. */
private const val GRID_EDGE_BOTTOM = 14
/** The grid starts this much below the header, so a scrolling list is cut with a gap instead of sticking to it. */
private const val GRID_TOP_GAP = 2

/**
 * The one grid of [TitleCard]s for every page ("весь список", the catalogue, the search): the focused card grows
 * ([list] gets the highlight here, so a new list cannot lose it), the cards scrolled up are cut at the grid's edge
 * under the header instead of running over it. Put it in the page with [titleGridParams], which keeps the cards where
 * the page's edge is.
 */
fun titleCardGrid(
    context: Context,
    scale: Float,
    list: ItemList,
    columns: Int,
    spacing: Int = (4 * scale).toInt(),
    titleCards: Boolean = true,
    // room for the glow under the last row; a page without bottom margins passes 0 and the cards reach its edge
    bottom: Int = (GRID_EDGE_BOTTOM * scale).toInt(),
): CardGridView {
    // a touch screen has no cursor: the page keeps its plain list of tiles
    val side = (GRID_EDGE_SIDE * scale).toInt()
    // a vertical grid must not slide sideways under a mouse or a finger: the horizontal part of a drag is dropped
    // [titleCards] false: tiles of another kind (settings) size their own cells
    val tv = !context.isMobileUi() && titleCards
    return object : CardGridView(context, columns, spacing, if (tv) 0 else spacing) {
        private var downX = 0f
        private var downY = 0f
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop

        override fun onInterceptTouchEvent(e: android.view.MotionEvent): Boolean {
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = e.x
                    downY = e.y
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = kotlin.math.abs(e.x - downX)
                    val dy = kotlin.math.abs(e.y - downY)
                    if (dx > slop && dx > dy) return false
                    val locked = android.view.MotionEvent.obtain(e)
                    locked.setLocation(downX, e.y)
                    val taken = super.onInterceptTouchEvent(locked)
                    locked.recycle()
                    return taken
                }
            }
            return super.onInterceptTouchEvent(e)
        }

        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                downX = e.x
                downY = e.y
            } else if (e.actionMasked == android.view.MotionEvent.ACTION_MOVE || e.actionMasked == android.view.MotionEvent.ACTION_UP) {
                val locked = android.view.MotionEvent.obtain(e)
                locked.setLocation(downX, e.y)
                val handled = super.onTouchEvent(locked)
                locked.recycle()
                return handled
            }
            return super.onTouchEvent(e)
        }

        override fun fling(velocityX: Int, velocityY: Int): Boolean = super.fling(0, velocityY)

        override fun onGenericMotionEvent(event: android.view.MotionEvent): Boolean {
            if (event.action == android.view.MotionEvent.ACTION_SCROLL &&
                event.getAxisValue(android.view.MotionEvent.AXIS_HSCROLL) != 0f &&
                event.getAxisValue(android.view.MotionEvent.AXIS_VSCROLL) == 0f
            ) return false
            return super.onGenericMotionEvent(event)
        }
    }.apply {
        id = View.generateViewId()
        setPadding(side, (GRID_EDGE_TOP * scale).toInt(), side, bottom)
        // the focused card grows into the padding: clipping it there would cut the enlarged card at the page's edge
        clipToPadding = false
        clipChildren = false
        adapter = list
        // TV: the columns spread over the whole page instead of packing to the left. The cells of GridLayoutManager are
        // equal, so each card is moved right inside its cell to the place of an even row: the first card stays on the left
        // edge, the last one ends on the right edge, and the gaps between the cards are equal.
        if (tv && columns > 1) addItemDecoration(object : androidx.recyclerview.widget.RecyclerView.ItemDecoration() {
            override fun getItemOffsets(
                outRect: android.graphics.Rect, view: View, parent: androidx.recyclerview.widget.RecyclerView,
                state: androidx.recyclerview.widget.RecyclerView.State,
            ) {
                val width = parent.width - parent.paddingLeft - parent.paddingRight
                val column = parent.getChildAdapterPosition(view) % columns
                if (width <= 0 || column <= 0) return
                val left = tvCardLeft(width, columns, column, scale)
                outRect.left = (left - tvCellStart(width, columns, column)).coerceAtLeast(0)
            }
        })
        addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: androidx.recyclerview.widget.RecyclerView, newState: Int) {
                if (newState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE) {
                    clearFailedPosters()
                }
            }
        })
    }
}

/**
 * Makes a header a part of the page that scrolls away with the cards. The grid must fill the whole page and the header
 * must lie over it (the page is a frame): the grid keeps the height of the header as a top padding, and the header is moved
 * up by the place of the first row, so at rest the first row stands right under it and nothing stays fixed at the top.
 * When the first row leaves the screen, the list is scrolled further than the header and the header is hidden completely.
 */
fun CardGridView.scrollHeaderAway(header: View) {
    scrollHeader = header
    val gridTop = paddingTop
    // the header leaves the page completely: its bottom is taken in the page's coordinates, so a top padding of the page
    // or of the header itself is included
    var height = 0
    fun hiddenDistance() = header.bottom.coerceAtLeast(height)
    // the grid finishes hiding the header on a move to a lower row (CardGridView.fitIntoView)
    fun rememberHidden() { scrollHeaderHidden = hiddenDistance() }
    // the place of the first row is taken from its layout, not from a sum of the scroll steps: the list is also moved by a
    // layout (a restored page, new cards, a new height of the header), and the sum then differs from the real place, so
    // the header stayed half over the cards
    fun follow() {
        val manager = layoutManager
        val first = manager?.findViewByPosition(0)
        val offset = when {
            childCount == 0 -> 0
            // the first row is gone: the list is scrolled past it, and the header is hidden
            first == null -> hiddenDistance()
            // the decorated top is the outer edge of the cell: the raw top is already below the row's gap
            else -> (paddingTop - (manager?.getDecoratedTop(first) ?: first.top)).coerceAtLeast(0)
        }
        header.translationY = -offset.coerceIn(0, hiddenDistance()).toFloat()
        rememberHidden()
    }
    // the header is measured before the first layout: changing the grid's padding after it moves the list and the cards
    // jump under the header. A page that is already laid out gives the width, so wrapped text is measured at its height.
    val page = header.parent as? android.view.ViewGroup
    val width = if (page != null && page.width > 0) page.width - page.paddingLeft - page.paddingRight else 0
    header.measure(
        if (width > 0) android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY)
        else android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED),
        android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED),
    )
    height = header.measuredHeight
    scrollHeaderHidden = height
    if (height > 0) setPadding(paddingLeft, gridTop + height, paddingRight, paddingBottom)
    header.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
        val fresh = bottom - top
        if (fresh == height) return@addOnLayoutChangeListener
        height = fresh
        scrollHeaderHidden = fresh
        // outside the layout pass: a requestLayout inside it would be dropped
        post {
            // the header has just changed its height (the search history or the line of the filters has appeared): while
            // the page stands at its top the first row must move down with it. A changed padding alone does not move the
            // rows: the list keeps the place of its children, and the stale row would sit above the header.
            // the grid is always built on GridLayoutManager ([CardGridView]): the first visible row and the anchoring
            // of the first card at the padding are asked from it
            val manager = layoutManager as? androidx.recyclerview.widget.GridLayoutManager
            val first = manager?.findViewByPosition(0)
            val atTop = childCount == 0 || (
                manager != null && first != null && manager.findFirstVisibleItemPosition() == 0 &&
                    manager.getDecoratedTop(first) >= paddingTop - 1
            )
            setPadding(paddingLeft, gridTop + height, paddingRight, paddingBottom)
            if (atTop) {
                manager?.scrollToPositionWithOffset(0, 0)
            } else {
                follow()
            }
        }
    }
    addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) = follow()
    })
    // a restored page or a changed content moves the list without a scroll event
    addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> follow() }
    post { follow() }
}

/**
 * Width of one TV card (240 units) at the card scale used by the catalogue grids; the same in every grid and row.
 */
fun tvCardWidth(scale: Float) = (240f * scale * CARD_SCALE).toInt()

/**
 * Left edge of the [column] card of a TV row spread over [width]: the first card starts at 0, the last one ends at
 * [width], the gaps between the cards are equal. The row is a grid of [columns] equal cells, so this is how far the card
 * is moved right inside its cell; the card itself keeps [tvCardWidth].
 */
fun tvCardLeft(width: Int, columns: Int, column: Int, scale: Float): Int =
    ((column.toLong() * (width - tvCardWidth(scale)) + (columns - 1) / 2) / (columns - 1)).toInt()

/**
 * Left edge of the [column] equal cell of a row [width] wide, counted the same way GridLayoutManager counts its spans
 * (the spare pixels go to the first cells): the card is moved right inside its cell by the difference with [tvCardLeft].
 */
private fun tvCellStart(width: Int, columns: Int, column: Int): Int {
    val per = width / columns
    val rest = width % columns
    var start = 0
    var extra = 0
    for (i in 1..column) {
        var size = per
        extra += rest
        if (extra > 0 && columns - extra < rest) {
            size++
            extra -= columns
        }
        start += size
    }
    return start
}

/** Layout of [titleCardGrid] in a vertical page: the side room and the top gap go outside the page's padding, the cards stay on its edge. */
fun titleGridParams(scale: Float) = LinearLayout.LayoutParams(-1, 0, 1f).apply {
    val side = (GRID_EDGE_SIDE * scale).toInt()
    setMargins(-side, (GRID_TOP_GAP * scale).toInt(), -side, 0)
}
