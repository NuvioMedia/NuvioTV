package com.nuvio.tv.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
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

/**
 * Plays the launch Lottie on its own thread and surface, so the frames keep coming
 * while the main thread is busy composing Home behind the splash.
 */
internal class LaunchAnimationPlayer(
    context: Context,
    @param:RawRes private val resource: Int,
    @param:ColorInt private val background: Int,
    private val sizePx: Int,
    private val openingScale: Float,
    private val revealFraction: Float
) : SurfaceHolder.Callback {

    /** Animation duration in ms once loaded, or null if the composition failed to load. */
    val prepared = CompletableDeferred<Long?>()

    /** The last frame on a transparent background, for Compose to show after the surface goes. */
    @Volatile
    var finalFrame: Bitmap? = null
        private set

    private val appContext = context.applicationContext
    private val thread = HandlerThread("LaunchAnimation", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val surfaceLock = Any()
    private val revealEasing = PathInterpolator(0.42f, 0f, 0.58f, 1f)

    // Only touched on the render thread.
    private var drawable: LottieDrawable? = null

    // Guarded by surfaceLock.
    private var holder: SurfaceHolder? = null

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
            // Rendering the last frame up front also warms the path and gradient caches.
            finalFrame = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).also {
                lottie.progress = 1f
                lottie.draw(Canvas(it))
            }
            prepared.complete(composition.duration.toLong())
        } catch (e: Exception) {
            Log.w(TAG, "Launch animation failed to load", e)
            prepared.complete(null)
        }
    }

    /** Starts playback on the render thread; [onFinished] runs on the render thread. */
    fun play(durationMs: Long, onFinished: () -> Unit) {
        handler.post {
            val lottie = drawable ?: return@post onFinished()
            val choreographer = Choreographer.getInstance()
            val durationNanos = durationMs * 1_000_000
            var startNanos = -1L
            val callback = object : Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    if (startNanos < 0) startNanos = frameTimeNanos
                    val progress = ((frameTimeNanos - startNanos).toFloat() / durationNanos).coerceIn(0f, 1f)
                    drawFrame(lottie, progress)
                    if (progress < 1f) choreographer.postFrameCallback(this) else onFinished()
                }
            }
            choreographer.postFrameCallback(callback)
        }
    }

    private fun drawFrame(lottie: LottieDrawable, progress: Float) {
        synchronized(surfaceLock) {
            val target = holder ?: return
            val canvas = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) target.lockHardwareCanvas() else target.lockCanvas()
            } catch (e: Exception) {
                null
            } ?: return
            try {
                canvas.drawColor(background, android.graphics.PorterDuff.Mode.SRC)
                val reveal = revealEasing.getInterpolation((progress / revealFraction).coerceIn(0f, 1f))
                val scale = openingScale + (1f - openingScale) * reveal
                val center = sizePx / 2f
                canvas.save()
                canvas.translate((canvas.width - sizePx) / 2f, (canvas.height - sizePx) / 2f)
                canvas.scale(scale, scale, center, center)
                lottie.progress = progress
                lottie.draw(canvas)
                canvas.restore()
            } finally {
                target.unlockCanvasAndPost(canvas)
            }
        }
    }

    fun release() {
        synchronized(surfaceLock) { holder = null }
        handler.post { drawable = null }
        thread.quitSafely()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        synchronized(surfaceLock) { this.holder = holder }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // Blocks until any in-flight frame is posted, so the surface is never used after this returns.
        synchronized(surfaceLock) { this.holder = null }
    }

    private companion object {
        const val TAG = "LaunchAnimation"
    }
}
