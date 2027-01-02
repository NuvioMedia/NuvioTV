package com.nuvio.tv.ui.screens.player.autosync

import android.util.Log
import androidx.media3.common.C
import androidx.media3.extractor.text.CuesWithTiming
import com.nuvio.tv.ui.screens.player.PlayerRuntimeController
import com.nuvio.tv.ui.screens.player.canAttachAddonSubtitleViaSidecar
import com.nuvio.tv.ui.screens.player.commitPreparedSidecarSubtitle
import com.nuvio.tv.ui.screens.player.downloadSubtitleBody
import com.nuvio.tv.ui.screens.player.parseSidecarTimedCuesRobust
import com.nuvio.tv.ui.screens.player.startPreparedSidecarSubtitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "NuvioAutoSyncSidecar"
private const val DIRECT_INDEX_TOLERANCE_MS = 50L

internal data class PreparedAutoSyncSidecar(
    val url: String,
    val originalCues: List<CuesWithTiming>,
    val retimedCues: List<CuesWithTiming>,
)

/**
 * Prepares retimed sidecar cues off the main thread from the original subtitle payload
 * (never from already-retimed [PlayerRuntimeController.sidecarTimedCues]).
 */
internal suspend fun prepareAutoSyncSidecar(
    sidecar: PlayerRuntimeController,
    url: String,
    headers: Map<String, String>,
    rawBody: String?,
    useLibass: Boolean,
    timeline: AutoSyncTimelineRetimeResult,
): PreparedAutoSyncSidecar? {
    if (!timeline.confident) return null
    if (!sidecar.canAttachAddonSubtitleViaSidecar(url, useLibass)) return null

    return try {
        val originalCues: List<CuesWithTiming> = when {
            rawBody != null -> withContext(AutomaticSubtitleSync.autoSyncDispatcher) {
                parseSidecarTimedCuesRobust(rawBody, url).cues
            }
            sidecar.sidecarOriginalSubtitleKey == url && sidecar.sidecarOriginalTimedCues.isNotEmpty() ->
                sidecar.sidecarOriginalTimedCues
            else -> {
                val downloaded = withContext(Dispatchers.IO) {
                    sidecar.downloadSubtitleBody(url = url, headers = headers)
                }
                withContext(AutomaticSubtitleSync.autoSyncDispatcher) {
                    parseSidecarTimedCuesRobust(downloaded, url).cues
                }
            }
        }
        if (originalCues.isEmpty()) return null
        val retimed = withContext(AutomaticSubtitleSync.autoSyncDispatcher) {
            retimeSidecarTimedCues(originalCues, timeline)
        }
        if (retimed.isEmpty()) null else PreparedAutoSyncSidecar(url, originalCues, retimed)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: Exception) {
        Log.w(TAG, "sidecar preparation failed: ${error.message}")
        null
    }
}

/**
 * Commits [prepared] cues on the player thread while preserving the active track on any mismatch.
 * If the sidecar was not yet attached (e.g. original download failed or cross-format swap),
 * starts directly from [prepared] without clearing AutoSync state.
 */
internal fun commitAutoSyncSidecar(
    sidecar: PlayerRuntimeController,
    expectedCurrentUrl: String,
    expectedGeneration: Long?,
    prepared: PreparedAutoSyncSidecar,
): Boolean {
    if (sidecar.activeSidecarSubtitleKey == null) {
        return sidecar.startPreparedSidecarSubtitle(
            newUrl = prepared.url,
            cues = prepared.retimedCues,
            originalCues = prepared.originalCues,
        )
    }
    return sidecar.commitPreparedSidecarSubtitle(
        expectedCurrentUrl = expectedCurrentUrl,
        newUrl = prepared.url,
        cues = prepared.retimedCues,
        expectedGeneration = expectedGeneration,
        originalCues = prepared.originalCues,
        // The original selection may still be parsing; it must not overwrite the synced cues.
        replaceLoadJob = true,
    )
}

private fun retimeSidecarTimedCuesByIndexIfCompatible(
    source: List<CuesWithTiming>,
    timeline: AutoSyncTimelineRetimeResult,
): List<CuesWithTiming>? {
    if (source.size != timeline.cues.size || source.isEmpty()) return null

    val out = ArrayList<CuesWithTiming>(source.size)
    for (index in source.indices) {
        val entry = source[index]
        if (entry.startTimeUs == C.TIME_UNSET) return null

        val originalStartMs = entry.startTimeUs / 1_000L
        val originalEndMs = when {
            entry.endTimeUs != C.TIME_UNSET -> entry.endTimeUs / 1_000L
            entry.durationUs != C.TIME_UNSET -> originalStartMs + entry.durationUs / 1_000L
            else -> return null
        }.coerceAtLeast(originalStartMs + 1L)

        val retimedCue = timeline.cues[index]
        if (
            kotlin.math.abs(originalStartMs - retimedCue.originalStartTimeMs) > DIRECT_INDEX_TOLERANCE_MS ||
            kotlin.math.abs(originalEndMs - retimedCue.originalEndTimeMs) > DIRECT_INDEX_TOLERANCE_MS
        ) {
            return null
        }

        val startMs = retimedCue.startTimeMs.coerceAtLeast(0L)
        val endMs = retimedCue.endTimeMs.coerceAtLeast(startMs + 1L)
        out += CuesWithTiming(
            entry.cues,
            startMs * 1_000L,
            (endMs - startMs) * 1_000L,
        )
    }

    clampIntroducedSidecarOverlaps(source, out)
    return out
}

private fun clampIntroducedSidecarOverlaps(
    source: List<CuesWithTiming>,
    out: MutableList<CuesWithTiming>,
) {
    for (index in 0 until out.lastIndex) {
        val sourceCurrent = source[index]
        val sourceNext = source[index + 1]
        if (sourceCurrent.startTimeUs == C.TIME_UNSET || sourceNext.startTimeUs == C.TIME_UNSET) continue

        val sourceCurrentEndUs = when {
            sourceCurrent.endTimeUs != C.TIME_UNSET -> sourceCurrent.endTimeUs
            sourceCurrent.durationUs != C.TIME_UNSET -> sourceCurrent.startTimeUs + sourceCurrent.durationUs
            else -> continue
        }
        if (sourceCurrentEndUs > sourceNext.startTimeUs) continue

        val current = out[index]
        val next = out[index + 1]
        if (current.startTimeUs == C.TIME_UNSET || next.startTimeUs == C.TIME_UNSET) continue
        val currentEndUs = when {
            current.endTimeUs != C.TIME_UNSET -> current.endTimeUs
            current.durationUs != C.TIME_UNSET -> current.startTimeUs + current.durationUs
            else -> continue
        }
        if (currentEndUs > next.startTimeUs && next.startTimeUs > current.startTimeUs) {
            out[index] = CuesWithTiming(
                current.cues,
                current.startTimeUs,
                (next.startTimeUs - current.startTimeUs).coerceAtLeast(1L),
            )
        }
    }
}

private fun retimeSidecarTimedCues(
    source: List<CuesWithTiming>,
    timeline: AutoSyncTimelineRetimeResult,
): List<CuesWithTiming> {
    retimeSidecarTimedCuesByIndexIfCompatible(source, timeline)?.let { direct ->
        Log.d(TAG, "retime mapped sidecar=${source.size} mapping=direct-index")
        return direct
    }

    val mapper = AutoSyncTimelineTimeMapper(timeline)

    val out = ArrayList<CuesWithTiming>(source.size)
    source.forEach { entry ->
        if (entry.startTimeUs == C.TIME_UNSET) {
            out += entry
            return@forEach
        }

        val originalStartMs = entry.startTimeUs / 1_000L
        val originalEndMs = when {
            entry.endTimeUs != C.TIME_UNSET -> entry.endTimeUs / 1_000L
            entry.durationUs != C.TIME_UNSET ->
                originalStartMs + entry.durationUs / 1_000L
            else -> originalStartMs + 1L
        }.coerceAtLeast(originalStartMs + 1L)

        val startMs = mapper.mapStartMs(originalStartMs)
        val endMs = mapper.mapEndMs(originalEndMs).coerceAtLeast(startMs + 1L)
        out += CuesWithTiming(
            entry.cues,
            startMs * 1_000L,
            (endMs - startMs) * 1_000L,
        )
    }

    clampIntroducedSidecarOverlaps(source, out)

    Log.d(
        TAG,
        "retime mapped sidecar=${source.size} " +
            "boundaryMapped=${mapper.boundaryMapped} affineFallback=${mapper.affineFallback}",
    )
    return out
}
