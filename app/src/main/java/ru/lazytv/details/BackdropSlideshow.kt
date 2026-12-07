package ru.lazytv.details

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import ru.lazytv.R

/**
 * The banner frame carousel of the card: up to five TMDB backdrops, the next one every 20 seconds.
 * The views stay with the screen; the order, the timer and the loads live here, so pause/resume and the swipe
 * keep one copy of the state. The counter and the dots exist on the phone only.
 */
internal class BackdropSlideshow(
    private val activity: Activity,
    private val frame: ImageView,
    private val counter: TextView?,
    private val dots: LinearLayout?,
    private val dp: (Int) -> Int,
    private val onLoading: () -> Unit = {},
    private val onLoaded: () -> Unit = {},
) {
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val items = mutableListOf<String>()
    /** The frame the next swipe or timer step starts from; it may point at a frame that failed to load. */
    private var index = 0
    /** The frame whose picture is on the screen now: the counter follows it, not a frame that failed. */
    private var shownIndex = 0
    /** Frames that already failed: the host is not asked for them again, the last good picture stays. */
    private val failed = mutableSetOf<String>()
    private var shownUrl: String? = null
    private var lastDrawable: Drawable? = null
    private var started = false

    private val tick = object : Runnable {
        override fun run() {
            if (activity.isFinishing || activity.isDestroyed || items.size < 2) return
            show((index + 1) % items.size)
            handler.postDelayed(this, INTERVAL)
        }
    }

    /** A swipe on the phone banner: a step to the next or the previous frame; the 20 second timer starts over. */
    fun step(direction: Int) {
        if (items.size < 2) return
        show((index + direction + items.size) % items.size)
        restartTimer()
    }

    fun start(paths: List<String>) {
        if (started) return
        val all = paths.map {
            if (it.startsWith("http")) it else "$IMAGE_BASE$it"
        }.distinct().take(MAX_FRAMES)
        if (all.size < 2) return
        started = true
        items.clear()
        items.addAll(all)
        failed.clear()
        // the passed backdrop may be any of the list: the counter starts on the picture that is already on the screen
        index = shownUrl?.let { items.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        shownIndex = index
        indicators()
        Glide.with(activity.applicationContext).load(items[1]).preload()
        restartTimer()
    }

    /** The card's own first picture is on the screen: the counter starts from it instead of an arbitrary first frame. */
    fun noteShown(url: String, drawable: Drawable) {
        shownUrl = url
        lastDrawable = drawable
        val at = items.indexOf(url)
        if (at >= 0) shownIndex = at
        if (started) indicators()
    }

    /** The card is in front again: the timer starts over instead of firing the moment it is shown. */
    fun resume() {
        if (started && items.size >= 2) restartTimer()
    }

    fun pause() {
        handler.removeCallbacks(tick)
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
    }

    private fun restartTimer() {
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, INTERVAL)
    }

    private fun show(next: Int) {
        if (next !in items.indices) return
        val url = items[next]
        index = next
        // a frame that already failed is not asked for again: the last good picture stays, the next step moves on
        if (url in failed) {
            indicators()
            return
        }
        // the spinner goes over the picture that is on the screen; the picture itself changes only when the new one arrives
        val previous = frame.drawable
        // the counter names the frame being fetched; on a failure it goes back to the picture that is still on the screen
        shownIndex = next
        indicators()
        onLoading()
        Glide.with(activity).load(url).centerCrop()
            .transition(DrawableTransitionOptions.withCrossFade())
            .listener(object : RequestListener<Drawable> {
                override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                    failed.add(url)
                    // the failed frame is skipped by the next step; the counter keeps pointing at the picture that is shown
                    shownIndex = shownUrl?.let { items.indexOf(it) }?.takeIf { it >= 0 } ?: 0
                    frame.setImageDrawable(previous ?: lastDrawable ?: androidx.core.content.ContextCompat.getDrawable(activity, R.drawable.no_backdrop))
                    frame.alpha = 1f
                    indicators()
                    onLoaded()
                    return true
                }

                override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                    lastDrawable = resource
                    shownUrl = url
                    shownIndex = items.indexOf(url).coerceAtLeast(0)
                    // a later frame makes the frame visible even when the passed first picture never loaded
                    frame.alpha = 1f
                    indicators()
                    onLoaded()
                    return false
                }
            }).into(frame)
        if (items.size >= 2) {
            val ahead = items[(next + 1) % items.size]
            if (ahead !in failed) Glide.with(activity.applicationContext).load(ahead).preload()
        }
    }

    /** Phone banner: "2 / 5" in the corner and the dots at the bottom follow the frame on show. */
    private fun indicators() {
        val counter = counter ?: return
        val dots = dots ?: return
        if (items.size < 2 || failed.size >= items.size) {
            // one frame or none is a carousel no more: a counter of "1 / 1" would be a lie
            counter.visibility = View.GONE
            dots.visibility = View.GONE
            return
        }
        counter.text = "${shownIndex + 1} / ${items.size}"
        counter.visibility = View.VISIBLE
        dots.visibility = View.VISIBLE
        dots.removeAllViews()
        for (i in items.indices) {
            dots.addView(View(activity).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (i == shownIndex) Color.WHITE else 0x66FFFFFF) }
            }, LinearLayout.LayoutParams(dp(7), dp(7)).apply { leftMargin = dp(4); rightMargin = dp(4) })
        }
    }

    private companion object {
        const val INTERVAL = 20_000L
        const val MAX_FRAMES = 5
        const val IMAGE_BASE = "https://image.tmdb.org/t/p/w1280"
    }
}
