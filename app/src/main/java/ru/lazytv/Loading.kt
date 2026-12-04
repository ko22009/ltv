package ru.lazytv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Spinner sizes (dp): inside a button or a field, on a card, over a picture (poster, banner, gallery), over a whole screen. */
const val SPINNER_INLINE = 24
const val SPINNER_CARD = 36
const val SPINNER_IMAGE = 44
const val SPINNER_SCREEN = 64

/** Rotating arc: the preloader of lists, the card and the torrent screens. */
class Spinner(context: Context, private val size: Int, arcColor: Int = 0xFFFFFFFF.toInt()) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = (size / 10f).coerceAtLeast(2.5f)
        color = arcColor
    }
    private val track = Paint(paint).apply { color = 0x33FFFFFF }
    private var angle = 0f
    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 1100
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { angle = it.animatedValue as Float; invalidate() }
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(size, size)

    override fun onDraw(canvas: Canvas) {
        val pad = paint.strokeWidth
        val box = RectF(pad, pad, size - pad, size - pad)
        canvas.drawArc(box, 0f, 360f, false, track)
        canvas.drawArc(box, angle, 100f, false, paint)
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); animator.start() }
    override fun onDetachedFromWindow() { animator.cancel(); super.onDetachedFromWindow() }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) {
            if (!animator.isStarted) animator.start()
        } else {
            animator.cancel()
        }
    }
}

/** A dark circle with three white dots that light up one after another: shown over the video while there is no internet. */
class WaitingDots(context: Context, private val size: Int) : View(context) {
    private val plate = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = OVERLAY_SOFT }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private var phase = 0f
    private val animator = ValueAnimator.ofFloat(0f, 3f).apply {
        duration = 1200
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(size, size)

    override fun onDraw(canvas: Canvas) {
        val c = size / 2f
        canvas.drawCircle(c, c, c, plate)
        val step = size * 0.2f
        for (i in 0 until 3) {
            // the dot being "on" is bigger and brighter, the others are small and faint
            val d = ((phase - i + 3f) % 3f).let { if (it > 1.5f) 3f - it else it }.coerceIn(0f, 1f)
            val lit = 1f - d
            dot.alpha = (90 + 165 * lit).toInt()
            canvas.drawCircle(c + (i - 1) * step, c, size * (0.04f + 0.03f * lit), dot)
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (visibility == VISIBLE) animator.start() }
    override fun onDetachedFromWindow() { animator.cancel(); super.onDetachedFromWindow() }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) { if (!animator.isStarted) animator.start() } else animator.cancel()
    }
}

/** Centered spinner with a caption; `scale` is the 1280-wide design scale of the host screen. */
class LoadingView(context: Context, scale: Float, caption: String = "Загрузка…") : LinearLayout(context) {
    private val label = TextView(context)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        addView(Spinner(context, (SPINNER_SCREEN * scale).toInt()))
        label.text = caption
        label.gravity = Gravity.CENTER
        label.setTextColor(TEXT_SECONDARY)
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, 16f * scale)
        label.setPadding(0, (16 * scale).toInt(), 0, 0)
        addView(label)
        // a spinner alone: no empty caption line that would push it off the centre
        if (caption.isEmpty()) label.visibility = GONE
    }

    fun caption(value: String) { label.text = value }
}

/** Hands a background result to the screen, but only while it is alive: a closed screen gets nothing (Glide throws on a destroyed one). */
fun android.app.Activity.onUi(block: () -> Unit) = runOnUiThread { if (!isFinishing && !isDestroyed) block() }

private val failedPosters = java.util.concurrent.ConcurrentHashMap<String, Long>()
private const val FAILED_POSTER_TTL_MS = 8 * 1000L

fun clearFailedPosters() = failedPosters.clear()

/** Cancels any pending spinner task, retry task and hides the spinner. */
fun ImageView.cancelPosterLoad(spinner: View? = null) {
    (getTag(R.id.tag_spinner_task) as? Runnable)?.let {
        removeCallbacks(it)
        setTag(R.id.tag_spinner_task, null)
    }
    (getTag(R.id.tag_retry_task) as? Runnable)?.let {
        removeCallbacks(it)
        setTag(R.id.tag_retry_task, null)
    }
    spinner?.visibility = View.GONE
}

/**
 * Loads a TMDB poster into the view; the spinner shows until the picture is there.
 * A title without a poster, or a failed load, ends with the stub picture, never with an empty plate.
 */
fun ImageView.showPoster(
    path: String?,
    spinner: View? = null,
    size: String = "w500",
    stub: Int = R.drawable.no_poster,
    retryCount: Int = 0,
    // true when a real picture is on the view, false when only the stub stands there: the card drops its plate under a real one
    onSettled: ((Boolean) -> Unit)? = null,
) {
    cancelPosterLoad(spinner)
    val url = if (path.isNullOrEmpty()) "" else "https://image.tmdb.org/t/p/$size$path"
    if (url.isNotEmpty() && getTag(R.id.tag_poster_url) == url && drawable != null) {
        spinner?.visibility = View.GONE
        onSettled?.invoke(true)
        return
    }
    val glide = com.bumptech.glide.Glide.with(context)
    val failedAt = if (path.isNullOrEmpty()) null else failedPosters[path]
    // a poster that failed moments ago is not requested on every scroll step, while a later retry after network recovery works
    if (path.isNullOrEmpty() || (failedAt != null && System.currentTimeMillis() - failedAt < FAILED_POSTER_TTL_MS)) {
        glide.clear(this)
        setTag(R.id.tag_poster_url, null)
        spinner?.visibility = View.GONE
        setImageResource(stub)
        onSettled?.invoke(false)
        return
    }
    var networkStarted = 0L
    val done = object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
        override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?,
                                  target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, isFirstResource: Boolean): Boolean {
            cancelPosterLoad(spinner)
            setTag(R.id.tag_poster_url, null)
            if (retryCount < 2) {
                // the spinner goes on turning until the last try has failed
                if (drawable == null) spinner?.visibility = View.VISIBLE
                val nextRetry = retryCount + 1
                val retryTask = Runnable {
                    setTag(R.id.tag_retry_task, null)
                    showPoster(path, spinner, size, stub, nextRetry, onSettled)
                }
                setTag(R.id.tag_retry_task, retryTask)
                postDelayed(retryTask, 1200L * nextRetry)
            } else {
                failedPosters[path] = System.currentTimeMillis()
                // only the last failure ends with the stub; while a retry is coming the plate stays empty, so the stub does not flash
                setImageResource(stub)
                onSettled?.invoke(false)
            }
            return true
        }
        override fun onResourceReady(resource: android.graphics.drawable.Drawable, model: Any, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?,
                                     dataSource: com.bumptech.glide.load.DataSource, isFirstResource: Boolean): Boolean {
            cancelPosterLoad(spinner)
            setTag(R.id.tag_poster_url, url)
            failedPosters.remove(path)
            android.util.Log.i("LazyTV", "poster $path: $dataSource, ${System.currentTimeMillis() - networkStarted} ms")
            onSettled?.invoke(true)
            return false
        }
    }
    fun fromNetwork() {
        networkStarted = System.currentTimeMillis()
        if (drawable == null) spinner?.visibility = View.VISIBLE
        glide.load(url)
            .format(com.bumptech.glide.load.DecodeFormat.PREFER_RGB_565)
            .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL)
            .listener(done)
            .into(this)
    }
    if (spinner == null || retryCount > 0) {
        fromNetwork()
        return
    }
    // the cache is asked first: a poster that is there is shown without a spinner (it never flashes), a miss shows the spinner
    // at once and goes to the network
    glide.load(url)
        .format(com.bumptech.glide.load.DecodeFormat.PREFER_RGB_565)
        .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL)
        .onlyRetrieveFromCache(true)
        .listener(object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
            override fun onLoadFailed(e: com.bumptech.glide.load.engine.GlideException?, model: Any?,
                                      target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>, isFirstResource: Boolean): Boolean {
                if (drawable == null) spinner.visibility = View.VISIBLE
                // cancelPosterLoad removes this task when the card is bound to another title meanwhile
                val go = Runnable {
                    setTag(R.id.tag_retry_task, null)
                    fromNetwork()
                }
                setTag(R.id.tag_retry_task, go)
                post(go)
                return true
            }
            override fun onResourceReady(resource: android.graphics.drawable.Drawable, model: Any, target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?,
                                         dataSource: com.bumptech.glide.load.DataSource, isFirstResource: Boolean): Boolean {
                setTag(R.id.tag_poster_url, url)
                failedPosters.remove(path)
                return false
            }
        })
        .into(this)
}
