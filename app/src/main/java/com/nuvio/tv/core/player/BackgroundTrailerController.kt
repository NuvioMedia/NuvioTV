package com.nuvio.tv.core.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Stable
class BackgroundTrailerRequest(
    val videoUrl: String,
    val audioUrl: String?,
    val isPlaying: Boolean = true,
    val isPaused: Boolean = false,
    val muted: Boolean = false,
    val cropToFill: Boolean = true,
    val autoCropLetterbox: Boolean = true,
    val seekRequestToken: Int = 0,
    val seekDeltaMs: Long = 0L,
    val bounds: Rect? = null,
    val overscanZoom: Float = 1f,
    val alpha: () -> Float = { 1f },
    val onEnded: () -> Unit = {},
    val onFirstFrameRendered: () -> Unit = {},
    val onProgressChanged: (positionMs: Long, durationMs: Long) -> Unit = { _, _ -> },
    val onRemoteKey: (keyCode: Int, action: Int, repeatCount: Int) -> Boolean = { _, _, _ -> false }
) {
    fun paused(): BackgroundTrailerRequest = BackgroundTrailerRequest(
        videoUrl = videoUrl,
        audioUrl = audioUrl,
        isPlaying = isPlaying,
        isPaused = true,
        muted = muted,
        cropToFill = cropToFill,
        autoCropLetterbox = autoCropLetterbox,
        seekRequestToken = seekRequestToken,
        seekDeltaMs = seekDeltaMs,
        bounds = bounds,
        overscanZoom = overscanZoom,
        alpha = alpha,
        onEnded = onEnded,
        onFirstFrameRendered = onFirstFrameRendered,
        onProgressChanged = onProgressChanged,
        onRemoteKey = onRemoteKey
    )

    fun hasSamePlayback(other: BackgroundTrailerRequest): Boolean =
        videoUrl == other.videoUrl &&
            audioUrl == other.audioUrl &&
            isPlaying == other.isPlaying &&
            isPaused == other.isPaused &&
            muted == other.muted &&
            cropToFill == other.cropToFill &&
            autoCropLetterbox == other.autoCropLetterbox &&
            seekRequestToken == other.seekRequestToken &&
            seekDeltaMs == other.seekDeltaMs &&
            bounds == other.bounds &&
            overscanZoom == other.overscanZoom
}

interface TrailerSurround {
    fun DrawScope.drawAround(closed: Rect, media: Rect, openFraction: Float)
    fun DrawScope.drawUnder() = Unit
}

class BackgroundTrailerOpening(val surround: TrailerSurround, val heroBounds: Rect?)

data class BackgroundTrailerTransfer(
    val itemId: String,
    val videoUrl: String,
    val audioUrl: String?,
    val youtubeKey: String?
)

@Singleton
class BackgroundTrailerController @Inject constructor() {
    private val requests = mutableStateMapOf<String, BackgroundTrailerRequest>()
    private val owners = mutableStateListOf<String>()
    private var renderedUrl by mutableStateOf<String?>(null)
    private var transfer: BackgroundTrailerTransfer? = null
    private var pinnedOwner: String? = null
    private var cardHandoff: TrailerHandoff? = null
    private var surround: TrailerSurround? = null
    var opening by mutableStateOf<BackgroundTrailerOpening?>(null)
        private set
    var isGrowing by mutableStateOf(false)
        private set
    private var transferTimeoutJob: Job? = null
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val activeRequest: BackgroundTrailerRequest?
        get() = owners.lastOrNull()?.let { requests[it] }

    fun update(owner: String, request: BackgroundTrailerRequest?) {
        if (owner == pinnedOwner) return
        if (request == null) {
            remove(owner)
            return
        }
        val current = requests[owner]
        if (current == null || !current.hasSamePlayback(request)) {
            requests[owner] = request
        }
        if (!owners.contains(owner)) {
            owners.add(owner)
            if (pinnedOwner != null) {
                transfer = null
                transferTimeoutJob?.cancel()
                transferTimeoutJob = null
                if (pinnedOwner == CARD_TRANSFER_OWNER) {
                    pinnedOwner = null
                    remove(CARD_TRANSFER_OWNER)
                }
            }
        }
    }

    fun release(owner: String) {
        if (owner == pinnedOwner) {
            pinnedOwner = null
            transfer = null
            transferTimeoutJob?.cancel()
            transferTimeoutJob = null
        }
        remove(owner)
        if (transfer == null && owners.lastOrNull() == pinnedOwner) pinnedOwner = null
    }

    fun isRendering(videoUrl: String?): Boolean =
        videoUrl != null && renderedUrl == videoUrl && activeRequest?.videoUrl == videoUrl

    fun isRenderingFor(owner: String?): Boolean {
        val mine = owner?.let { requests[it] } ?: return false
        val active = activeRequest ?: return false
        return mine.videoUrl == active.videoUrl && renderedUrl == active.videoUrl
    }

    fun markRendered(videoUrl: String) {
        renderedUrl = videoUrl
    }

    fun clearRendered() {
        renderedUrl = null
        cardHandoff = null
        finishOpening()
    }

    fun registerSurround(surround: TrailerSurround) {
        this.surround = surround
    }

    fun unregisterSurround(surround: TrailerSurround) {
        if (this.surround === surround) this.surround = null
    }

    fun isDrawing(surround: TrailerSurround): Boolean =
        activeRequest != null && opening?.takeIf { it.heroBounds != null }?.surround === surround

    fun finishOpening() {
        opening = null
        isGrowing = false
    }

    fun beginTransfer(itemId: String, videoUrl: String, audioUrl: String?, youtubeKey: String?): Boolean {
        val owner = owners.lastOrNull() ?: return false
        val active = requests[owner] ?: return false
        if (active.videoUrl != videoUrl || !active.isPlaying) return false
        transfer = BackgroundTrailerTransfer(itemId, videoUrl, audioUrl, youtubeKey)
        val frozenAlpha = active.alpha()
        requests[owner] = BackgroundTrailerRequest(
            videoUrl = active.videoUrl,
            audioUrl = active.audioUrl,
            isPlaying = true,
            isPaused = false,
            muted = active.muted,
            cropToFill = active.cropToFill,
            autoCropLetterbox = active.autoCropLetterbox,
            bounds = active.bounds,
            overscanZoom = active.overscanZoom,
            alpha = { frozenAlpha },
            onEnded = active.onEnded,
            onFirstFrameRendered = active.onFirstFrameRendered
        )
        pinnedOwner = owner
        opening = active.bounds?.let { bounds -> surround?.let { BackgroundTrailerOpening(it, bounds) } }
        isGrowing = active.bounds != null
        startTransferTimeout()
        return true
    }

    fun beginCardTransfer(handoff: TrailerHandoff) {
        remove(CARD_TRANSFER_OWNER)
        requests[CARD_TRANSFER_OWNER] = BackgroundTrailerRequest(
            videoUrl = handoff.videoUrl,
            audioUrl = handoff.audioUrl,
            autoCropLetterbox = false,
            bounds = handoff.sourceBounds,
            overscanZoom = handoff.sourceZoom
        )
        owners.add(CARD_TRANSFER_OWNER)
        transfer = BackgroundTrailerTransfer(
            handoff.itemId,
            handoff.videoUrl,
            handoff.audioUrl,
            handoff.youtubeKey
        )
        cardHandoff = handoff
        pinnedOwner = CARD_TRANSFER_OWNER
        renderedUrl = handoff.videoUrl
        opening = surround?.let { BackgroundTrailerOpening(it, heroBounds = null) }
        isGrowing = handoff.sourceBounds != null
        startTransferTimeout()
    }

    fun takeCardHandoff(videoUrl: String): TrailerHandoff? =
        cardHandoff?.takeIf { it.videoUrl == videoUrl }.also { cardHandoff = null }

    private fun startTransferTimeout() {
        transferTimeoutJob?.cancel()
        transferTimeoutJob = mainScope.launch {
            delay(TRANSFER_TIMEOUT_MS)
            if (transfer != null) cancelPinnedTransfer()
        }
    }

    fun pendingTransfer(itemId: String): BackgroundTrailerTransfer? = transfer?.takeIf { it.itemId == itemId }

    fun isPinned(owner: String): Boolean = pinnedOwner == owner

    fun cancelTransfer(itemId: String) {
        if (transfer?.itemId == itemId) cancelPinnedTransfer()
    }

    private fun cancelPinnedTransfer() {
        val owner = pinnedOwner
        pinnedOwner = null
        finishOpening()
        transfer = null
        transferTimeoutJob?.cancel()
        transferTimeoutJob = null
        owner?.let(::remove)
    }

    private fun remove(owner: String) {
        requests.remove(owner)
        owners.remove(owner)
    }

    private companion object {
        const val TRANSFER_TIMEOUT_MS = 5_000L
        const val CARD_TRANSFER_OWNER = "card_transfer"
    }
}

val LocalBackgroundTrailerController = staticCompositionLocalOf<BackgroundTrailerController?> { null }
