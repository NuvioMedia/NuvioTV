@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.ui.SubtitleView
import com.nuvio.tv.R
import com.nuvio.tv.data.local.LibassRenderMode
import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.libass.media.widget.AssSubtitleSurfaceView
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncLibassSubtitles
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSyncedSubtitle
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * Buffer-preserving sidecar path for external addon subtitles on ExoPlayer.
 *
 * Media3 requires a full [androidx.media3.exoplayer.ExoPlayer.setMediaSource] reload to add
 * [androidx.media3.common.MediaItem.SubtitleConfiguration] tracks mid-playback, which wipes the
 * progressive/VOD buffer. Fast-startup preferred-language auto-select hits that path often.
 *
 * Instead we download + parse with Media3's [DefaultSubtitleParserFactory], then push active
 * [Cue]s to [SubtitleView] while leaving the video MediaPeriod untouched.
 *
 * Failures stay on this path (retry download / multi-mime parse / lenient SRT·VTT fallback).
 * We intentionally do **not** fall back to media reload — that was the main source of mid-play
 * infinite buffering when a flaky subtitle host failed once.
 */
private val sidecarParserFactory = DefaultSubtitleParserFactory()
private val mainHandler = Handler(Looper.getMainLooper())

/**
 * Whether [subtitle] can be hot-attached without [androidx.media3.exoplayer.ExoPlayer.setMediaSource].
 *
 * ASS/SSA are excluded when libass is requested/active: those must stay on the media-source path so
 * [com.nuvio.tv.libass.media.parser.AssSubtitleParserFactory] / AssSubtitleSurfaceView keep full
 * styling. SRT/VTT/TTML still use the buffer-preserving sidecar.
 */
internal fun PlayerRuntimeController.canAttachAddonSubtitleViaSidecar(subtitle: Subtitle): Boolean {
    val mime = PlayerSubtitleUtils.mimeTypeFromUrl(subtitle.url)
    // Preserve pre-sidecar libass behavior for external ASS/SSA addons.
    if (mime == MimeTypes.TEXT_SSA && shouldKeepAssOnLibassMediaPath()) {
        return false
    }
    val format = Format.Builder().setSampleMimeType(mime).build()
    return sidecarParserFactory.supportsFormat(format)
}

internal fun PlayerRuntimeController.canAttachAddonSubtitleViaSidecar(
    url: String,
    useLibass: Boolean,
): Boolean {
    val mime = PlayerSubtitleUtils.mimeTypeFromUrl(url)
    if (mime == MimeTypes.TEXT_SSA && useLibass) return false
    return sidecarParserFactory.supportsFormat(
        Format.Builder().setSampleMimeType(mime).build(),
    )
}

/**
 * User wants libass (or the current Exo player already runs the libass pipeline).
 * In that case external ASS/SSA must not be rendered via Media3's basic SsaParser sidecar.
 */
private fun PlayerRuntimeController.shouldKeepAssOnLibassMediaPath(): Boolean {
    if (isUsingMpvEngine()) return false
    return requestedUseLibassByUser || activePlayerUsesLibass
}

internal fun canRenderLibassExternalTrack(
    hasAssHandler: Boolean,
    libassRenderMode: LibassRenderMode,
    hasActiveAssVideoEffect: Boolean,
): Boolean {
    if (!hasAssHandler) return false
    return libassRenderMode == LibassRenderMode.OVERLAY || hasActiveAssVideoEffect
}

internal fun PlayerRuntimeController.canAttachAddonSubtitleViaLibass(subtitle: Subtitle): Boolean {
    if (PlayerSubtitleUtils.mimeTypeFromUrl(subtitle.url) != MimeTypes.TEXT_SSA) return false
    if (!shouldKeepAssOnLibassMediaPath()) return false
    return canRenderLibassExternalTrack(
        hasAssHandler = _exoPlayer?.getAssHandlerCompat() != null,
        libassRenderMode = _uiState.value.libassRenderMode,
        hasActiveAssVideoEffect = activeAssVideoEffect != null,
    )
}

internal fun PlayerRuntimeController.isLibassExternalAddonSubtitleActive(): Boolean {
    return activeLibassExternalSubtitleKey != null && _uiState.value.selectedAddonSubtitle != null
}

internal fun PlayerRuntimeController.invalidateLibassOverlay() {
    val invalidate = {
        val container = exoPlayerView?.findViewById<android.widget.FrameLayout>(R.id.libass_overlay_container_gl)
        if (container != null) {
            for (index in 0 until container.childCount) {
                (container.getChildAt(index) as? AssSubtitleSurfaceView)?.invalidateSubtitles()
            }
        }
    }
    if (Looper.myLooper() == Looper.getMainLooper()) {
        invalidate()
    } else {
        mainHandler.post(invalidate)
    }
}

internal fun PlayerRuntimeController.cancelLibassAddonSubtitleLoad() {
    libassAddonSubtitleJob?.cancel()
    libassAddonSubtitleJob = null
}

internal fun PlayerRuntimeController.startLibassAddonSubtitle(subtitle: Subtitle) {
    val player = _exoPlayer ?: return
    val assHandler = player.getAssHandlerCompat() ?: return
    val subtitleKey = subtitle.url
    libassAddonSubtitleJob?.cancel()
    activeLibassExternalSubtitleKey = subtitleKey
    val loadJob = scope.launch(start = CoroutineStart.LAZY) {
        val thisJob = coroutineContext[Job]
        fun isCurrent() =
            isActive &&
                libassAddonSubtitleJob === thisJob &&
                activeLibassExternalSubtitleKey == subtitleKey &&
                _exoPlayer === player
        try {
            val rawBody = downloadSubtitleBody(subtitle.url, subtitle.lang, subtitle.headers)
            if (!isCurrent()) return@launch
            val appliedSize = withContext(Dispatchers.Default) {
                val bytes = SubtitleMojibakeSanitizer.sanitize(rawBody).toString().toByteArray(Charsets.UTF_8)
                synchronized(assHandler) {
                    // Selecting a subtitle clears the external track first, so a track that already
                    // exists for this key was written by AutoSync or a sync restore and is newer.
                    if (!isCurrent() || assHandler.hasExternalTrack()) return@withContext null
                    assHandler.setExternalTrack(bytes)
                }
                bytes.size
            }
            if (appliedSize != null && isCurrent()) {
                invalidateLibassOverlay()
                Log.d(
                    PlayerRuntimeController.TAG,
                    "Libass addon subtitle ready id=${subtitle.id} bytes=$appliedSize (buffer preserved)"
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isCurrent()) return@launch
            // Keep activeLibassExternalSubtitleKey set so an in-flight AutoSync run still targets
            // the external libass track path; re-selecting the same subtitle retries the load.
            Log.w(
                PlayerRuntimeController.TAG,
                "Libass addon subtitle failed id=${subtitle.id}: ${e.message} (buffer preserved; no media reload)"
            )
        }
    }
    libassAddonSubtitleJob = loadJob
    loadJob.start()
}

internal fun PlayerRuntimeController.stopLibassAddonSubtitle() {
    cancelLibassAddonSubtitleLoad()
    activeLibassExternalSubtitleKey = null
    val assHandler = _exoPlayer?.getAssHandlerCompat()
    if (assHandler != null) {
        // AutoSync sets the key inside this monitor when its write commits. Clearing it again under
        // the same monitor stops a commit that raced this call from leaving a stale key behind.
        synchronized(assHandler) {
            activeLibassExternalSubtitleKey = null
            assHandler.clearExternalTrack()
        }
    }
    invalidateLibassOverlay()
}

internal fun PlayerRuntimeController.isSidecarAddonSubtitleActive(): Boolean {
    return activeSidecarSubtitleKey != null && _uiState.value.selectedAddonSubtitle != null
}

internal fun PlayerRuntimeController.bindExoSubtitleView(subtitleView: SubtitleView?) {
    exoSubtitleViewRef = subtitleView?.let { WeakReference(it) }
    if (subtitleView == null && activeSidecarSubtitleKey != null) {
        // View unbound while sidecar still active; ticker will no-op until rebound.
        return
    }
    if (activeSidecarSubtitleKey != null && sidecarTimedCues.isNotEmpty()) {
        renderSidecarCuesAtCurrentPosition()
    }
}

internal fun PlayerRuntimeController.stopSidecarAddonSubtitle(
    clearView: Boolean = true,
    clearAutoSync: Boolean = true,
    clearLibassExternalTrack: Boolean = true,
) {
    sidecarSubtitleJob?.cancel()
    sidecarSubtitleJob = null
    activeSidecarSubtitleKey = null
    activeSidecarGeneration = 0L
    if (clearLibassExternalTrack) {
        stopLibassAddonSubtitle()
    }
    if (clearAutoSync) {
        AutoSyncSyncedSubtitle.clear() // AutoSync hook
        AutoSyncLibassSubtitles.clear(_exoPlayer?.getAssHandlerCompat()) // AutoSync hook
    }
    sidecarTimedCues = emptyList()
    sidecarOriginalTimedCues = emptyList()
    sidecarOriginalSubtitleKey = null
    lastSidecarCueSignature = null
    if (clearView) {
        postToSubtitleView { view ->
            view.setTag(R.id.player_view_sidecar_generation_tag, null)
            showSidecarCues(view, emptyList())
        }
    }
}

/**
 * Downloads, parses, and starts rendering [subtitle] without reloading the media source.
 * Returns false if the format is unsupported or a newer selection superseded this request.
 */
internal fun PlayerRuntimeController.startSidecarAddonSubtitle(
    subtitle: Subtitle,
    rawBodyLoader: (suspend () -> String)? = null,
): Boolean {
    if (!canAttachAddonSubtitleViaSidecar(subtitle)) return false

    val subtitleKey = subtitle.url
    val urlMimeHint = PlayerSubtitleUtils.mimeTypeFromUrl(subtitle.url)

    sidecarSubtitleJob?.cancel()
    val generation = ++sidecarGenerationCounter
    activeSidecarGeneration = generation
    AutoSyncSyncedSubtitle.clear() // AutoSync hook
    activeSidecarSubtitleKey = subtitleKey
    lastSidecarCueSignature = null
    sidecarTimedCues = emptyList()
    sidecarOriginalTimedCues = emptyList()
    sidecarOriginalSubtitleKey = null
    postToSubtitleView { view ->
        view.setTag(R.id.player_view_sidecar_generation_tag, subtitleKey)
        showSidecarCues(view, emptyList())
    }
    val loadJob = scope.launch(start = CoroutineStart.LAZY) {
        val thisJob = coroutineContext[Job]
        fun isCurrent() =
            isActive &&
                sidecarSubtitleJob === thisJob &&
                activeSidecarSubtitleKey == subtitleKey &&
                activeSidecarGeneration == generation
        try {
            val rawBody = rawBodyLoader?.invoke()
                ?: downloadSubtitleBody(subtitle.url, subtitle.lang, subtitle.headers)
            if (!isCurrent()) return@launch

            val resolvedMime = PlayerSubtitleUtils.sniffSubtitleMimeType(rawBody, subtitle.url)
            val parseResult = withContext(Dispatchers.Default) {
                parseSidecarTimedCuesRobust(rawBody, subtitle.url)
            }
            if (!isCurrent()) return@launch

            if (parseResult.cues.isEmpty()) {
                Log.w(
                    PlayerRuntimeController.TAG,
                    "Sidecar subtitle parse empty for id=${subtitle.id} " +
                        "urlMime=$urlMimeHint sniffed=$resolvedMime " +
                        "(buffer preserved; no media reload)"
                )
                // Stay on sidecar path — do not wipe progressive buffer via setMediaSource.
                activeSidecarSubtitleKey = null
                activeSidecarGeneration = 0L
                sidecarTimedCues = emptyList()
                sidecarOriginalTimedCues = emptyList()
                sidecarOriginalSubtitleKey = null
                postToSubtitleView { view ->
                    view.setTag(R.id.player_view_sidecar_generation_tag, null)
                    showSidecarCues(view, emptyList())
                }
                return@launch
            }

            sidecarOriginalTimedCues = parseResult.cues
            sidecarOriginalSubtitleKey = subtitleKey
            sidecarTimedCues = parseResult.cues
            Log.d(
                PlayerRuntimeController.TAG,
                "Sidecar subtitle ready id=${subtitle.id} cues=${parseResult.cues.size} " +
                    "mime=${parseResult.effectiveMime} source=${parseResult.source} " +
                    "(buffer preserved)"
            )

            while (isActive && isCurrent()) {
                renderSidecarCuesAtCurrentPosition()
                delay(SIDECAR_RENDER_INTERVAL_MS)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isCurrent()) return@launch
            Log.w(
                PlayerRuntimeController.TAG,
                "Sidecar subtitle failed id=${subtitle.id}: ${e.message} " +
                    "(buffer preserved; no media reload)"
            )
            activeSidecarSubtitleKey = null
            activeSidecarGeneration = 0L
            sidecarTimedCues = emptyList()
            sidecarOriginalTimedCues = emptyList()
            sidecarOriginalSubtitleKey = null
            postToSubtitleView { view ->
                view.setTag(R.id.player_view_sidecar_generation_tag, null)
                showSidecarCues(view, emptyList())
            }
            // Intentionally no attachAddonSubtitleViaMediaReload — keeps A/V buffer intact.
        }
    }
    sidecarSubtitleJob = loadJob
    loadJob.start()
    return true
}

/** Identifies one attachment of [url]; changes whenever the sidecar restarts or stops. */
internal fun PlayerRuntimeController.currentSidecarGenerationFor(url: String): Long? =
    activeSidecarGeneration.takeIf { activeSidecarSubtitleKey == url && it != 0L }

/**
 * Replaces the cues of the attached subtitle with already-parsed [cues], switching the
 * attachment to [newUrl], only if [expectedCurrentUrl] (and [expectedGeneration]) is still
 * the active attachment. Keeps the buffer and avoids re-downloading or re-parsing.
 */
internal fun PlayerRuntimeController.commitPreparedSidecarSubtitle(
    expectedCurrentUrl: String,
    newUrl: String,
    cues: List<CuesWithTiming>,
    expectedGeneration: Long? = null,
    originalCues: List<CuesWithTiming>? = null,
    replaceLoadJob: Boolean = false,
): Boolean {
    if (cues.isEmpty() || activeSidecarSubtitleKey != expectedCurrentUrl) return false
    if (expectedGeneration != null && activeSidecarGeneration != expectedGeneration) return false

    val urlChanged = newUrl != expectedCurrentUrl
    // Same-URL commits keep the generation (audio sync relies on it), but the caller can ask to
    // stop the original load job so a parse still in flight cannot overwrite these cues.
    val restartRender = urlChanged || replaceLoadJob
    if (restartRender) sidecarSubtitleJob?.cancel()
    if (urlChanged) {
        activeSidecarSubtitleKey = newUrl
        activeSidecarGeneration = ++sidecarGenerationCounter
    }

    val committedGeneration = activeSidecarGeneration
    if (originalCues != null) {
        sidecarOriginalTimedCues = originalCues
        sidecarOriginalSubtitleKey = newUrl
    } else if (urlChanged) {
        sidecarOriginalTimedCues = emptyList()
        sidecarOriginalSubtitleKey = null
    }
    sidecarTimedCues = cues
    lastSidecarCueSignature = null
    postToSubtitleView { view ->
        view.setTag(R.id.player_view_sidecar_generation_tag, newUrl)
    }
    renderSidecarCuesAtCurrentPosition()

    if (restartRender) {
        sidecarSubtitleJob = scope.launch {
            while (
                isActive &&
                activeSidecarSubtitleKey == newUrl &&
                activeSidecarGeneration == committedGeneration
            ) {
                renderSidecarCuesAtCurrentPosition()
                delay(SIDECAR_RENDER_INTERVAL_MS)
            }
        }
    }
    return true
}

/**
 * Starts sidecar rendering immediately from already-prepared [cues] without clearing
 * [AutoSyncSyncedSubtitle] or re-downloading/re-parsing. Used when transitioning from
 * an empty sidecar or cross-format libass track into a synchronized sidecar track.
 */
internal fun PlayerRuntimeController.startPreparedSidecarSubtitle(
    newUrl: String,
    cues: List<CuesWithTiming>,
    originalCues: List<CuesWithTiming>,
): Boolean {
    if (cues.isEmpty()) return false
    sidecarSubtitleJob?.cancel()
    val generation = ++sidecarGenerationCounter
    activeSidecarGeneration = generation
    activeSidecarSubtitleKey = newUrl
    sidecarOriginalTimedCues = originalCues
    sidecarOriginalSubtitleKey = newUrl
    sidecarTimedCues = cues
    lastSidecarCueSignature = null
    postToSubtitleView { view ->
        view.setTag(R.id.player_view_sidecar_generation_tag, newUrl)
    }
    renderSidecarCuesAtCurrentPosition()
    sidecarSubtitleJob = scope.launch {
        while (
            isActive &&
            activeSidecarSubtitleKey == newUrl &&
            activeSidecarGeneration == generation
        ) {
            renderSidecarCuesAtCurrentPosition()
            delay(SIDECAR_RENDER_INTERVAL_MS)
        }
    }
    return true
}

internal fun PlayerRuntimeController.renderSidecarCuesAtCurrentPosition() {
    val cues = sidecarTimedCues
    if (cues.isEmpty() || activeSidecarSubtitleKey == null) return
    val player = _exoPlayer ?: return
    val positionUs = (
        player.currentPosition.coerceAtLeast(0L) * 1_000L +
            audioDelayUs.get() -
            subtitleDelayUs.get()
        ).coerceAtLeast(0L)
    val active = collectActiveSidecarCues(cues, positionUs)
    val stripSdh = currentPlayerSettingsForReport.subtitleStyle.stripSdh
    // Sign before sanitising, filtering and merging to skip that work while cues are
    // unchanged. stripSdh is included because it changes what filtering removes.
    val signature = activeCueSignature(active, stripSdh)
    if (signature == lastSidecarCueSignature) return
    lastSidecarCueSignature = signature
    val sanitized = active.map { SubtitleMojibakeSanitizer.sanitizeCue(it) }
    val filtered = if (stripSdh) SubtitleSdhFilter.filterCues(sanitized) else sanitized
    val merged = PlayerSubtitleUtils.mergeOverlappingCues(filtered)
    val currentKey = activeSidecarSubtitleKey ?: return
    val currentGeneration = activeSidecarGeneration.takeIf { it != 0L } ?: return
    postToSubtitleView { view ->
        if (
            activeSidecarSubtitleKey == currentKey &&
            activeSidecarGeneration == currentGeneration &&
            view.getTag(R.id.player_view_sidecar_generation_tag) == currentKey
        ) {
            showSidecarCues(view, merged)
        }
    }
}

private fun PlayerRuntimeController.showSidecarCues(view: SubtitleView, cues: List<Cue>) {
    view.setCues(presentExoCues(cues))
    subtitleCueTracker.update(cues)
}

private fun PlayerRuntimeController.postToSubtitleView(block: (SubtitleView) -> Unit) {
    val view = exoSubtitleViewRef?.get() ?: return
    if (Looper.myLooper() == Looper.getMainLooper()) {
        block(view)
    } else {
        mainHandler.post {
            exoSubtitleViewRef?.get()?.let(block)
        }
    }
}

internal data class SidecarParseResult(
    val cues: List<CuesWithTiming>,
    val effectiveMime: String,
    val source: String
)

/**
 * Tries Media3 parsers across sniffed + common mime types, then a lenient SRT/VTT fallback.
 */
internal fun parseSidecarTimedCuesRobust(rawText: String, sourceUrl: String): SidecarParseResult {
    val cleaned = SubtitleMojibakeSanitizer.sanitize(rawText.replace("\uFEFF", "")).toString()
    val candidates = PlayerSubtitleUtils.sidecarMimeCandidates(cleaned, sourceUrl)
    for (mime in candidates) {
        val parsed = parseSidecarTimedCuesWithMime(cleaned, mime)
        if (parsed.isNotEmpty()) {
            val fixed = PlayerSubtitleRtlFix.fixTimedCues(parsed)
            val normalized = if (mime == MimeTypes.TEXT_VTT) normalizeTimedCuePositions(fixed) else fixed
            return SidecarParseResult(
                normalized,
                mime,
                source = "media3"
            )
        }
    }

    val lenient = parseSidecarTimedCuesLenient(cleaned, sourceUrl)
    if (lenient.isNotEmpty()) {
        val mime = PlayerSubtitleUtils.sniffSubtitleMimeType(cleaned, sourceUrl)
        val fixed = PlayerSubtitleRtlFix.fixTimedCues(lenient)
        val normalized = if (mime == MimeTypes.TEXT_VTT) normalizeTimedCuePositions(fixed) else fixed
        return SidecarParseResult(
            normalized,
            mime,
            source = "lenient"
        )
    }

    return SidecarParseResult(
        cues = emptyList(),
        effectiveMime = candidates.firstOrNull() ?: MimeTypes.APPLICATION_SUBRIP,
        source = "none"
    )
}

private fun normalizeTimedCuePositions(cues: List<CuesWithTiming>): List<CuesWithTiming> {
    return cues.map { entry ->
        val normalized = entry.cues.map { PlayerSubtitleUtils.normalizeBottomCuePosition(it) }
        val durationUs = when {
            entry.durationUs != C.TIME_UNSET -> entry.durationUs
            entry.endTimeUs != C.TIME_UNSET && entry.startTimeUs != C.TIME_UNSET ->
                (entry.endTimeUs - entry.startTimeUs).coerceAtLeast(1L)
            else -> C.TIME_UNSET
        }
        CuesWithTiming(normalized, entry.startTimeUs, durationUs)
    }
}

private fun parseSidecarTimedCuesWithMime(rawText: String, mimeType: String): List<CuesWithTiming> {
    val format = Format.Builder().setSampleMimeType(mimeType).build()
    if (!sidecarParserFactory.supportsFormat(format)) return emptyList()
    return try {
        val parser = sidecarParserFactory.create(format)
        val data = rawText.toByteArray(Charsets.UTF_8)
        val out = ArrayList<CuesWithTiming>(256)
        parser.parse(data, SubtitleParser.OutputOptions.allCues()) { cueGroup ->
            if (cueGroup.startTimeUs != C.TIME_UNSET) {
                out.add(cueGroup)
            }
        }
        out.sortBy { it.startTimeUs }
        out
    } catch (e: Exception) {
        Log.d(
            PlayerRuntimeController.TAG,
            "Sidecar Media3 parse failed mime=$mimeType: ${e.message}"
        )
        emptyList()
    }
}

/**
 * Lenient SRT/VTT path using [PlayerSubtitleCueParser] when Media3 rejects slightly malformed files.
 * Uses each cue's exact [SubtitleSyncCue.endTimeMs] (not stretched to the next cue start).
 */
internal fun parseSidecarTimedCuesLenient(rawText: String, sourceUrl: String): List<CuesWithTiming> {
    val syncCues = try {
        PlayerSubtitleCueParser.parseFromText(rawText, sourceUrl)
            .filter { it.text.isNotBlank() && it.startTimeMs >= 0L }
    } catch (_: Exception) {
        emptyList()
    }
    if (syncCues.isEmpty()) return emptyList()

    val out = ArrayList<CuesWithTiming>(syncCues.size)
    for (i in syncCues.indices) {
        val startUs = syncCues[i].startTimeMs * 1_000L
        val endUs = (syncCues[i].endTimeMs * 1_000L).coerceAtLeast(startUs + 1L)
        val durationUs = (endUs - startUs).coerceAtLeast(1L)
        val cue = Cue.Builder().setText(syncCues[i].text).build()
        out.add(CuesWithTiming(listOf(cue), startUs, durationUs))
    }
    // collectActiveSidecarCues stops at the first cue starting after the playhead, so the list
    // has to be ordered. PlayerSubtitleCueParser emits cues in file order.
    out.sortBy { it.startTimeUs }
    return out
}

/** [cues] must be ordered by [CuesWithTiming.startTimeUs]; the scan stops at the first later cue. */
internal fun collectActiveSidecarCues(
    cues: List<CuesWithTiming>,
    positionUs: Long
): List<Cue> {
    if (cues.isEmpty()) return emptyList()
    val active = ArrayList<Cue>(4)
    for (entry in cues) {
        if (entry.startTimeUs > positionUs) break
        val end = when {
            entry.endTimeUs != C.TIME_UNSET -> entry.endTimeUs
            entry.durationUs != C.TIME_UNSET -> entry.startTimeUs + entry.durationUs
            else -> Long.MAX_VALUE
        }
        if (positionUs < end) {
            active.addAll(entry.cues)
        }
    }
    return active
}

internal fun activeCueSignature(cues: List<Cue>, stripSdh: Boolean): Long {
    if (cues.isEmpty()) return if (stripSdh) EMPTY_CUE_SIGNATURE_SDH else EMPTY_CUE_SIGNATURE
    var hash = cues.size.toLong()
    hash = 31L * hash + if (stripSdh) 1L else 0L
    for (cue in cues) {
        hash = 31L * hash + (cue.text?.hashCode()?.toLong() ?: 0L)
        hash = 31L * hash + cue.line.toBits().toLong()
        hash = 31L * hash + cue.position.toBits().toLong()
        hash = 31L * hash + cue.lineAnchor.toLong()
        hash = 31L * hash + cue.positionAnchor.toLong()
        hash = 31L * hash + cue.size.toBits().toLong()
    }
    return hash
}

private const val SIDECAR_RENDER_INTERVAL_MS = 100L
private const val EMPTY_CUE_SIGNATURE = 0x4E5556494FL // "NUVIO"
private const val EMPTY_CUE_SIGNATURE_SDH = 0x4E5556494F01L
