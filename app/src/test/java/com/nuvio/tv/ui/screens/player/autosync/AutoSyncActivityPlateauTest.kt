package com.nuvio.tv.ui.screens.player.autosync

import com.nuvio.tv.ui.screens.player.SubtitleSyncCue
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dense dialogue where the embedded track holds each line until the next one starts, so a run of
 * neighbouring delays overlaps equally well. The right delay is the one where line starts meet.
 */
class AutoSyncActivityPlateauTest {
    @Test
    fun delayOnlyPicksLineStartsInsideOverlapPlateau() {
        for (delayMs in listOf(0L, 2_300L, -4_100L)) {
            val (reference, target) = plateauPair(delayMs)
            for (relaxed in listOf(false, true)) {
                val alignment = checkNotNull(
                    AutoSyncTimelineRetimer.findDelayOnlyAlignment(
                        reference,
                        target,
                        allowAmbiguousMargin = relaxed,
                    ),
                ) { "delay $delayMs relaxed=$relaxed found no alignment" }
                assertTrue(
                    "delay $delayMs relaxed=$relaxed picked ${alignment.offsetMs}",
                    abs(alignment.offsetMs - delayMs) <= 100.0,
                )
            }
        }
    }

    @Test
    fun retimeLandsOnLineStartsInsideOverlapPlateau() {
        for (delayMs in listOf(0L, 2_300L, -4_100L)) {
            val (reference, target) = plateauPair(delayMs)
            val result = checkNotNull(
                AutoSyncTimelineRetimer.retime(reference, target, 1.0, 0.0, discoverAlignment = true),
            ) { "delay $delayMs not retimed" }
            assertTrue("delay $delayMs not confident", result.confident)
            val shift = result.cues.first().startTimeMs - result.cues.first().originalStartTimeMs
            assertTrue("delay $delayMs shifted by $shift", abs(shift - delayMs) <= 100L)
        }
    }

    @Test
    fun retimeRecoversUnitScaleWhenDenseEstimatedEndSdhSaturatesActivity() {
        val random = Random(42)
        val reference = ArrayList<SubtitleSyncCue>(1_050)
        val target = ArrayList<SubtitleSyncCue>(900)
        var t = 4_000L
        for (i in 0 until 1_020) {
            // Occasional scene pauses (~10% silence) like a dialogue-dense TV episode,
            // while intra-scene gaps stay under 4s so estimated MKV ends saturate activity.
            val gap = if (i > 0 && i % 35 == 0) {
                6_500L + random.nextInt(4_500)
            } else {
                1_400L + random.nextInt(1_900)
            }
            val nextStart = t + gap
            val realDur = minOf(gap - 100L, 1_100L + random.nextInt(1_300))
            val estEnd = minOf(nextStart, t + 4_000L).coerceAtLeast(t + 100L)
            val isSdhOnly = i % 8 == 3
            reference += SubtitleSyncCue(t, estEnd, if (isSdhOnly) "[music]" else "line $i")
            if (!isSdhOnly) {
                target += SubtitleSyncCue(t, t + realDur, "translated $i")
            }
            t = nextStart
        }
        val estimatedStarts = reference.mapTo(hashSetOf()) { it.startTimeMs }
        val result = checkNotNull(
            AutoSyncTimelineRetimer.retime(
                reference = reference,
                target = target,
                coarseScale = 1.0,
                coarseInterceptMs = 0.0,
                discoverAlignment = true,
                allowAmbiguousDelayOnlyMargin = true,
                referenceEstimatedEndStartsMs = estimatedStarts,
            ),
        ) { "dense estimated-end SDH pair returned null" }
        assertTrue(
            "expected confident lock, got rejectReason=${result.rejectReason} scale=${result.alignmentScale} margin=${result.activityMargin}",
            result.confident,
        )
        assertTrue("expected scale 1.0, got ${result.alignmentScale}", abs(result.alignmentScale - 1.0) < 1e-6)
        val shift = result.cues.first().startTimeMs - result.cues.first().originalStartTimeMs
        assertTrue("expected ~0ms shift, got $shift", abs(shift) <= 100L)
    }

    @Test
    fun denseEstimatedEndSdhFallbackRejectsUnrelatedTiming() {
        val random = Random(99)
        val reference = ArrayList<SubtitleSyncCue>(1_050)
        val decoy = ArrayList<SubtitleSyncCue>(900)
        var tRef = 4_000L
        var tDecoy = 4_000L
        for (i in 0 until 1_020) {
            val refGap = if (i > 0 && i % 35 == 0) 7_000L + random.nextInt(4_000) else 1_400L + random.nextInt(1_900)
            val estEnd = minOf(tRef + refGap, tRef + 4_000L).coerceAtLeast(tRef + 100L)
            reference += SubtitleSyncCue(tRef, estEnd, "ref $i")
            tRef += refGap
            if (i < 880) {
                val decoyGap = if (i > 0 && i % 29 == 0) 8_000L + random.nextInt(5_000) else 1_600L + random.nextInt(2_200)
                val dur = minOf(decoyGap - 100L, 1_100L + random.nextInt(1_400))
                decoy += SubtitleSyncCue(tDecoy, tDecoy + dur, "decoy $i")
                tDecoy += decoyGap
            }
        }
        val estimatedStarts = reference.mapTo(hashSetOf()) { it.startTimeMs }
        val result = AutoSyncTimelineRetimer.retime(
            reference = reference,
            target = decoy,
            coarseScale = 1.0,
            coarseInterceptMs = 0.0,
            discoverAlignment = true,
            allowAmbiguousDelayOnlyMargin = true,
            referenceEstimatedEndStartsMs = estimatedStarts,
        )
        assertTrue("unrelated decoy must not lock confidently", result == null || !result.confident)
    }

    private fun plateauPair(
        delayMs: Long,
        seed: Int = 7,
    ): Pair<List<SubtitleSyncCue>, List<SubtitleSyncCue>> {
        val random = Random(seed)
        val reference = ArrayList<SubtitleSyncCue>()
        val target = ArrayList<SubtitleSyncCue>()
        var blockStart = 20_000L
        repeat(40) {
            reference += SubtitleSyncCue(blockStart - 1_500L, blockStart, "Hey!")
            val lines = 3 + random.nextInt(4)
            var start = blockStart
            for (i in 0 until lines) {
                val length = 1_600L + random.nextInt(1_400)
                val next = start + length + 300L + random.nextInt(500)
                target += SubtitleSyncCue(start - delayMs, start - delayMs + length, "line")
                reference += SubtitleSyncCue(start, if (i == lines - 1) start + length else next, "line")
                start = next
            }
            blockStart = start + 6_000L + random.nextInt(9_000)
        }
        return reference to target
    }
}
