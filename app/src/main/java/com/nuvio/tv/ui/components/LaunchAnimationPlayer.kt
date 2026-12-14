package com.nuvio.tv.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.Choreographer
import android.view.SurfaceHolder
import android.view.animation.PathInterpolator
import androidx.annotation.ColorInt
import androidx.annotation.RawRes
import com.airbnb.lottie.LottieCompositionFactory
import com.airbnb.lottie.LottieDrawable
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.roundToInt

/**
 * Draws the whole launch splash (background, Lottie wordmark, loading spinner and fade-out)
 * on its own thread and surface, so it stays smooth while the main thread composes Home.
 * The surface sits above the window, so Compose shows nothing under it once [onFirstFrame] fires.
 */
internal class LaunchAnimationPlayer(
    context: Context,
    @param:RawRes private val resource: Int,
    @param:ColorInt private val background: Int,
    private val sizePx: Int,
    private val openingScale: Float,
    private val revealFraction: Float,
    private val spinner: Spinner,
    private val onFirstFrame: () -> Unit
) : SurfaceHolder.Callback {

    /** Mirrors [LoadingIndicator]: [sizePx] square, centred [offsetYPx] below the screen centre. */
    class Spinner(val sizePx: Float, val offsetYPx: Float)

    /** Animation duration in ms once loaded, or null if the composition failed to load. */
    val prepared = CompletableDeferred<Long?>()

    private val appContext = context.applicationContext
    private val thread = HandlerThread("LaunchAnimation", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val surfaceLock = Any()

    // Guarded by surfaceLock.
    private var holder: SurfaceHolder? = null

    // Everything below is only touched on the render thread.
    private var drawable: LottieDrawable? = null
    private var durationNanos = 0L
    private var onFinished: (() -> Unit)? = null
    private var started = false
    private var startNanos = -1L
    private var finishedAtNanos = -1L
    private var fadeRequested = false
    private var fadeStartNanos = -1L
    private var done = false
    private var frameScheduled = false
    private var firstFramePosted = false
    private val frameCallback = Choreographer.FrameCallback(::onFrame)
    private val spinnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 50f * spinner.sizePx * 0.75f / 350f
    }
    private var spinnerColor = 0
    private val spinnerArc = RectF().apply {
        val radius = 150f * spinner.sizePx * 0.75f / 350f
        val center = spinner.sizePx / 2f
        set(center - radius, center - radius, center + radius, center + radius)
    }

    init {
        handler.post(::load)
    }

    private fun load() {
        try {
            val composition = LottieCompositionFactory.fromRawResSync(appContext, resource, null).value
            if (composition == null) {
                prepared.complete(null)
                return
            }
            val lottie = LottieDrawable().apply {
                setComposition(composition)
                setBounds(0, 0, sizePx, sizePx)
            }
            drawable = lottie
            // One off-screen draw warms the path and gradient caches before the first real frame.
            Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).also {
                lottie.progress = 1f
                lottie.draw(Canvas(it))
                it.recycle()
            }
            prepared.complete(composition.duration.toLong())
        } catch (e: Exception) {
            Log.w(TAG, "Launch animation failed to load", e)
            prepared.complete(null)
        }
    }

    /** Starts playback; [onFinished] runs on the main thread once the Lottie reaches its last frame. */
    fun play(durationMs: Long, onFinished: () -> Unit) {
        handler.post {
            if (drawable == null) {
                mainHandler.post(onFinished)
                return@post
            }
            durationNanos = durationMs * 1_000_000
            this.onFinished = onFinished
            started = true
            scheduleFrame()
        }
    }

    /**
     * Sets the spinner paint. The theme can change after the player is created (the profile theme
     * loads asynchronously), so this is called again whenever the accent brush changes.
     */
    fun setSpinnerPaint(shader: Shader?, @ColorInt color: Int) {
        handler.post {
            spinnerPaint.shader = shader
            spinnerColor = color
        }
    }

    /** Fades the whole surface out, so whatever is behind it shows through. */
    fun fadeOut() {
        handler.post {
            fadeRequested = true
            scheduleFrame()
        }
    }

    private fun scheduleFrame() {
        if (!started || done || frameScheduled) return
        frameScheduled = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun onFrame(frameTimeNanos: Long) {
        frameScheduled = false
        val lottie = drawable ?: return
        if (startNanos < 0) startNanos = frameTimeNanos
        val progress = ((frameTimeNanos - startNanos).toFloat() / durationNanos).coerceIn(0f, 1f)
        if (progress >= 1f && finishedAtNanos < 0) {
            finishedAtNanos = frameTimeNanos
            onFinished?.let { callback -> mainHandler.post { callback() } }
        }
        if (fadeRequested && fadeStartNanos < 0) fadeStartNanos = frameTimeNanos
        val opacity = if (fadeStartNanos < 0) {
            1f
        } else {
            1f - ((frameTimeNanos - fadeStartNanos) / 1_000_000f / FADE_OUT_MS).coerceIn(0f, 1f)
        }
        val drawn = drawFrame(lottie, progress, frameTimeNanos, opacity)
        if (drawn && !firstFramePosted) {
            firstFramePosted = true
            mainHandler.post(onFirstFrame)
        }
        if (opacity <= 0f) {
            done = true
            return
        }
        // Keep ticking until the Lottie finishes even without a surface, so the splash never waits on it.
        // After that, pause while there is no surface; surfaceCreated resumes the loop.
        if (drawn || finishedAtNanos < 0) scheduleFrame()
    }

    private fun drawFrame(lottie: LottieDrawable, progress: Float, frameTimeNanos: Long, opacity: Float): Boolean {
        synchronized(surfaceLock) {
            val target = holder ?: return false
            val canvas = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) target.lockHardwareCanvas() else target.lockCanvas()
            } catch (e: Exception) {
                null
            } ?: return false
            try {
                val alpha = (opacity * 255).roundToInt()
                // The opaque background replaces every pixel, so the surface only needs clearing while fading.
                if (alpha < 255) canvas.drawColor(0, PorterDuff.Mode.CLEAR)
                if (alpha <= 0) return true
                val layered = alpha < 255
                if (layered) canvas.saveLayerAlpha(0f, 0f, canvas.width.toFloat(), canvas.height.toFloat(), alpha)
                canvas.drawColor(background)
                drawWordmark(canvas, lottie, progress)
                if (finishedAtNanos >= 0) drawSpinner(canvas, (frameTimeNanos - finishedAtNanos) / 1_000_000f)
                if (layered) canvas.restore()
                return true
            } finally {
                target.unlockCanvasAndPost(canvas)
            }
        }
    }

    private fun drawWordmark(canvas: Canvas, lottie: LottieDrawable, progress: Float) {
        val reveal = RevealEasing.getInterpolation((progress / revealFraction).coerceIn(0f, 1f))
        val scale = openingScale + (1f - openingScale) * reveal
        val center = sizePx / 2f
        canvas.save()
        canvas.translate((canvas.width - sizePx) / 2f, (canvas.height - sizePx) / 2f)
        canvas.scale(scale, scale, center, center)
        lottie.progress = progress
        lottie.draw(canvas)
        canvas.restore()
    }

    /** Same timing as the Compose spinner: fades in after [SPINNER_DELAY_MS], one 2 s loop of 60 frames. */
    private fun drawSpinner(canvas: Canvas, sinceFinishedMs: Float) {
        val visibility = SpinnerFadeEasing.getInterpolation(
            ((sinceFinishedMs - SPINNER_DELAY_MS) / SPINNER_FADE_IN_MS).coerceIn(0f, 1f)
        )
        if (visibility <= 0f) return
        val frame = (sinceFinishedMs % SPINNER_LOOP_MS) / SPINNER_LOOP_MS * 60f
        val start = 99f * SpinnerEasing.getInterpolation(((frame - 10f) / 50f).coerceIn(0f, 1f))
        val end = 1f + 99f * SpinnerEasing.getInterpolation((frame / 50f).coerceIn(0f, 1f))
        val baseColor = if (spinnerPaint.shader != null) android.graphics.Color.BLACK else spinnerColor
        spinnerPaint.color = baseColor
        spinnerPaint.alpha = (android.graphics.Color.alpha(baseColor) * visibility).roundToInt()
        canvas.save()
        canvas.translate(
            (canvas.width - spinner.sizePx) / 2f,
            canvas.height / 2f + spinner.offsetYPx - spinner.sizePx / 2f
        )
        canvas.drawArc(spinnerArc, -90f + frame / 60f * 363f + start * 3.6f, (end - start) * 3.6f, false, spinnerPaint)
        canvas.restore()
    }

    fun release() {
        synchronized(surfaceLock) { holder = null }
        handler.post {
            done = true
            drawable = null
        }
        thread.quitSafely()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        synchronized(surfaceLock) { this.holder = holder }
        handler.post(::scheduleFrame)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // Blocks until any in-flight frame is posted, so the surface is never used after this returns.
        synchronized(surfaceLock) { this.holder = null }
    }

    private companion object {
        const val TAG = "LaunchAnimation"
        const val FADE_OUT_MS = 300f
        const val SPINNER_DELAY_MS = 400f
        const val SPINNER_FADE_IN_MS = 300f
        const val SPINNER_LOOP_MS = 2000f
        val RevealEasing = PathInterpolator(0.42f, 0f, 0.58f, 1f)
        val SpinnerEasing = PathInterpolator(0.333f, 0f, 0.667f, 1f)
        val SpinnerFadeEasing = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    }
}
