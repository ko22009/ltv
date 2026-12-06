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
) {
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val items = mutableListOf<String>()
    private var index = 0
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
        index = 0
        indicators()
        Glide.with(activity.applicationContext).load(items[1]).preload()
        restartTimer()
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
        val url = items[next]
        Glide.with(activity).load(url).centerCrop()
            .transition(DrawableTransitionOptions.withCrossFade())
            .listener(object : RequestListener<Drawable> {
                override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                    items.remove(url)
                    if (index >= items.size) index = 0
                    return true
                }

                override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                    index = items.indexOf(url).coerceAtLeast(0)
                    indicators()
                    return false
                }
            }).into(frame)
        val ahead = items[(next + 1) % items.size]
        Glide.with(activity.applicationContext).load(ahead).preload()
    }

    /** Phone banner: "2 / 5" in the corner and the dots at the bottom follow the frame on show. */
    private fun indicators() {
        val counter = counter ?: return
        val dots = dots ?: return
        if (items.size < 2) return
        counter.text = "${index + 1} / ${items.size}"
        counter.visibility = View.VISIBLE
        dots.visibility = View.VISIBLE
        dots.removeAllViews()
        for (i in items.indices) {
            dots.addView(View(activity).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (i == index) Color.WHITE else 0x66FFFFFF) }
            }, LinearLayout.LayoutParams(dp(7), dp(7)).apply { leftMargin = dp(4); rightMargin = dp(4) })
        }
    }

    private companion object {
        const val INTERVAL = 20_000L
        const val MAX_FRAMES = 5
        const val IMAGE_BASE = "https://image.tmdb.org/t/p/w1280"
    }
}
