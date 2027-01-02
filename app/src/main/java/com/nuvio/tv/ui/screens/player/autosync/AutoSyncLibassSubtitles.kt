@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player.autosync

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import com.nuvio.tv.libass.media.AssHandler
import com.nuvio.tv.libass.media.parser.AssFullSubtitleParser
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal enum class LibassTrackWriteMode {
    EXTERNAL_TRACK,
    REPLACE_TRACK,
}

internal fun selectLibassTrackWriteMode(
    preferExternalTrack: Boolean,
    hasExternalTrack: Boolean,
): LibassTrackWriteMode =
    if (preferExternalTrack || hasExternalTrack) {
        LibassTrackWriteMode.EXTERNAL_TRACK
    } else {
        LibassTrackWriteMode.REPLACE_TRACK
    }

/**
 * AutoSync for ASS/SSA add-on subtitles that libass draws.
 *
 * libass keeps the whole subtitle file in its own track, so AutoSync cannot retime cues the way it
 * does for the sidecar renderer. Instead [AssHandler.setExternalTrack] (buffer-preserving external
 * path) or [AssHandler.replaceTrack] (MediaSource-attached path) swaps the track for a copy whose
 * Dialogue Start/End times are rewritten. Styles, fonts, positioning and effects are untouched,
 * and the media source is not reloaded.
 *
 * The retimed copy is also remembered per track id, so if Media3 loads that subtitle again (a media
 * reload of the same stream) libass gets the synced copy instead of the original. It is forgotten
 * whenever the add-on sidecar state resets (another subtitle, a new stream).
 */
internal object AutoSyncLibassSubtitles {
    private val retimedByHandler =
        Collections.synchronizedMap(WeakHashMap<AssHandler, MutableMap<String, ByteArray>>())

    /** The ids libass registered external ASS/SSA tracks under, as Media3 handed them over. */
    private val trackIdsByHandler =
        Collections.synchronizedMap(WeakHashMap<AssHandler, MutableSet<String>>())

    /** Wraps libass's parser for external ASS/SSA files; every other parser is returned as is. */
    fun wrapParser(assHandler: AssHandler, format: Format, parser: SubtitleParser): SubtitleParser {
        if (parser !is AssFullSubtitleParser) return parser
        val trackId = format.id ?: return parser
        synchronized(trackIdsByHandler) {
            trackIdsByHandler.getOrPut(assHandler) { ConcurrentHashMap.newKeySet() }.add(trackId)
        }
        return RetimedAssSubtitleParser(parser) { retimedBody(assHandler, trackId) }
    }

    /**
     * Pre-registers [retimedText] under [trackId] so a concurrent or subsequent Media3 parser load
     * serves the synchronized copy instead of overwriting it with the plain file.
     */
    fun remember(assHandler: AssHandler, trackId: String, retimedText: String): String {
        val bytes = retimedText.toByteArray(Charsets.UTF_8)
        val libassTrackId = libassTrackId(trackId, trackIdsByHandler[assHandler].orEmpty())
        synchronized(retimedByHandler) {
            retimedByHandler.getOrPut(assHandler) { ConcurrentHashMap() }[libassTrackId] = bytes
        }
        return libassTrackId
    }

    /**
     * Shows [retimedText] in place of the active libass add-on subtitle. Writes through
     * [AssHandler.setExternalTrack] when [preferExternalTrack] or [AssHandler.hasExternalTrack] is
     * true, and [AssHandler.replaceTrack] otherwise, on AutoSync's background dispatcher.
     *
     * Returns true if the write committed, even when the coroutine is cancelled right after it, so
     * the caller can finish a write that already shows. Returns false if [shouldCommit] rejected
     * under the [assHandler] monitor, and throws if the coroutine was cancelled before the write.
     * [onCommitted] runs inside the same monitor only after the write succeeds.
     *
     * With [preRegister], the copy is remembered before the write so a Media3 load of the same
     * track that runs meanwhile serves it, and the previously remembered copy is put back if the
     * write does not commit.
     */
    suspend fun apply(
        assHandler: AssHandler,
        trackId: String,
        retimedText: String,
        preferExternalTrack: Boolean = false,
        preRegister: Boolean = false,
        shouldCommit: () -> Boolean = { true },
        onCommitted: () -> Unit = {},
    ): Boolean = writeTrack(
        assHandler = assHandler,
        trackId = trackId,
        bytes = retimedText.toByteArray(Charsets.UTF_8),
        rememberRetimed = true,
        preRegister = preRegister,
        preferExternalTrack = preferExternalTrack,
        shouldCommit = shouldCommit,
        onCommitted = onCommitted,
    )

    /**
     * The id libass knows [trackId] by: the subtitle configuration id itself, or that id behind a
     * prefix Media3 added. Falls back to [trackId] before Media3 handed the track to libass.
     */
    internal fun libassTrackId(trackId: String, knownIds: Collection<String>): String =
        knownIds.firstOrNull { it == trackId }
            ?: knownIds.firstOrNull { it.endsWith(":$trackId") }
            ?: trackId

    suspend fun restoreOriginal(
        assHandler: AssHandler,
        trackId: String,
        originalText: String,
        preferExternalTrack: Boolean = false,
        shouldCommit: () -> Boolean = { true },
        onCommitted: () -> Unit = {},
    ): Boolean = writeTrack(
        assHandler = assHandler,
        trackId = trackId,
        bytes = originalText.toByteArray(Charsets.UTF_8),
        rememberRetimed = false,
        preRegister = false,
        preferExternalTrack = preferExternalTrack,
        shouldCommit = shouldCommit,
        onCommitted = onCommitted,
    )

    private suspend fun writeTrack(
        assHandler: AssHandler,
        trackId: String,
        bytes: ByteArray,
        rememberRetimed: Boolean,
        preRegister: Boolean,
        preferExternalTrack: Boolean,
        shouldCommit: () -> Boolean,
        onCommitted: () -> Unit,
    ): Boolean {
        val libassTrackId = libassTrackId(trackId, trackIdsByHandler[assHandler].orEmpty())
        val format = Format.Builder()
            .setId(libassTrackId)
            .setSampleMimeType(MimeTypes.TEXT_SSA)
            .build()
        val previous = if (preRegister) putRetimed(assHandler, libassTrackId, bytes) else null
        var committed = false
        try {
            withContext(AutomaticSubtitleSync.autoSyncDispatcher) {
                synchronized(assHandler) {
                    if (!isActive || !shouldCommit()) return@withContext
                    when (selectLibassTrackWriteMode(preferExternalTrack, assHandler.hasExternalTrack())) {
                        LibassTrackWriteMode.EXTERNAL_TRACK -> assHandler.setExternalTrack(bytes)
                        LibassTrackWriteMode.REPLACE_TRACK -> assHandler.replaceTrack(format, bytes)
                    }
                    synchronized(retimedByHandler) {
                        if (rememberRetimed) {
                            retimedByHandler.getOrPut(assHandler) { ConcurrentHashMap() }[libassTrackId] = bytes
                        } else {
                            retimedByHandler[assHandler]?.remove(libassTrackId)
                        }
                    }
                    committed = true
                    onCommitted()
                }
            }
        } catch (cancelled: CancellationException) {
            if (!committed) throw cancelled
        } finally {
            if (preRegister && !committed) restoreRetimed(assHandler, libassTrackId, bytes, previous)
        }
        return committed
    }

    private fun putRetimed(assHandler: AssHandler, libassTrackId: String, bytes: ByteArray): ByteArray? =
        synchronized(retimedByHandler) {
            retimedByHandler.getOrPut(assHandler) { ConcurrentHashMap() }.put(libassTrackId, bytes)
        }

    /** Puts [previous] back under [libassTrackId] unless something replaced [bytes] meanwhile. */
    private fun restoreRetimed(
        assHandler: AssHandler,
        libassTrackId: String,
        bytes: ByteArray,
        previous: ByteArray?,
    ) {
        synchronized(retimedByHandler) {
            val byTrack = retimedByHandler[assHandler] ?: return
            if (byTrack[libassTrackId] !== bytes) return
            if (previous == null) byTrack.remove(libassTrackId) else byTrack[libassTrackId] = previous
        }
    }

    fun clear(assHandler: AssHandler?) {
        if (assHandler == null) return
        retimedByHandler.remove(assHandler)
    }

    internal fun retimedBody(assHandler: AssHandler, trackId: String): ByteArray? =
        synchronized(retimedByHandler) { retimedByHandler[assHandler]?.get(trackId) }
}

/** Feeds libass the synced copy of a subtitle when Media3 loads it after AutoSync applied it. */
internal class RetimedAssSubtitleParser(
    private val delegate: SubtitleParser,
    private val retimedBody: () -> ByteArray?,
) : SubtitleParser {
    override fun parse(
        data: ByteArray,
        offset: Int,
        length: Int,
        outputOptions: SubtitleParser.OutputOptions,
        output: Consumer<CuesWithTiming>,
    ) {
        val retimed = retimedBody()
        if (retimed == null) {
            delegate.parse(data, offset, length, outputOptions, output)
        } else {
            delegate.parse(retimed, 0, retimed.size, outputOptions, output)
        }
    }

    override fun reset() = delegate.reset()

    override fun getCueReplacementBehavior(): Int = delegate.cueReplacementBehavior
}
