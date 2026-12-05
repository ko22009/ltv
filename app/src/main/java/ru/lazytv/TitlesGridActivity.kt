package ru.lazytv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A whole row of the catalog on one page: the same cards, in columns, scrolled down. More pages are asked from
 * TMDB while the cursor nears the end, so the list keeps going as long as the catalog has titles.
 */
class TitlesGridActivity : Activity() {
    private val scale get() = uiScale()
    private fun px(value: Int) = (value * scale).toInt()

    private val cards by lazy { ItemList(CardPresenter(CARD_SCALE)) }
    private val columns get() = if (isMobileUi()) MOBILE_COLUMNS else COLUMNS
    private lateinit var grid: CardGridView
    private lateinit var loadingMore: LoadingView
    private lateinit var message: TextView
    private var nextPage = 1
    private var busy = false
    private var finished = false
    /** Failed asks in a row: the page is asked again a few times before the end of the list gives up quietly. */
    private var failures = 0
    private lateinit var more: MoreTile

    private fun label(value: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * scale)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        more = MoreTile.from(intent)
        val root = FrameLayout(this)
        root.background = calmBackground()
        barsLikeCalmBackground()
        val page = LinearLayout(this)
        page.orientation = LinearLayout.VERTICAL
        // on TV the page has no top and bottom margins: the header keeps its own indent and the cards go to the bottom edge
        if (isMobileUi()) page.setPadding(px(16), px(16), px(16), px(8)) else page.setPadding(px(64), 0, px(64), 0)
        // the focused card grows past the page padding at the sides: the page must not cut it there
        page.clipToPadding = false
        // the way back for a remote with no Back key or a mouse, same round button as on the title card
        val back = backButton(this, scale) { finish() }
        val header = LinearLayout(this)
        header.gravity = Gravity.CENTER_VERTICAL
        // the page has no top margin on TV: the header keeps the indent
        if (!isMobileUi()) header.setPadding(0, px(36), 0, 0)
        header.addView(back, LinearLayout.LayoutParams(px(56), px(56)).apply { rightMargin = px(16) })
        header.addView(label(more.title, if (isMobileUi()) 24f else 34f).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) })
        page.addView(header)
        message = label("", 16f, TEXT_SECONDARY).apply {
            visibility = View.GONE
            setPadding(0, px(12), 0, 0)
        }
        page.addView(message)

        var pendingFirstFocus = true
        cards.listener = object : ItemList.Listener() {
            override fun onCreate(holder: ItemList.Holder) {
                holder.itemView.setOnClickListener {
                    (holder.item as? Title)?.let { startActivity(Intent(this@TitlesGridActivity, DetailsActivity::class.java).putExtras(it.toExtras())) }
                }
            }

            override fun onAttachedToWindow(holder: ItemList.Holder) {
                if (pendingFirstFocus && holder.absoluteAdapterPosition == 0 && !isMobileUi()) {
                    pendingFirstFocus = false
                    holder.itemView.post {
                        holder.itemView.requestFocus()
                    }
                }
            }
        }
        grid = titleCardGrid(this, scale, cards, columns)
        // no reserved strip under the last row on TV: the cards reach the page's bottom edge (the glow is cut by the screen)
        if (!isMobileUi()) grid.setPadding(grid.paddingLeft, grid.paddingTop, grid.paddingRight, 0)
        back.nextFocusDownId = grid.id
        grid.keyIntercept = { event ->
            val up = event.action == android.view.KeyEvent.ACTION_DOWN && event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP
            if (up && grid.selectedPosition < columns) { back.requestFocus(); true } else false
        }
        grid.onSelected = { position ->
            // two rows before the end: the next page is asked for
            if (position >= cards.size() - columns * 2) loadNext()
        }
        loadingMore = LoadingView(this, scale, "Загружаем…")
        val body = FrameLayout(this)
        body.addView(grid, FrameLayout.LayoutParams(-1, -1))
        body.addView(loadingMore, FrameLayout.LayoutParams(-1, -1))
        page.addView(body, titleGridParams(scale))
        root.addView(page, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        loadNext(back)
    }

    /** A title marked watched on its card comes back dimmed in this grid too. */
    override fun onResume() {
        super.onResume()
        if (::grid.isInitialized && cards.size() > 0) cards.notifyArrayItemRangeChanged(0, cards.size())
    }

    private fun loadNext(fallbackFocus: View? = null) {
        if (busy || finished) return
        busy = true
        val page = nextPage
        val appContext = applicationContext
        if (cards.size() == 0) {
            loadingMore.caption("Загружаем…")
            loadingMore.layoutParams = FrameLayout.LayoutParams(-1, -1)
        } else {
            loadingMore.caption("")
            loadingMore.layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(16) }
        }
        loadingMore.visibility = View.VISIBLE
        Thread {
            val result = runCatching { more.loadPage(appContext, page) }
            onUi {
                // not hidden when the next page is asked for at once (only watched titles): showing it again restarts the animation
                if (result.isSuccess && result.getOrNull()?.let { it.titles.isEmpty() && !it.ended } != true) {
                    loadingMore.visibility = View.GONE
                }
                if (result.isFailure && failures < MAX_RETRIES) {
                    // one dropped connection of a set-top box must not end the list: the ask is repeated after a pause,
                    // the line at the bottom keeps turning while it goes
                    failures++
                    loadingMore.caption(if (cards.size() == 0) "Каталог не отвечает. Повтор $failures из $MAX_RETRIES…" else "Повтор $failures из $MAX_RETRIES")
                    loadingMore.visibility = View.VISIBLE
                    grid.postDelayed({ if (!isFinishing && !isDestroyed) { busy = false; loadNext(fallbackFocus) } }, RETRY_PAUSE_MS)
                    return@onUi
                }
                busy = false
                result.onSuccess { loaded ->
                    failures = 0
                    // titles already shown are not added twice when TMDB repeats one on the next page
                    val fresh = loaded.titles.filter { t -> (0 until cards.size()).none { (cards.get(it) as? Title)?.id == t.id } }
                    if (loaded.ended) finished = true else nextPage = page + 1
                    val first = cards.size() == 0
                    if (fresh.isNotEmpty()) cards.addAll(cards.size(), fresh)
                    if (first && cards.size() > 0) {
                        // the first card takes focus in onAttachedToWindow of the adapter listener
                        grid.selectedPosition = 0
                    }
                    if (loaded.ended && cards.size() == 0) {
                        message.text = "Ничего не найдено"
                        message.visibility = View.VISIBLE
                        fallbackFocus?.requestFocus()
                    } else if (fresh.isEmpty() && !loaded.ended) {
                        // a page that held only watched titles adds nothing: the next one is asked for at once
                        loadNext(fallbackFocus)
                    }
                }.onFailure { err ->
                    failures = 0
                    if (cards.size() == 0) {
                        message.text = Errors.explain(err)
                        message.visibility = View.VISIBLE
                        fallbackFocus?.requestFocus()
                        // the page asks again by itself while it has nothing to show: the owner should not have to press anything
                        grid.postDelayed({ if (!isFinishing && !isDestroyed && cards.size() == 0) loadNext(fallbackFocus) }, AUTO_RETRY_MS)
                    } else {
                        // the list stands and the next portion did not come: the bottom line says so, and the next move
                        // of the cursor asks again (loadNext runs from onSelected while the cursor is near the end)
                        loadingMore.caption("Не загрузилось. Повтор при движении курсора")
                        loadingMore.visibility = View.VISIBLE
                    }
                }
            }
        }.start()
    }

    private companion object {
        const val COLUMNS = 5
        const val MOBILE_COLUMNS = 3
        /** The cards are a bit smaller than in a row so five of them fit the width. */
        const val CARD_SCALE = 0.82f
        const val MAX_RETRIES = 3
        const val RETRY_PAUSE_MS = 2000L
        const val AUTO_RETRY_MS = 8_000L
    }
}
