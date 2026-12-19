@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ev.live

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.content.pm.ActivityInfo
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import com.nuvio.tv.ev.isTelevision
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlin.math.roundToInt

/**
 * Minimal, light live TV player: plays the best candidate of a channel, falls back to the next
 * one when a feed dies, and zaps with CH+/CH- or up/down.
 */
class LivePlayerActivity : Activity() {

    private lateinit var player: ExoPlayer
    private lateinit var info: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val hideInfo = Runnable { info.visibility = View.GONE }

    private var groupIndex = 0
    private var candidates: List<PlayCandidate> = emptyList()
    private var candidateIndex = 0
    private var lastFrameRate = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!isTelevision()) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }

        val dataSource = DefaultHttpDataSource.Factory()
            .setUserAgent(XtreamClient.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(10_000)
        // Small buffers: the TV has ~1.4 GB RAM and live TV does not need minutes of buffer.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(4_000, 15_000, 1_500, 2_500)
            .setTargetBufferBytes(48 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .setLoadControl(loadControl)
            .build()

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val view = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            keepScreenOn = true
            this.player = this@LivePlayerActivity.player
        }
        info = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            setBackgroundColor(0xB0000000.toInt())
            setPadding(40, 24, 40, 24)
        }
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
        root.addView(info, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(48, 48, 48, 48) })
        setContentView(root)

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = tryNextCandidate("Yayın hatası")
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) tryNextCandidate("Yayın kesildi")
            }
            override fun onVideoSizeChanged(videoSize: VideoSize) = showInfo()
        })

        groupIndex = intent.getIntExtra(EXTRA_INDEX, 0)
        startGroup()
    }

    private fun currentGroup(): ChannelGroup? = LiveSession.zapList.getOrNull(groupIndex)

    private fun startGroup() {
        val group = currentGroup() ?: run { finish(); return }
        candidates = LiveSession.candidates(this, group).filter { it.probe?.ok != false } .ifEmpty { LiveSession.candidates(this, group) }
        candidateIndex = 0
        LiveSession.markWatched(this, group.key)
        playCurrent()
    }

    private fun playCurrent() {
        val c = candidates.getOrNull(candidateIndex) ?: run {
            showInfo("Bu kanalın hiçbir linki açılmadı")
            return
        }
        player.setMediaItem(MediaItem.fromUri(c.url))
        player.prepare()
        player.playWhenReady = true
        showInfo()
    }

    private fun tryNextCandidate(reason: String) {
        val failed = candidates.getOrNull(candidateIndex)
        if (failed != null) {
            // Remember it as broken for a while so the next pick skips it.
            ProbeCache(this).put(failed.stream.streamId, ProbeResult(ok = false, error = reason))
        }
        candidateIndex++
        if (candidateIndex < candidates.size) {
            showInfo("$reason, sonraki link deneniyor…")
            handler.postDelayed({ playCurrent() }, 400)
        } else {
            showInfo("Bu kanal şu an açılmıyor")
        }
    }

    private fun zap(delta: Int) {
        val size = LiveSession.zapList.size
        if (size == 0) return
        groupIndex = (groupIndex + delta + size) % size
        startGroup()
    }

    private fun showInfo(extra: String? = null) {
        val g = currentGroup() ?: return
        val c = candidates.getOrNull(candidateIndex)
        val vs = player.videoSize
        val live = if (vs.height > 0) {
            val fps = player.videoFormat?.frameRate?.takeIf { it > 0 } ?: c?.probe?.fps?.toFloat() ?: 0f
            lastFrameRate = fps
            buildString {
                append(ProbeResult.resolutionLabel(vs.height))
                if (fps > 0) append(" · ").append(fps.roundToInt()).append(" fps")
            }
        } else c?.probe?.takeIf { it.ok }?.label ?: "yükleniyor…"
        info.text = buildString {
            append(groupIndex + 1).append("  ").append(g.displayName)
            append("\n").append(live)
            if (candidates.size > 1) append("   (link ${candidateIndex + 1}/${candidates.size})")
            if (extra != null) append("\n").append(extra)
        }
        info.visibility = View.VISIBLE
        handler.removeCallbacks(hideInfo)
        handler.postDelayed(hideInfo, 5_000)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP -> { zap(1); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> { zap(-1); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO -> { showInfo(); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { nextLink(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    /** Manually step to the next link of the same channel. */
    private fun nextLink() {
        if (candidates.size > 1) {
            candidateIndex = (candidateIndex + 1) % candidates.size
            playCurrent()
        } else showInfo()
    }

    // Touch: tap = info, swipe up/down = next/previous channel, swipe sideways = next link.
    private val gestures by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { showInfo(); return true }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                val dx = e2.x - (e1?.x ?: e2.x)
                val dy = e2.y - (e1?.y ?: e2.y)
                if (kotlin.math.abs(dy) > kotlin.math.abs(dx)) zap(if (dy < 0) 1 else -1) else nextLink()
                return true
            }
        })
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        gestures.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onStop() {
        super.onStop()
        // Single-connection accounts: release the stream as soon as we leave.
        player.stop()
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        player.release()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_INDEX = "index"

        fun start(context: Context, zapList: List<ChannelGroup>, index: Int) {
            LiveSession.zapList = zapList
            context.startActivity(Intent(context, LivePlayerActivity::class.java).putExtra(EXTRA_INDEX, index))
        }
    }
}
