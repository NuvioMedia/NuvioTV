package com.nuvio.tv.ui.screens.player.iec

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class IecKeepAliveTest {

    private val clock = longArrayOf(0L)

    @Before
    fun setUp() {
        LiveDirectAudioPlayback.resetForTest()
    }

    @After
    fun tearDown() {
        LiveDirectAudioPlayback.resetForTest()
    }

    @Test
    fun paddingOnlyFrame_carriesTheMatCodesAndNothingElse() {
        val frame = TrueHdMatPacker.paddingOnlyFrame()
        assertEquals(TrueHdMatPacker.MAT_BUFFER_SIZE, frame.size)
        assertRange(frame, 8, TrueHdMatPacker.MAT_START_CODE)
        assertRange(frame, 30716, TrueHdMatPacker.MAT_MIDDLE_CODE)
        assertRange(frame, TrueHdMatPacker.MAT_BUFFER_SIZE - 24, TrueHdMatPacker.MAT_END_CODE)
        val codes = (8 until 28) + (30716 until 30728) + ((TrueHdMatPacker.MAT_BUFFER_SIZE - 24) until TrueHdMatPacker.MAT_BUFFER_SIZE)
        for (i in frame.indices) {
            if (i !in codes) assertEquals("byte $i", 0, frame[i].toInt())
        }
        val wrapped = Iec61937Packer.packTrueHdInPlace(TrueHdMatPacker.paddingOnlyFrame())
        val header = ByteBuffer.wrap(wrapped).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(Iec61937Packer.PREAMBLE1, header.getShort(0))
        assertEquals(Iec61937Packer.PREAMBLE2, header.getShort(2))
        assertEquals(Iec61937Packer.TYPE_TRUEHD, header.getShort(4).toInt())
    }

    // One frame per millisecond makes the gap boundaries easy to read.
    private fun IecKeepAliveLedger.contentUsAtMs(ms: Long) =
        contentDurationUs(anchorFrame = 0L, playedUs = ms * 1_000L, sampleRate = 1_000)

    @Test
    fun ledger_skipsFillerRunsAndMergesNeighbours() {
        val ledger = IecKeepAliveLedger()
        ledger.add(100, 140)
        ledger.add(140, 180)
        ledger.add(300, 320)
        assertEquals(50_000L, ledger.contentUsAtMs(50))
        assertEquals(100_000L, ledger.contentUsAtMs(100))
        assertEquals(100_000L, ledger.contentUsAtMs(120))
        assertEquals(100_000L, ledger.contentUsAtMs(140))
        assertEquals(100_000L, ledger.contentUsAtMs(180))
        assertEquals(200_000L, ledger.contentUsAtMs(280))
        assertEquals(220_000L, ledger.contentUsAtMs(310))
        assertEquals(300_000L, ledger.contentUsAtMs(400))
        ledger.clear()
        assertEquals(400_000L, ledger.contentUsAtMs(400))
    }

    @Test
    fun pauseAndSeek_neverPauseOrFlushTheTrack() {
        val track = HeadTrack()
        val sink = sink(track)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 48, ptsStartUs = 0L)
        assertTrue(sink.isKeepAliveActive)
        sink.pause()
        sink.flush()
        sink.play()
        assertEquals(0, track.pauses)
        assertEquals(0, track.flushes)
        assertTrue(track.plays >= 1)
    }

    @Test
    fun whilePaused_contentIsHeldAndFillerKeepsTheOutputAlive() {
        val track = HeadTrack()
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 48, ptsStartUs = 0L)
        val writtenBefore = track.written
        assertEquals(0, writtenBefore % FRAME)

        sink.pause()
        track.playOut()
        sink.keepAliveTick()
        assertEquals("one tick fills to the low-water mark", writtenBefore + 4 * FRAME, track.written)
        sink.keepAliveTick()
        assertEquals("queue sits at the low-water mark", writtenBefore + 4 * FRAME, track.written)
        assertTrue(track.writes.takeLast(4).all { it.filler })

        feed(sink, 48 until 72, ptsStartUs = 48 * AU_US, expectAccepted = false)
        assertEquals("content waits while paused", writtenBefore + 4 * FRAME, track.written)
        assertTrue("unplayed audio waits to be replayed", sink.hasPendingData())
        assertTrue(events.any { it.startsWith("iec_keepalive_hold reason=pause") })

        sink.play()
        feed(sink, 48 until 72, ptsStartUs = 48 * AU_US)
        assertTrue("content follows the filler", track.written > writtenBefore + 4 * FRAME)
        assertFalse(track.writes.last().filler)
    }

    @Test
    fun seekIgnoresEarlierFillerAndSkipsWholeGapsBetweenClockReads() {
        val ledger = IecKeepAliveLedger()
        val rate = 176_400
        val framesPer10Ms = rate / 100L
        val anchor = 20 * framesPer10Ms
        ledger.add(0L, 5 * framesPer10Ms)
        ledger.add(anchor - framesPer10Ms, anchor + framesPer10Ms)
        ledger.add(anchor + 4 * framesPer10Ms, anchor + 7 * framesPer10Ms)
        val startUs = 5_000_000L
        var nowNs = 1_000_000_000L
        val mediaClock = IecAudioTimestampClock { nowNs }
        fun position(step: Int): Long {
            nowNs = 1_000_000_000L + step * 10_000_000L
            val head = step * framesPer10Ms
            return mediaClock.positionUs(
                sampleRate = rate, headFrames = head, writtenFrames = 20 * framesPer10Ms,
                startPtsUs = startUs, latencyUs = 0L, playHeld = false,
                timestamp = IecAudioTimestampSample(head, nowNs), fillerLedger = ledger, anchorFrame = anchor
            )
        }
        assertEquals(startUs, position(0))
        assertEquals(startUs, position(1))
        assertEquals(startUs + 20_000L, position(3))
        assertEquals(startUs + 40_000L, position(8))
        assertEquals(startUs + 50_000L, position(9))
    }

    @Test
    fun advancingTimestampSkipsLiveFillerEvenWithNewContentAlreadyQueued() {
        checkLiveGap(useTimestamp = true, latencyUs = 0L)
    }

    @Test
    fun fallbackHeadAppliesLatencyBeforeSkippingLiveFiller() {
        checkLiveGap(useTimestamp = false, latencyUs = 10_000L)
    }

    private fun checkLiveGap(useTimestamp: Boolean, latencyUs: Long) {
        val track = HeadTrack()
        val sink = sink(track)
        val originNs = 1_000_000_000L
        clock[0] = originNs
        fun position(ms: Int): Long {
            clock[0] = originNs + ms * 1_000_000L
            track.playHead = ms * FRAME / 20
            if (useTimestamp) track.stamp = IecAudioTimestampSample(track.playbackHeadFrames(), clock[0])
            return sink.getCurrentPositionUs(false)
        }
        try {
            track.latencyUs = latencyUs
            sink.configure(trueHdFormat(), 0, null)
            sink.play()
            feed(sink, 0 until 73, ptsStartUs = 0L)
            assertEquals(3 * FRAME, track.written)
            position(0)
            position(10)
            position(20)
            assertEquals(60_000L - latencyUs, position(60))

            // The track keeps moving through 40 ms of filler. Content is queued on both sides.
            sink.keepAliveTick()
            assertEquals(5 * FRAME, track.written)
            feed(sink, 73 until 145, ptsStartUs = 73 * AU_US)
            assertTrue(track.written > 5 * FRAME)
            assertEquals(60_000L, position(90))
            assertEquals(60_000L, position(100))
            assertEquals(62_000L, position(102 + (latencyUs / 1000).toInt()))
        } finally {
            sink.release()
        }
    }

    @Test
    fun resumingAfterAPause_keepsTheClockInStepWithTheContent() {
        val track = HeadTrack()
        val sink = sink(track)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 48, ptsStartUs = 0L)
        track.playOut()
        val paused = sink.getCurrentPositionUs(false)
        assertEquals(track.written / 16L * 1_000_000L / 192_000L, paused)

        sink.pause()
        repeat(10) { sink.keepAliveTick() }
        val fillerBytes = track.writes.filter { it.filler }.sumOf { it.bytes }
        assertTrue(fillerBytes >= 4 * FRAME)
        track.playOut()
        assertEquals("clock holds while filler plays", paused, sink.getCurrentPositionUs(false))

        sink.play()
        feed(sink, 48 until 96, ptsStartUs = 48 * AU_US)
        track.playOut()
        val contentBytes = track.writes.filter { !it.filler }.sumOf { it.bytes }
        assertEquals(contentBytes / 16L * 1_000_000L / 192_000L, sink.getCurrentPositionUs(false))
    }

    @Test
    fun pause_replaysTheUnplayedContentSoTheClockResumesAtThePausedFrame() {
        val track = HeadTrack()
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 96, ptsStartUs = 0L)
        val contentBefore = track.contents.size
        assertTrue(contentBefore >= 3)
        track.playHead = track.written - 2 * FRAME
        val atPause = sink.getCurrentPositionUs(false)
        assertEquals((track.written - 2L * FRAME) / 16L * 1_000_000L / 192_000L, atPause)

        sink.pause()
        assertTrue(events.any { it.startsWith("iec_keepalive_replay frames=2") })
        track.playOut()
        repeat(6) { sink.keepAliveTick() }
        track.playOut()
        assertEquals("clock holds at the paused frame", atPause, sink.getCurrentPositionUs(false))

        sink.play()
        feed(sink, 96 until 120, ptsStartUs = 96 * AU_US)
        val replayed = track.contents.drop(contentBefore).take(2)
        val queuedAtPause = track.contents.subList(contentBefore - 2, contentBefore)
        assertEquals(2, replayed.size)
        for (i in 0 until 2) assertTrue("frame $i", replayed[i].contentEquals(queuedAtPause[i]))
        var seen = 0
        var replayEnd = 0
        for (write in track.writes) {
            replayEnd += write.bytes
            if (!write.filler && ++seen == contentBefore + 2) break
        }
        track.playHead = replayEnd
        assertEquals("replayed audio continues from the paused frame", atPause + 2L * FRAME / 16L * 1_000_000L / 192_000L, sink.getCurrentPositionUs(false))
    }

    @Test
    fun aLatePause_replaysFromThePositionThePlayerLastSaw() {
        val track = HeadTrack()
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 192, ptsStartUs = 0L)
        assertTrue(track.contents.size >= 5)
        track.playHead = track.written - 3 * FRAME
        val seenByThePlayer = sink.getCurrentPositionUs(false)
        assertEquals((track.written - 3L * FRAME) / 16L * 1_000_000L / 192_000L, seenByThePlayer)
        track.playOut()

        sink.pause()
        assertTrue(events.any { it.startsWith("iec_keepalive_replay frames=3") })
        repeat(6) { sink.keepAliveTick() }
        track.playOut()
        assertEquals(seenByThePlayer, sink.getCurrentPositionUs(false))
    }

    @Test
    fun pauseAfterEverythingPlayed_replaysNothing() {
        val track = HeadTrack()
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 48, ptsStartUs = 0L)
        track.playOut()
        sink.pause()
        assertTrue(events.none { it.startsWith("iec_keepalive_replay") })
    }

    @Test
    fun ledger_markFillerMergesWithExistingRuns() {
        val ledger = IecKeepAliveLedger()
        ledger.add(100, 140)
        ledger.add(300, 320)
        ledger.markFiller(130, 200)
        ledger.markFiller(250, 310)
        assertEquals(100_000L, ledger.contentUsAtMs(100))
        assertEquals(100_000L, ledger.contentUsAtMs(200))
        assertEquals(150_000L, ledger.contentUsAtMs(250))
        assertEquals(150_000L, ledger.contentUsAtMs(320))
        assertEquals(230_000L, ledger.contentUsAtMs(400))
    }

    @Test
    fun seekWhilePaused_newContentStartsAfterTheFillerWithItsOwnClock() {
        val track = HeadTrack()
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 48, ptsStartUs = 0L)
        track.playHead = track.written - 2 * FRAME
        sink.pause()
        sink.flush()
        assertEquals(AudioSink.CURRENT_POSITION_NOT_SET.toLong(), sink.getCurrentPositionUs(false))
        repeat(6) { sink.keepAliveTick() }
        sink.play()

        val seekPts = 5_000_000L
        feed(sink, 0 until 72, ptsStartUs = seekPts)
        assertTrue(events.any { it.startsWith("iec_keepalive_hold reason=flush") })
        val newContentStart = track.writes.indexOfLast { it.filler }.let { last ->
            track.writes.take(last + 1).sumOf { it.bytes }
        }
        track.playHead = newContentStart - FRAME
        assertEquals("old tail and filler still playing", seekPts, sink.getCurrentPositionUs(false))
        clock[0] += 40_000_000L
        track.playHead = newContentStart + 2 * FRAME
        assertEquals(seekPts + 2L * FRAME / 16L * 1_000_000L / 192_000L, sink.getCurrentPositionUs(false))
    }

    @Test
    fun seekLandingBeforeTheFirstMajorSync_clockStartsAtTheSeekPositionAndContentPlaysOnTime() {
        val track = HeadTrack()
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 48, ptsStartUs = 0L)
        track.playOut()
        sink.getCurrentPositionUs(false)
        sink.pause()
        sink.flush()
        val seekPts = 5_000_000L
        sink.onPositionReset(seekPts)
        sink.play()
        track.playOut()
        val writesBeforeSeek = track.writes.size

        val skippedUnits = 72
        var pts = seekPts
        for (i in 0 until skippedUnits + 48) {
            val unit = TrueHdMatPackerTest.trueHdAu(frameTime = (i * 40) and 0xFFFF, major = i == skippedUnits)
            assertTrue("unit $i", sink.handleBuffer(ByteBuffer.wrap(unit), pts, 1))
            pts += AU_US
        }
        val contentStartUs = seekPts + skippedUnits * AU_US
        assertTrue(events.any { it.contains("anchorPts=$contentStartUs") && it.contains("leadInFrames=3") })

        val firstContent = (writesBeforeSeek until track.writes.size).first { !track.writes[it].filler }
        val contentByte = track.writes.take(firstContent).sumOf { it.bytes }
        assertTrue(
            "three lead-in frames right before the content",
            (firstContent - 3 until firstContent).all { track.writes[it].filler && track.writes[it].bytes == FRAME }
        )
        val clockStartUs = contentStartUs - 3 * 20_000L
        track.playHead = contentByte - 3 * FRAME
        clock[0] += 40_000_000L
        assertEquals("lead-in starts at the seek position", clockStartUs, sink.getCurrentPositionUs(false))
        assertTrue(kotlin.math.abs(clockStartUs - seekPts) < 10_000L)
        track.playHead = contentByte
        clock[0] += 60_000_000L
        assertEquals("content plays at its own time", contentStartUs, sink.getCurrentPositionUs(false))
    }

    @Test
    fun aDiscontinuityAfterTheReset_keepsTheSeekPositionForTheLeadIn() {
        val track = HeadTrack()
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 48, ptsStartUs = 0L)
        track.playOut()
        sink.getCurrentPositionUs(false)
        sink.pause()
        sink.flush()
        val seekPts = 5_000_000L
        sink.onPositionReset(seekPts)
        sink.handleDiscontinuity()
        sink.play()
        track.playOut()
        var pts = seekPts
        for (i in 0 until 120) {
            val unit = TrueHdMatPackerTest.trueHdAu(frameTime = (i * 40) and 0xFFFF, major = i == 72)
            assertTrue("unit $i", sink.handleBuffer(ByteBuffer.wrap(unit), pts, 1))
            pts += AU_US
        }
        assertTrue(events.any { it.contains("anchorPts=${seekPts + 72 * AU_US}") && it.contains("leadInFrames=3") })
    }

    @Test
    fun firstStartBeforeTheFirstMajorSync_clockStartsAtTheResetPosition() {
        val track = HeadTrack()
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        val startPts = 30_000_000L
        sink.flush()
        sink.onPositionReset(startPts)
        sink.configure(trueHdFormat(), 0, null)

        val skippedUnits = 80
        var pts = startPts
        for (i in 0 until skippedUnits + 48) {
            val unit = TrueHdMatPackerTest.trueHdAu(frameTime = (i * 40) and 0xFFFF, major = i == skippedUnits)
            assertTrue("unit $i", sink.handleBuffer(ByteBuffer.wrap(unit), pts, 1))
            pts += AU_US
        }
        val contentStartUs = startPts + skippedUnits * AU_US
        assertTrue(events.any { it.contains("anchorPts=$contentStartUs") && it.contains("leadInFrames=3") })

        sink.play()
        val firstContent = track.writes.indexOfFirst { !it.filler }
        val contentByte = track.writes.take(firstContent).sumOf { it.bytes }
        val clockStartUs = contentStartUs - 3 * 20_000L
        track.playHead = contentByte - 3 * FRAME
        assertEquals("the lead-in starts at the reset position", clockStartUs, sink.getCurrentPositionUs(false))
        assertTrue(kotlin.math.abs(clockStartUs - startPts) < 10_000L)
        track.playHead = contentByte
        clock[0] += 60_000_000L
        assertEquals("content plays at its own time", contentStartUs, sink.getCurrentPositionUs(false))
    }

    @Test
    fun firstStartWithKeepAliveOff_keepsTheOldStart() {
        val track = HeadTrack()
        val events = mutableListOf<String>()
        val sink = sink(track, events, keepAlive = false)
        sink.configure(trueHdFormat(), 0, null)
        val startPts = 30_000_000L
        sink.onPositionReset(startPts)
        var pts = startPts
        for (i in 0 until 128) {
            val unit = TrueHdMatPackerTest.trueHdAu(frameTime = (i * 40) and 0xFFFF, major = i == 80)
            sink.handleBuffer(ByteBuffer.wrap(unit), pts, 1)
            pts += AU_US
        }
        assertTrue(events.any { it.contains("leadInFrames=0 clockStartPts=${startPts + 80 * AU_US}") })
    }

    @Test
    fun seekWithoutAKnownResetPosition_keepsTheOldStart() {
        val track = HeadTrack()
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 48, ptsStartUs = 0L)
        track.playOut()
        sink.getCurrentPositionUs(false)
        sink.pause()
        sink.flush()
        sink.play()
        track.playOut()
        val seekPts = 5_000_000L
        var pts = seekPts
        for (i in 0 until 120) {
            val unit = TrueHdMatPackerTest.trueHdAu(frameTime = (i * 40) and 0xFFFF, major = i == 72)
            sink.handleBuffer(ByteBuffer.wrap(unit), pts, 1)
            pts += AU_US
        }
        assertTrue(events.any { it.contains("leadInFrames=0 clockStartPts=${seekPts + 72 * AU_US}") })
    }

    @Test
    fun whilePlaying_contentStopsAtTheCapAndFillerCoversAStall() {
        val track = HeadTrack()
        val sink = sink(track)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        val capBytes = IecPassthroughAudioSink.KEEP_ALIVE_CAP_MS * 192_000L / 1000L * 16L
        var pts = 0L
        var au = 0
        var refused = false
        while (au < 400 && !refused) {
            track.playHead = au * 16
            refused = !sink.handleBuffer(ByteBuffer.wrap(TrueHdMatPackerTest.trueHdAu(au * 40, au == 0)), pts, 1)
            pts += AU_US
            au++
        }
        assertTrue("sink refuses once the queue is full", refused)
        val queued = track.written - track.playHead
        assertTrue(queued <= capBytes + 2 * FRAME)
        assertTrue(queued >= capBytes - FRAME)

        sink.keepAliveTick()
        assertFalse("enough queued, no filler", track.writes.last().filler)
        // First low-water dip drains any ready pending content frame before resorting to filler.
        track.playHead = track.written - FRAME
        sink.keepAliveTick()
        assertFalse("ready pending content is drained before filler", track.writes.last().filler)
        // Once pending content is exhausted and the playback thread is still late, filler covers the stall.
        track.playHead = track.written - FRAME
        sink.keepAliveTick()
        assertTrue("the playback thread is late, filler covers the gap", track.writes.last().filler)
    }

    @Test
    fun resumeWithMoreThanTheCapQueued_fillsTheTrackSoItStarts() {
        val track = FillTrack(capacityBytes = 50 * FRAME)
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(trueHdFormat(), 0, null)
        var au = 0
        while (au < 45 * 24) if (offer(sink, au)) au++
        val preRoll = track.written
        assertTrue(preRoll > 40 * FRAME && preRoll < 50 * FRAME)

        sink.play()
        repeat(20) {
            repeat(24) { if (offer(sink, au)) au++ }
            clock[0] += 50_000_000L
            track.advance(FRAME)
        }
        assertTrue("track started", track.running)
        assertTrue(events.none { it.startsWith("iec_fallback_to_raw") })
        assertTrue(sink.isIecActive)
        repeat(60) {
            repeat(24) { if (offer(sink, au)) au++ }
            clock[0] += 20_000_000L
            track.advance(FRAME)
        }
        assertTrue(sink.isIecActive)
        assertTrue("queue back at the cap", track.written - track.head <= CAP_BYTES + FRAME)
    }

    @Test
    fun openedWhilePlaying_fillsPastTheCapSoTheTrackStarts() {
        val track = FillTrack(capacityBytes = 50 * FRAME)
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.play()
        sink.configure(trueHdFormat(), 0, null)
        var au = 0
        while (au < 60 * 24 && !track.running) {
            if (offer(sink, au)) au++
            clock[0] += 100_000L
        }
        assertTrue("track started", track.running)
        assertTrue(sink.isIecActive)
        assertTrue(events.none { it.startsWith("iec_fallback_to_raw") })
    }

    @Test
    fun aTrackThatNeverStarts_stillFallsBackAfterTheStallBudget() {
        val track = FillTrack(capacityBytes = 50 * FRAME, startsWhenFull = false)
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(trueHdFormat(), 0, null)
        var au = 0
        while (au < 45 * 24) if (offer(sink, au)) au++
        sink.play()
        var refusedAt = -1L
        while (sink.isIecActive && clock[0] < 4 * IecPassthroughAudioSink.WRITE_STALL_BUDGET_NANOS) {
            if (offer(sink, au)) au++ else if (refusedAt < 0) refusedAt = clock[0]
            clock[0] += 10_000_000L
        }
        assertEquals("buffer filled", 50 * FRAME, track.written)
        assertFalse(sink.isIecActive)
        assertTrue(refusedAt >= 0)
        assertTrue(clock[0] - refusedAt <= IecPassthroughAudioSink.WRITE_STALL_BUDGET_NANOS + 20_000_000L)
        assertTrue(events.any { it.startsWith("iec_fallback_to_raw reason=write_stall_ms=") })
    }

    @Test
    fun aHeadThatStopsMidPlay_liftsTheCapAfterTheIdleTime() {
        val track = HeadTrack()
        val sink = sink(track)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        var au = 0
        while (au < 2_000) {
            track.playHead = au * 16
            if (!offer(sink, au)) break
            au++
        }
        assertTrue("capped", au < 2_000)
        val held = track.written
        assertTrue(held - track.playHead <= CAP_BYTES + 2 * FRAME)
        clock[0] += IecPassthroughAudioSink.KEEP_ALIVE_HEAD_IDLE_NANOS - 1L
        assertFalse(offer(sink, au))
        assertEquals("still capped inside the idle time", held, track.written)
        clock[0] += 1L
        offer(sink, au)
        assertTrue("cap lifted once the head stood still", track.written > held)
    }

    @Test
    fun aVeryLongPause_resumeFillsPastTheCapAgain() {
        val track = FillTrack(capacityBytes = 50 * FRAME)
        val sink = sink(track)
        sink.configure(trueHdFormat(), 0, null)
        var au = 0
        while (au < 49 * 24) if (offer(sink, au)) au++
        sink.play()
        while (!track.running) if (offer(sink, au)) au++
        repeat(60) {
            track.advance(FRAME)
            repeat(24) { if (offer(sink, au)) au++ }
        }
        sink.pause()
        clock[0] += IecPassthroughAudioSink.KEEP_ALIVE_MAX_HOLD_NANOS
        sink.keepAliveTick()
        assertFalse("output released", track.running)
        val queuedAtRelease = track.written - track.head
        assertTrue(queuedAtRelease < 50 * FRAME)
        sink.play()
        var tries = 0
        while (!track.running && tries < 5_000) {
            if (offer(sink, au)) au++
            tries++
        }
        assertTrue("output restarted", track.running)
    }

    @Test
    fun keepAliveOff_pausesAndFlushesTheTrackAsBefore() {
        val track = HeadTrack()
        val sink = sink(track, keepAlive = false)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 48, ptsStartUs = 0L)
        assertFalse(sink.isKeepAliveActive)
        sink.pause()
        assertEquals(1, track.pauses)
        sink.flush()
        assertEquals(1, track.flushes)
        sink.keepAliveTick()
        assertTrue(track.writes.none { it.filler })
    }

    @Test
    fun dtsHd_keepsTheOldPauseAndFlush() {
        val track = HeadTrack()
        val sink = sink(track)
        sink.configure(dtsHdFormat(), 0, null)
        assertTrue(sink.isIecActive)
        sink.play()
        assertFalse(sink.isKeepAliveActive)
        sink.pause()
        assertEquals(1, track.pauses)
        sink.flush()
        assertEquals(1, track.flushes)
    }

    @Test
    fun silentDtsCore_framesDescribeThemselves() {
        for (core in listOf(CORE_5_1, CORE_2_0)) {
            val frame = DtsSilence.frameFor(core)!!
            assertEquals(DtsSilence.FRAME_BYTES, frame.size)
            assertEquals(core, DtsSilence.parseCore(frame))
            assertEquals(core, DtsSilence.parseCore(swapped(frame)))
        }
        assertEquals(null, DtsSilence.parseCore(ByteArray(16) { 0x5A }))
    }

    @Test
    fun silentDtsCore_onlyMatchesA48kCoreWithTheSameLayout() {
        assertEquals(null, DtsSilence.frameFor(CORE_5_1.copy(sampleRate = 44_100)))
        assertEquals(null, DtsSilence.frameFor(CORE_5_1.copy(lfe = false)))
        assertEquals(null, DtsSilence.frameFor(CORE_5_1.copy(amode = 6)))
        assertEquals(null, DtsSilence.frameFor(CORE_2_0.copy(lfe = true)))
        assertEquals(null, DtsSilence.frameFor(CORE_5_1.copy(sampleCount = 1024)))
    }

    @Test
    fun dtsHd_a44k1Core_keepsTheOldPauseAndFlush() {
        val track = HeadTrack(fillerSignature = dtsFiller())
        val sink = sink(track)
        sink.configure(dtsHdFormat(), 0, null)
        sink.play()
        feedDts(sink, 0 until 24, ptsStartUs = 0L, core = withSampleRateCode(silence51(), 8))
        assertFalse(sink.isKeepAliveActive)
        sink.pause()
        assertEquals(1, track.pauses)
    }

    @Test
    fun dtsHd_aCoreWithoutLfe_keepsTheOldPauseAndFlush() {
        val track = HeadTrack(fillerSignature = dtsFiller())
        val sink = sink(track)
        sink.configure(dtsHdFormat(), 0, null)
        sink.play()
        feedDts(sink, 0 until 24, ptsStartUs = 0L, core = withoutLfe(silence51()))
        assertFalse(sink.isKeepAliveActive)
        sink.pause()
        assertEquals(1, track.pauses)
    }

    @Test
    fun plainDts_whilePaused_silentCoreBurstsKeepTheOutputAlive() {
        val filler = ByteArray(Iec61937Packer.dtsCoreBurstBytes(DtsSilence.SAMPLE_COUNT))
        assertTrue(Iec61937Packer.packDtsCoreInto(ByteBuffer.wrap(silence51()), DtsSilence.SAMPLE_COUNT, false, filler))
        val track = HeadTrack(fillerSignature = filler)
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(plainDtsFormat(), 0, null)
        assertTrue(sink.isIecActive)
        sink.play()
        var pts = 0L
        for (i in 0 until 24) {
            val unit = silence51()
            unit[unit.size - 1] = (i + 1).toByte()
            assertTrue(sink.handleBuffer(ByteBuffer.wrap(unit), pts, 1))
            pts += DTS_AU_US
        }
        assertTrue(sink.isKeepAliveActive)
        assertTrue(events.any { it.startsWith("iec_keepalive_armed mode=DTS_HD") })
        sink.pause()
        assertEquals(0, track.pauses)
        track.playOut()
        sink.keepAliveTick()
        assertTrue(track.writes.last().filler)
    }

    @Test
    fun dtsHd_concurrentPlaybackAndKeepAlive_consumeEachBurstOnce() {
        val filler = dtsFiller()
        val track = object : IecAudioTrack by HeadTrack() {
            var contentWrites = 0
            var writtenBytes = 0L

            override fun write(data: ByteArray, offset: Int, size: Int): Int {
                // Keep the queue below low water so both writers contend for every content burst.
                if (data.contentEquals(filler)) return 0
                contentWrites++
                writtenBytes += size
                return size
            }

            override fun playbackHeadFrames() = writtenBytes / frameSizeBytes
        }
        val sink = sink(track)
        sink.configure(dtsHdFormat(), 0, null)
        sink.play()
        val packet = ByteBuffer.wrap(silence51() + ByteArray(64) { 1 })
        assertTrue(sink.handleBuffer(packet, 0L, 1))
        assertTrue(sink.isKeepAliveActive)

        val started = CountDownLatch(1)
        val running = AtomicBoolean(true)
        val ticks = FutureTask {
            started.countDown()
            while (running.get()) {
                sink.keepAliveTick()
                Thread.yield()
            }
        }
        thread(isDaemon = true) { ticks.run() }
        val count = 8_192
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            for (i in 1..count) {
                packet.rewind()
                assertTrue(sink.handleBuffer(packet, i * DTS_AU_US, 1))
            }
        } finally {
            running.set(false)
            ticks.get(5, TimeUnit.SECONDS)
            sink.release()
        }
        assertEquals(count + 1, track.contentWrites)
    }

    @Test
    fun dtsHd_whilePaused_silentCoreBurstsKeepTheOutputAlive() {
        val track = HeadTrack(fillerSignature = dtsFiller())
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(dtsHdFormat(), 0, null)
        sink.play()
        feedDts(sink, 0 until 24, ptsStartUs = 0L)
        assertTrue(sink.isKeepAliveActive)
        assertTrue(events.any { it.startsWith("iec_keepalive_armed mode=DTS_HD") })
        val writtenBefore = track.written

        sink.pause()
        assertEquals(0, track.pauses)
        track.playOut()
        repeat(20) { sink.keepAliveTick() }
        assertTrue(track.written > writtenBefore)
        assertTrue(track.writes.drop(24).isNotEmpty())
        assertTrue(track.writes.drop(24).all { it.filler })

        sink.flush()
        assertEquals(0, track.flushes)
        sink.play()
        track.playOut()
        feedDts(sink, 24 until 30, ptsStartUs = 5_000_000L)
        assertFalse(track.writes.last().filler)
    }

    @Test
    fun dtsHd_oneTickFillsTheQueueToTheLowWaterMark() {
        val track = HeadTrack(fillerSignature = dtsFiller())
        val sink = sink(track)
        sink.configure(dtsHdFormat(), 0, null)
        sink.play()
        feedDts(sink, 0 until 24, ptsStartUs = 0L)
        sink.pause()
        track.playOut()
        sink.keepAliveTick()
        val lowWaterBytes = IecPassthroughAudioSink.KEEP_ALIVE_LOW_WATER_MS * 192_000L / 1000L * 16L
        assertTrue(track.written - track.playHead >= lowWaterBytes)
        assertTrue(track.written - track.playHead < lowWaterBytes + dtsFiller().size)
        val before = track.written
        sink.keepAliveTick()
        assertEquals(before, track.written)
    }

    @Test
    fun dtsHd_clockSkipsTheSilentCore() {
        val track = HeadTrack(fillerSignature = dtsFiller())
        val sink = sink(track)
        sink.configure(dtsHdFormat(), 0, null)
        sink.play()
        feedDts(sink, 0 until 24, ptsStartUs = 0L)
        track.playOut()
        val paused = sink.getCurrentPositionUs(false)
        sink.pause()
        repeat(20) { sink.keepAliveTick() }
        track.playOut()
        assertEquals(paused, sink.getCurrentPositionUs(false))
    }

    @Test
    fun dtsHd_withoutACoreHeader_keepsTheOldPauseAndFlush() {
        val track = HeadTrack()
        val sink = sink(track)
        sink.configure(dtsHdFormat(), 0, null)
        sink.play()
        var pts = 0L
        repeat(24) {
            sink.handleBuffer(ByteBuffer.wrap(ByteArray(1500) { 0x5A }), pts, 1)
            pts += DTS_AU_US
        }
        assertFalse(sink.isKeepAliveActive)
        sink.pause()
        assertEquals(1, track.pauses)
    }

    @Test
    fun dtsHd_keepAliveSwitchedOff_keepsTheOldPauseAndFlush() {
        val track = HeadTrack(fillerSignature = dtsFiller())
        val sink = sink(track, dtsKeepAlive = false)
        sink.configure(dtsHdFormat(), 0, null)
        sink.play()
        feedDts(sink, 0 until 24, ptsStartUs = 0L)
        assertFalse(sink.isKeepAliveActive)
        sink.pause()
        assertEquals(1, track.pauses)
        sink.keepAliveTick()
        assertTrue(track.writes.none { it.filler })
    }

    @Test
    fun aVeryLongPause_releasesTheOutputOnceAndResumePlaysAgain() {
        val track = HeadTrack()
        val sink = sink(track)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 48, ptsStartUs = 0L)
        sink.pause()
        clock[0] += IecPassthroughAudioSink.KEEP_ALIVE_MAX_HOLD_NANOS - 1L
        sink.keepAliveTick()
        assertEquals(0, track.pauses)
        clock[0] += 1L
        sink.keepAliveTick()
        assertEquals(1, track.pauses)
        val writtenAtRelease = track.written
        sink.keepAliveTick()
        assertEquals("no filler after the release", writtenAtRelease, track.written)
        val playsBefore = track.plays
        sink.play()
        assertTrue(track.plays > playsBefore)
        sink.pause()
        sink.keepAliveTick()
        assertTrue("a new pause keeps the output alive again", track.written > writtenAtRelease)
    }

    @Test
    fun trueHdSilence_startsEachPauseWithMajorSyncAndPacesMatFrames() {
        val writtenFrames = mutableListOf<ByteArray>()
        val track = object : IecAudioTrack {
            override val sampleRate: Int = 192_000
            override val frameSizeBytes: Int = 16
            override val payload: HbrPayload = HbrPayload.MAT
            override val bufferSizeBytes: Int = 4 * 1024 * 1024
            var written: Int = 0
            var playHead: Int = 0
            override fun write(data: ByteArray, offset: Int, size: Int): Int {
                writtenFrames.add(data.copyOfRange(offset, offset + size))
                written += size
                return size
            }
            override fun play() = Unit
            override fun pause() = Unit
            override fun flush() = Unit
            override fun release() = Unit
            override fun playbackHeadFrames(): Long = (playHead / frameSizeBytes).toLong()
            override fun setVolume(volume: Float) = Unit
            override fun underrunCount(): Int = 0
        }
        val sink = IecPassthroughAudioSink(
            sink = RecordingSink(),
            trackFactory = IecAudioTrackFactory { _, _, _, _ -> track },
            nanoTime = { clock[0] },
            keepAliveThreadEnabled = false
        )
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 48, ptsStartUs = 0L)
        val contentCount = writtenFrames.size
        track.playHead = track.written

        // First pause: the very first filler frame must start with a Major Sync AU (not skipped!).
        sink.pause()
        sink.keepAliveTick()
        assertTrue("expected multiple silence frames", writtenFrames.size >= contentCount + 2)
        val firstSilence = writtenFrames[contentCount]
        val secondSilence = writtenFrames[contentCount + 1]
        val dataStart = TrueHdMatPacker.BURST_HEADER_SIZE + TrueHdMatPacker.MAT_START_CODE.size
        val guardEnd = TrueHdSilenceFeeder.FIRST_MAJOR_SYNC_OFFSET
        val secondHalfStart = 30708 + TrueHdMatPacker.BURST_HEADER_SIZE + TrueHdMatPacker.MAT_MIDDLE_CODE.size
        val endPos = TrueHdMatPacker.MAT_BUFFER_SIZE - TrueHdMatPacker.MAT_END_CODE.size
        assertTrue(
            "first filler frame must lead with zero guard to flush any split content AU",
            firstSilence.copyOfRange(dataStart, guardEnd).all { it == 0.toByte() }
        )
        assertTrue(
            "first filler frame must carry Major Sync right after leading guard",
            TrueHdMatPacker.isMajorSync(firstSilence, guardEnd)
        )
        assertTrue(
            "silence filler must space AUs into second half of MAT frame",
            firstSilence.copyOfRange(secondHalfStart, endPos).any { it != 0.toByte() }
        )
        val t0 = ((firstSilence[guardEnd + 2].toInt() and 0xFF) shl 8) or (firstSilence[guardEnd + 3].toInt() and 0xFF)
        val t1 = ((secondSilence[dataStart + 2].toInt() and 0xFF) shl 8) or (secondSilence[dataStart + 3].toInt() and 0xFF)
        assertEquals("second silence frame continues seamlessly (+22 AUs = 880 samples)", (t0 + 22 * 40) and 0xFFFF, t1)

        // Resume content, then pause a second time: second pause must also start with guard + Major Sync.
        track.playHead = track.written
        sink.play()
        feed(sink, 48 until 96, ptsStartUs = 48 * AU_US)
        val beforeSecondPause = writtenFrames.size
        assertTrue("content resumed after first pause", beforeSecondPause > contentCount + 2)
        track.playHead = track.written
        sink.pause()
        sink.keepAliveTick()
        assertTrue("second pause wrote silence", writtenFrames.size > beforeSecondPause)
        val secondPauseFirst = writtenFrames[beforeSecondPause]
        assertTrue(
            "second pause must also lead with zero guard",
            secondPauseFirst.copyOfRange(dataStart, guardEnd).all { it == 0.toByte() }
        )
        assertTrue(
            "second pause must also begin with Major Sync after guard",
            TrueHdMatPacker.isMajorSync(secondPauseFirst, guardEnd)
        )
    }

    @Test
    fun endOfStreamSendsTheLastCompleteUnitOnlyOnceAndDropsTheTruncatedNextUnit() {
        val track = HeadTrack()
        val sink = sink(track)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        val unit = TrueHdMatPackerTest.trueHdAu(0, major = true)
        val input = unit + unit.copyOf(5)
        assertTrue(sink.handleBuffer(ByteBuffer.wrap(input), 0L, 1))
        assertEquals(0, track.written)
        sink.playToEndOfStream()
        sink.playToEndOfStream()
        val expected = TrueHdMatPacker.paddingOnlyFrame()
        unit.copyInto(expected, 28)
        assertTrue(Iec61937Packer.packTrueHdInPlace(expected).contentEquals(track.contents.single()))
        track.playOut()
        assertTrue(sink.isEnded())
        sink.release()
    }

    @Test
    fun pauseCompletesSplitTrueHdUnitBeforeSilenceOnBothCarriers() {
        for (payload in listOf(HbrPayload.IEC_BURST, HbrPayload.MAT)) {
            val track = HeadTrack(payload = payload)
            val sink = IecPassthroughAudioSink(
                sink = RecordingSink(),
                trackFactory = IecAudioTrackFactory { _, _, _, _ -> track },
                keepAliveThreadEnabled = false
            )
            sink.configure(trueHdFormat(), 0, null)
            sink.play()
            feed(sink, 0 until 23, ptsStartUs = 0)
            // At 58,888 only 2,528 payload bytes fit before the MAT end code.
            val au = TrueHdMatPackerTest.trueHdAu(23 * 40, major = false, size = 3000)
            for (i in 8 until au.size) au[i] = (i + 1).toByte()
            assertTrue(sink.handleBuffer(ByteBuffer.wrap(au), 23 * AU_US, 1))
            assertEquals(1, track.contents.size)
            track.playOut()
            val held = sink.getCurrentPositionUs(false)
            sink.pause()
            sink.keepAliveTick()
            val completion = TrueHdMatPacker.paddingOnlyFrame()
            au.copyInto(completion, 28, 2528)
            if (payload == HbrPayload.IEC_BURST) Iec61937Packer.packTrueHdInPlace(completion)
            assertTrue("$payload lost split AU", completion.contentEquals(track.contents[1]))
            assertTrue(track.contents.count { it.contentEquals(completion) } == 1)
            track.playOut()
            assertEquals(held, sink.getCurrentPositionUs(false))
            sink.release()
        }
    }

    @Test
    fun seekCompletesSplitUnitBeforeTheFirstNewPacketWithoutAHeartbeat() {
        val track = HeadTrack(payload = HbrPayload.MAT)
        val sink = IecPassthroughAudioSink(
            sink = RecordingSink(),
            trackFactory = IecAudioTrackFactory { _, _, _, _ -> track },
            keepAliveThreadEnabled = false
        )
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 23, ptsStartUs = 0)
        val split = TrueHdMatPackerTest.trueHdAu(23 * 40, major = false, size = 3000)
        split.fill(0x5A, 8)
        assertTrue(sink.handleBuffer(ByteBuffer.wrap(split), 23 * AU_US, 1))
        assertEquals(1, track.contents.size)
        track.playOut()

        sink.flush()
        feed(sink, 120 until 145, ptsStartUs = 100_000L)
        assertEquals(3, track.contents.size)
        val completion = TrueHdMatPacker.paddingOnlyFrame()
        split.copyInto(completion, 28, 2528)
        assertTrue(completion.contentEquals(track.contents[1]))
        assertTrue(TrueHdMatPacker.isMajorSync(track.contents[2], 28))
        sink.release()
    }

    @Test
    fun trueHdSilence_resumeSanitizesReplayedFrameUpToMajorSync() {
        val writtenFrames = mutableListOf<ByteArray>()
        val track = object : IecAudioTrack {
            override val sampleRate: Int = 192_000
            override val frameSizeBytes: Int = 16
            override val payload: HbrPayload = HbrPayload.MAT
            override val bufferSizeBytes: Int = 4 * 1024 * 1024
            var written: Int = 0
            var playHead: Int = 0
            override fun write(data: ByteArray, offset: Int, size: Int): Int {
                writtenFrames.add(data.copyOfRange(offset, offset + size))
                written += size
                return size
            }
            override fun play() = Unit
            override fun pause() = Unit
            override fun flush() = Unit
            override fun release() = Unit
            override fun playbackHeadFrames(): Long = (playHead / frameSizeBytes).toLong()
            override fun setVolume(volume: Float) = Unit
            override fun underrunCount(): Int = 0
        }
        val sink = IecPassthroughAudioSink(
            sink = RecordingSink(),
            trackFactory = IecAudioTrackFactory { _, _, _, _ -> track },
            nanoTime = { clock[0] },
            keepAliveThreadEnabled = false
        )
        sink.configure(trueHdFormat(), 0, null)
        sink.play()

        // Major sync every 16 AUs (0, 16, 32, 48, ...):
        // Frame 0 = AUs 0..23, Frame 1 = AUs 24..47 -> Frame 1 starts with minor AUs 24..31,
        // and its first Major Sync is AU 32 at offset 8 + 8*2560 = 20488.
        for (i in 0 until 72) {
            val au = TrueHdMatPackerTest.trueHdAu(frameTime = (i * 40) and 0xFFFF, major = i % 16 == 0)
            assertTrue(sink.handleBuffer(ByteBuffer.wrap(au), i * AU_US, 1))
        }
        assertTrue("expected at least 2 content frames written", writtenFrames.size >= 2)
        // Head is still at Frame 0, so pausing re-queues Frame 1 (which starts on non-major AU 24).
        track.playHead = FRAME
        sink.pause()
        track.playHead = track.written
        sink.keepAliveTick()
        val beforeResume = writtenFrames.size
        assertTrue("silence frames written during pause", beforeResume > 2)

        // Resume: Frame 1 is replayed right after silence; its leading minor AUs 24..31 must be
        // replaced with MAT zero padding while Major Sync AU 32 and subsequent audio stay intact.
        sink.play()
        assertTrue("replayed frame written on resume", writtenFrames.size > beforeResume)
        val resumedFrame = writtenFrames[beforeResume]
        val dataStart = TrueHdMatPacker.BURST_HEADER_SIZE + TrueHdMatPacker.MAT_START_CODE.size
        val majorAt = TrueHdMatPacker.BURST_HEADER_SIZE + 8 * 2560
        assertTrue(
            "leading pre-Major-Sync minor AUs on resume must be zeroed",
            resumedFrame.copyOfRange(dataStart, majorAt).all { it == 0.toByte() }
        )
        assertTrue(
            "Major Sync AU 32 must remain intact on resume",
            TrueHdMatPacker.isMajorSync(resumedFrame, majorAt)
        )
    }

    @Test
    fun trueHdSilence_44k1CarrierSelects44k1SilenceBeforeFirstContentAu() {
        val writtenFrames = mutableListOf<ByteArray>()
        val events = mutableListOf<String>()
        val track = object : IecAudioTrack {
            override val sampleRate: Int = 176_400
            override val frameSizeBytes: Int = 16
            override val payload: HbrPayload = HbrPayload.MAT
            override val bufferSizeBytes: Int = 4 * 1024 * 1024
            var written: Int = 0
            override fun write(data: ByteArray, offset: Int, size: Int): Int {
                writtenFrames.add(data.copyOfRange(offset, offset + size))
                written += size
                return size
            }
            override fun play() = Unit
            override fun pause() = Unit
            override fun flush() = Unit
            override fun release() = Unit
            override fun playbackHeadFrames(): Long = 0L
            override fun setVolume(volume: Float) = Unit
            override fun underrunCount(): Int = 0
        }
        val sink = IecPassthroughAudioSink(
            sink = RecordingSink(),
            trackFactory = IecAudioTrackFactory { _, _, _, _ -> track },
            nanoTime = { clock[0] },
            onDiagnosticEvent = { events.add(it) },
            keepAliveThreadEnabled = false
        )
        val format44k1 = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_TRUEHD)
            .setChannelCount(6)
            .setSampleRate(44_100)
            .build()
        sink.configure(format44k1, 0, null)
        // play() arms keep-alive BEFORE any content AU arrives; rate must come from the 176.4 kHz carrier.
        sink.play()
        sink.pause()
        sink.keepAliveTick()

        assertTrue(events.any { it.contains("iec_truehd_filler kind=silence_au rate=44100") })
        val guardEnd = TrueHdSilenceFeeder.FIRST_MAJOR_SYNC_OFFSET
        val filler = writtenFrames.first()
        assertTrue(TrueHdMatPacker.isMajorSync(filler, guardEnd))
        // Major sync byte 8 holds ratebits in the high nibble: 0x80 = 44.1 kHz.
        assertEquals(0x80.toByte(), filler[guardEnd + 8])
    }

    @Test
    fun trueHdSilence_liveMajorSyncUpgradesFillerTo96kHz71() {
        val writtenFrames = mutableListOf<ByteArray>()
        val events = mutableListOf<String>()
        val track = object : IecAudioTrack {
            override val sampleRate: Int = 192_000
            override val frameSizeBytes: Int = 16
            override val payload: HbrPayload = HbrPayload.MAT
            override val bufferSizeBytes: Int = 4 * 1024 * 1024
            var written: Int = 0
            var playHead: Int = 0
            override fun write(data: ByteArray, offset: Int, size: Int): Int {
                writtenFrames.add(data.copyOfRange(offset, offset + size))
                written += size
                return size
            }
            override fun play() = Unit
            override fun pause() = Unit
            override fun flush() = Unit
            override fun release() = Unit
            override fun playbackHeadFrames(): Long = (playHead / frameSizeBytes).toLong()
            override fun setVolume(volume: Float) = Unit
            override fun underrunCount(): Int = 0
        }
        val sink = IecPassthroughAudioSink(
            sink = RecordingSink(),
            trackFactory = IecAudioTrackFactory { _, _, _, _ -> track },
            nanoTime = { clock[0] },
            onDiagnosticEvent = { events.add(it) },
            keepAliveThreadEnabled = false
        )
        // Simulate MKV container with unknown channelCount and default 48 kHz header;
        // actual stream is 96 kHz 7.1 (3 substreams).
        val containerFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_TRUEHD)
            .setChannelCount(Format.NO_VALUE)
            .setSampleRate(48_000)
            .build()
        sink.configure(containerFormat, 0, null)
        sink.play()

        val profile96k71 = TrueHdSilence.profileFor(sampleRate = 96_000, channelCount = 8)
        val maj = profile96k71.majorTemplate.copyOf()
        val min = profile96k71.minorTemplate.copyOf()
        for (i in 0 until 48) {
            val au = TrueHdSilence.patchAccessUnit(profile96k71, i.toLong(), maj, min).copyOf()
            assertTrue(sink.handleBuffer(ByteBuffer.wrap(au), i * AU_US, 1))
        }
        val contentCount = writtenFrames.size
        track.playHead = track.written
        sink.pause()
        sink.keepAliveTick()

        assertTrue(events.any { it.contains("iec_truehd_filler kind=silence_au rate=96000 ch=8") })
        val filler = writtenFrames[contentCount]
        val guardEnd = TrueHdSilenceFeeder.FIRST_MAJOR_SYNC_OFFSET
        assertTrue(TrueHdMatPacker.isMajorSync(filler, guardEnd))
        assertEquals(0x10.toByte(), filler[guardEnd + 8]) // ratebits=1 (96 kHz)
        assertEquals(3, (filler[guardEnd + 20].toInt() and 0xFF) ushr 4) // 3 substreams (7.1)
    }

    @Test
    fun trueHdAtmos_usesPauseBurstOnIecBurstAnd71SilenceOnMat() {
        fun atmosMajorAu(frameTime: Int): ByteArray {
            val au = TrueHdSilence.profileFor(48_000, 8).majorTemplate.copyOf()
            au[2] = (frameTime shr 8).toByte()
            au[3] = frameTime.toByte()
            // Flag 4 substreams + MSB of substream_info (0xFC) = Dolby Atmos 16-ch presentation.
            au[20] = 0x40.toByte()
            au[21] = 0xFC.toByte()
            return au
        }

        // 1) IEC_BURST + Atmos -> switches to IEC 61937-9 TYPE_PAUSE and sanitizes resume.
        val iecFrames = mutableListOf<ByteArray>()
        val iecEvents = mutableListOf<String>()
        val iecTrack = object : IecAudioTrack {
            override val sampleRate: Int = 192_000
            override val frameSizeBytes: Int = 16
            override val payload: HbrPayload = HbrPayload.IEC_BURST
            override val bufferSizeBytes: Int = 4 * 1024 * 1024
            var written: Int = 0
            var playHead: Int = 0
            override fun write(data: ByteArray, offset: Int, size: Int): Int {
                iecFrames.add(data.copyOfRange(offset, offset + size))
                written += size
                return size
            }
            override fun play() = Unit
            override fun pause() = Unit
            override fun flush() = Unit
            override fun release() = Unit
            override fun playbackHeadFrames(): Long = (playHead / frameSizeBytes).toLong()
            override fun setVolume(volume: Float) = Unit
            override fun underrunCount(): Int = 0
        }
        val iecSink = IecPassthroughAudioSink(
            sink = RecordingSink(),
            trackFactory = IecAudioTrackFactory { _, _, _, _ -> iecTrack },
            nanoTime = { clock[0] },
            onDiagnosticEvent = { iecEvents.add(it) },
            keepAliveThreadEnabled = false
        )
        iecSink.configure(trueHdFormat(), 0, null)
        iecSink.play()
        for (i in 0 until 72) {
            val au = if (i % 16 == 0) {
                atmosMajorAu((i * 40) and 0xFFFF)
            } else {
                TrueHdMatPackerTest.trueHdAu(frameTime = (i * 40) and 0xFFFF, major = false)
            }
            assertTrue(iecSink.handleBuffer(ByteBuffer.wrap(au), i * AU_US, 1))
        }
        val iecContentCount = iecFrames.size
        iecTrack.playHead = FRAME // re-queue Frame 1 (starts on minor AU 24)
        iecSink.pause()
        iecTrack.playHead = iecTrack.written
        iecSink.keepAliveTick()

        assertTrue(iecEvents.any { it.contains("iec_truehd_filler kind=atmos_pause_burst rate=48000") })
        val pauseBurst = iecFrames[iecContentCount]
        val pauseHeader = ByteBuffer.wrap(pauseBurst).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(Iec61937Packer.PREAMBLE1, pauseHeader.getShort(0))
        assertEquals(Iec61937Packer.PREAMBLE2, pauseHeader.getShort(2))
        assertEquals(Iec61937Packer.TYPE_PAUSE.toShort(), pauseHeader.getShort(4))
        assertEquals(960.toShort(), pauseHeader.getShort(Iec61937Packer.DATA_OFFSET))

        // Resuming after Atmos pause burst still zeroes pre-Major-Sync minor AUs 24..31.
        val beforeResume = iecFrames.size
        iecSink.play()
        assertTrue(iecFrames.size > beforeResume)
        val resumedIec = iecFrames[beforeResume]
        val dataStart = TrueHdMatPacker.BURST_HEADER_SIZE + TrueHdMatPacker.MAT_START_CODE.size
        val majorAt = TrueHdMatPacker.BURST_HEADER_SIZE + 8 * 2560
        assertTrue(
            "leading minor AUs after Atmos pause burst must be zeroed",
            resumedIec.copyOfRange(dataStart, majorAt).all { it == 0.toByte() }
        )

        // 2) MAT + Atmos -> uses 7.1 (3-substream) TrueHD silence (cannot send IEC TYPE_PAUSE).
        val matFrames = mutableListOf<ByteArray>()
        val matEvents = mutableListOf<String>()
        val matTrack = object : IecAudioTrack {
            override val sampleRate: Int = 192_000
            override val frameSizeBytes: Int = 16
            override val payload: HbrPayload = HbrPayload.MAT
            override val bufferSizeBytes: Int = 4 * 1024 * 1024
            var written: Int = 0
            var playHead: Int = 0
            override fun write(data: ByteArray, offset: Int, size: Int): Int {
                matFrames.add(data.copyOfRange(offset, offset + size))
                written += size
                return size
            }
            override fun play() = Unit
            override fun pause() = Unit
            override fun flush() = Unit
            override fun release() = Unit
            override fun playbackHeadFrames(): Long = (playHead / frameSizeBytes).toLong()
            override fun setVolume(volume: Float) = Unit
            override fun underrunCount(): Int = 0
        }
        val matSink = IecPassthroughAudioSink(
            sink = RecordingSink(),
            trackFactory = IecAudioTrackFactory { _, _, _, _ -> matTrack },
            nanoTime = { clock[0] },
            onDiagnosticEvent = { matEvents.add(it) },
            keepAliveThreadEnabled = false
        )
        matSink.configure(trueHdFormat(), 0, null)
        matSink.play()
        for (i in 0 until 48) {
            val au = if (i % 16 == 0) {
                atmosMajorAu((i * 40) and 0xFFFF)
            } else {
                TrueHdMatPackerTest.trueHdAu(frameTime = (i * 40) and 0xFFFF, major = false)
            }
            assertTrue(matSink.handleBuffer(ByteBuffer.wrap(au), i * AU_US, 1))
        }
        val matContentCount = matFrames.size
        matTrack.playHead = matTrack.written
        matSink.pause()
        matSink.keepAliveTick()

        assertTrue(matEvents.none { it.contains("atmos_pause_burst") })
        assertTrue(matEvents.any { it.contains("iec_truehd_filler kind=silence_au rate=48000 ch=8") })
        val matSilence = matFrames[matContentCount]
        val guardEnd = TrueHdSilenceFeeder.FIRST_MAJOR_SYNC_OFFSET
        assertTrue(TrueHdMatPacker.isMajorSync(matSilence, guardEnd))
        assertEquals(3, (matSilence[guardEnd + 20].toInt() and 0xFF) ushr 4) // 7.1 (3 substreams)
    }

    private fun sink(
        track: IecAudioTrack,
        events: MutableList<String> = mutableListOf(),
        keepAlive: Boolean = true,
        dtsKeepAlive: Boolean = true
    ): IecPassthroughAudioSink = IecPassthroughAudioSink(
        sink = RecordingSink(),
        trackFactory = object : IecAudioTrackFactory {
            override fun open(sampleRate: Int, channelCount: Int, bufferSizeBytes: Int, sessionId: Int) = track
            override fun iec61937Ready(): Boolean = true
        },
        nanoTime = { clock[0] },
        onDiagnosticEvent = { events.add(it) },
        keepAliveEnabled = keepAlive,
        keepAliveThreadEnabled = false,
        dtsKeepAliveEnabled = dtsKeepAlive,
        // Existing keep-alive ledger tests signature-match the static padding-only MAT frame;
        // TrueHD silence-AU filler behavior is tested directly above and in TrueHdSilenceTest.
        trueHdSilenceEnabled = false
    )

    private fun feedDts(
        sink: IecPassthroughAudioSink,
        units: IntRange,
        ptsStartUs: Long,
        core: ByteArray = silence51()
    ) {
        var pts = ptsStartUs
        for (i in units) {
            val au = core + ByteArray(64) { (i and 0x7F).toByte() }
            assertTrue("unit $i", sink.handleBuffer(ByteBuffer.wrap(au), pts, 1))
            pts += DTS_AU_US
        }
    }

    private fun dtsFiller(): ByteArray = Iec61937Packer.packDtsHd(
        silence51(),
        Iec61937Packer.dtsHdIecPeriod(8, DtsSilence.SAMPLE_COUNT)
    )

    private fun silence51(): ByteArray = DtsSilence.frameFor(CORE_5_1)!!

    private fun withSampleRateCode(frame: ByteArray, code: Int): ByteArray {
        val out = frame.copyOf()
        out[8] = ((out[8].toInt() and 0xC3) or (code shl 2)).toByte()
        return out
    }

    private fun withoutLfe(frame: ByteArray): ByteArray {
        val out = frame.copyOf()
        out[10] = (out[10].toInt() and 0xF9).toByte()
        return out
    }

    private fun swapped(frame: ByteArray): ByteArray {
        val out = frame.copyOf()
        for (i in 0 until out.size - 1 step 2) {
            val b = out[i]
            out[i] = out[i + 1]
            out[i + 1] = b
        }
        return out
    }

    @Test
    fun pause_whenPartialFrameCannotFinish_preservesBurstAlignmentOnResume() {
        val stream = java.io.ByteArrayOutputStream()
        var allowBytes = Int.MAX_VALUE
        val track = object : IecAudioTrack {
            override val sampleRate: Int = 192_000
            override val frameSizeBytes: Int = 16
            override val payload: HbrPayload = HbrPayload.IEC_BURST
            override val bufferSizeBytes: Int = 4 * 1024 * 1024
            var written: Int = 0
            var playHead: Int = 0
            override fun write(data: ByteArray, offset: Int, size: Int): Int {
                val take = minOf(size, allowBytes)
                if (take <= 0) return 0
                stream.write(data, offset, take)
                written += take
                allowBytes -= take
                return take
            }
            override fun play() = Unit
            override fun pause() = Unit
            override fun flush() = Unit
            override fun release() = Unit
            override fun playbackHeadFrames(): Long = (playHead / frameSizeBytes).toLong()
            override fun setVolume(volume: Float) = Unit
            override fun underrunCount(): Int = 0
        }
        val sink = IecPassthroughAudioSink(
            sink = RecordingSink(),
            trackFactory = IecAudioTrackFactory { _, _, _, _ -> track },
            keepAliveThreadEnabled = false
        )
        sink.configure(trueHdFormat(), 0, null)
        sink.play()

        // Write one full frame, then allow only half of the second frame so pendingOffset > 0.
        allowBytes = FRAME + FRAME / 2
        feed(sink, 0 until 72, ptsStartUs = 0L, expectAccepted = null)
        assertEquals(FRAME + FRAME / 2, track.written)

        // Buffer is now full (allowBytes == 0): pause's finishPartialFrame() cannot finish the second frame.
        sink.pause()

        // Resume with space available: the remaining half of frame 2 must complete cleanly on the burst boundary.
        allowBytes = Int.MAX_VALUE
        sink.play()
        val bytes = stream.toByteArray()
        assertEquals("written bytes must end on exact MAT burst boundary", 0, bytes.size % FRAME)
        assertTrue("expected at least 2 complete frames", bytes.size >= 2 * FRAME)
        for (frameIndex in 0 until bytes.size / FRAME) {
            val base = frameIndex * FRAME
            assertEquals("frame $frameIndex Pa lo", 0x72.toByte(), bytes[base])
            assertEquals("frame $frameIndex Pa hi", 0xF8.toByte(), bytes[base + 1])
            assertEquals("frame $frameIndex Pb lo", 0x1F.toByte(), bytes[base + 2])
            assertEquals("frame $frameIndex Pb hi", 0x4E.toByte(), bytes[base + 3])
        }
    }

    @Test
    fun handleDiscontinuity_underKeepAlive_finishesPartialFrameAndAnchorsAtRealEnd() {
        val stream = java.io.ByteArrayOutputStream()
        var allowBytes = Int.MAX_VALUE
        val track = object : IecAudioTrack {
            override val sampleRate: Int = 192_000
            override val frameSizeBytes: Int = 16
            override val payload: HbrPayload = HbrPayload.IEC_BURST
            override val bufferSizeBytes: Int = 4 * 1024 * 1024
            var written: Int = 0
            var playHead: Int = 0
            override fun write(data: ByteArray, offset: Int, size: Int): Int {
                val take = minOf(size, allowBytes)
                if (take <= 0) return 0
                stream.write(data, offset, take)
                written += take
                allowBytes -= take
                return take
            }
            override fun play() = Unit
            override fun pause() = Unit
            override fun flush() = Unit
            override fun release() = Unit
            override fun playbackHeadFrames(): Long = (playHead / frameSizeBytes).toLong()
            override fun setVolume(volume: Float) = Unit
            override fun underrunCount(): Int = 0
        }
        var clockNanos = 1_000_000_000L
        val sink = IecPassthroughAudioSink(
            sink = RecordingSink(),
            trackFactory = IecAudioTrackFactory { _, _, _, _ -> track },
            nanoTime = { clockNanos },
            keepAliveThreadEnabled = false
        )
        sink.configure(trueHdFormat(), 0, null)
        sink.play()

        // Leave a partial second frame in flight, then open space before handleDiscontinuity().
        allowBytes = FRAME + FRAME / 2
        feed(sink, 0 until 72, ptsStartUs = 0L, expectAccepted = null)
        assertEquals(FRAME + FRAME / 2, track.written)

        allowBytes = Int.MAX_VALUE
        sink.handleDiscontinuity()
        // Partial frame must have been finished cleanly to a 61,440-byte burst boundary.
        assertEquals(2 * FRAME, track.written)

        // Feed new timeline starting at 10_000_000L while head is still at 0 (unplayed pre-discontinuity audio).
        feed(sink, 0 until 48, ptsStartUs = 10_000_000L)
        assertEquals(10_000_000L, sink.getCurrentPositionUs(false))

        // Once pre-discontinuity audio plays out, position stays at 10_000_000L and advances only for new content.
        track.playHead = 2 * FRAME
        assertEquals(10_000_000L, sink.getCurrentPositionUs(false))
        clockNanos += 20_000_000L
        track.playHead = 3 * FRAME
        val posAfterNewFrame = sink.getCurrentPositionUs(false)
        assertEquals(10_020_000L, posAfterNewFrame)
    }

    @Test
    fun keepAliveWindow_preservesInvariantsAndDisablesOnTooSmallBuffers() {
        // 1000 ms buffer -> exact defaults (120 ms cap / 80 ms pause low-water / 40 ms playing low-water).
        val normal = iecKeepAliveWindow(
            bufferBytes = 50 * FRAME,
            frameSizeBytes = 16,
            sampleRate = 192_000,
            fillerBytes = FRAME
        )!!
        assertEquals(120L * 192, normal.capFrames)
        assertEquals(80L * 192, normal.lowWaterFrames)
        assertEquals(40L * 192, normal.playingLowWaterFrames)

        // 80 ms (4 MAT frames) -> scaled so a full frame fits at cap (60 ms) and live playback keeps 40 ms headroom above low-water (20 ms).
        val tight80 = iecKeepAliveWindow(
            bufferBytes = 4 * FRAME,
            frameSizeBytes = 16,
            sampleRate = 192_000,
            fillerBytes = FRAME
        )!!
        assertEquals(60L * 192, tight80.capFrames)
        assertEquals(20L * 192, tight80.lowWaterFrames)
        assertEquals(20L * 192, tight80.playingLowWaterFrames)

        // 60 ms (3 MAT frames) -> minimum viable TrueHD keep-alive buffer (40 ms cap / 20 ms low-water).
        val tight60 = iecKeepAliveWindow(
            bufferBytes = 3 * FRAME,
            frameSizeBytes = 16,
            sampleRate = 192_000,
            fillerBytes = FRAME
        )!!
        assertEquals(40L * 192, tight60.capFrames)
        assertEquals(20L * 192, tight60.lowWaterFrames)
        assertEquals(20L * 192, tight60.playingLowWaterFrames)

        // 40 ms (2 MAT frames) or 25 ms (1.25 MAT frames) -> too small for clean keep-alive -> disabled.
        assertEquals(null, iecKeepAliveWindow(2 * FRAME, 16, 192_000, FRAME))
        assertEquals(null, iecKeepAliveWindow(FRAME + FRAME / 4, 16, 192_000, FRAME))

        // DTS-HD 512-sample core burst (10.67 ms = 32,768 bytes): 60 ms works, 30 ms disables.
        val dtsFillerBytes = dtsFiller().size
        val dts60 = iecKeepAliveWindow(3 * FRAME, 16, 192_000, dtsFillerBytes)!!
        val dtsFillerFrames = dtsFillerBytes.toLong() / 16
        assertTrue(dts60.lowWaterFrames >= 20L * 192)
        assertTrue(dts60.capFrames - dts60.lowWaterFrames >= dtsFillerFrames)
        assertTrue(dts60.capFrames + dtsFillerFrames <= (3L * FRAME) / 16)
        assertEquals(null, iecKeepAliveWindow(30 * 192 * 16, 16, 192_000, dtsFillerBytes))
    }

    @Test
    fun whilePlaying_toleratesJitterBelowPauseLowWaterWithoutInjectingTrueHdSilence() {
        val writtenFrames = mutableListOf<ByteArray>()
        val events = mutableListOf<String>()
        val track = object : IecAudioTrack {
            override val sampleRate: Int = 192_000
            override val frameSizeBytes: Int = 16
            override val payload: HbrPayload = HbrPayload.MAT
            override val bufferSizeBytes: Int = 4 * 1024 * 1024
            var written: Int = 0
            var playHead: Int = 0
            override fun write(data: ByteArray, offset: Int, size: Int): Int {
                writtenFrames.add(data.copyOfRange(offset, offset + size))
                written += size
                return size
            }
            override fun play() = Unit
            override fun pause() = Unit
            override fun flush() = Unit
            override fun release() = Unit
            override fun playbackHeadFrames(): Long = (playHead / frameSizeBytes).toLong()
            override fun setVolume(volume: Float) = Unit
            override fun underrunCount(): Int = 0
        }
        val sink = IecPassthroughAudioSink(
            sink = RecordingSink(),
            trackFactory = IecAudioTrackFactory { _, _, _, _ -> track },
            nanoTime = { clock[0] },
            onDiagnosticEvent = { events.add(it) },
            keepAliveThreadEnabled = false,
            trueHdSilenceEnabled = true
        )
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        assertTrue(events.any { it.contains("capMs=120 lowWaterMs=80 playingLowWaterMs=40") })

        // Feed until the live queue sits at the 120 ms cap (6 MAT frames). Major sync every 16 AUs
        // so frames after frame 0 start with minor AUs.
        var au = 0
        while (au < 400) {
            track.playHead = au * 16
            val unit = TrueHdMatPackerTest.trueHdAu(frameTime = (au * 40) and 0xFFFF, major = au % 16 == 0)
            if (!sink.handleBuffer(ByteBuffer.wrap(unit), au * AU_US, 1)) break
            au++
        }
        val framesAtCap = writtenFrames.size
        assertTrue("expected at least 6 MAT frames queued", framesAtCap >= 6)

        // Simulate 60 ms and 80 ms of playback-thread / HAL DMA jitter (queue dips to 60 ms and 40 ms,
        // both below the 80 ms pause low-water): keepAliveTick must NOT inject silence during playback.
        track.playHead = track.written - 3 * FRAME // 60 ms queued
        sink.keepAliveTick()
        assertEquals("60 ms queued during live playback must not inject silence", framesAtCap, writtenFrames.size)

        track.playHead = track.written - 2 * FRAME // 40 ms queued
        sink.keepAliveTick()
        assertEquals("40 ms queued during live playback must not inject silence", framesAtCap, writtenFrames.size)

        // Resuming content writes must pass the next minor-AU-leading frame through untouched (not sanitized).
        val nextCountBefore = writtenFrames.size
        var added = 0
        while (added < 48 && writtenFrames.size == nextCountBefore) {
            val unit = TrueHdMatPackerTest.trueHdAu(frameTime = (au * 40) and 0xFFFF, major = au % 16 == 0)
            if (sink.handleBuffer(ByteBuffer.wrap(unit), au * AU_US, 1)) {
                au++
                added++
            } else {
                track.playHead += FRAME
            }
        }
        assertTrue("content frame written after jitter", writtenFrames.size > nextCountBefore)
        val dataStart = TrueHdMatPacker.BURST_HEADER_SIZE + TrueHdMatPacker.MAT_START_CODE.size
        val postJitterFrame = writtenFrames[nextCountBefore]
        assertTrue(
            "leading minor AU must remain intact when no silence was injected",
            postJitterFrame.copyOfRange(dataStart, dataStart + 16).any { it != 0.toByte() }
        )

        // True stall (only 20 ms = 1 frame left while playing): emergency guard writes just 1 silence frame
        // to lift the queue back to 40 ms instead of dumping 60 ms of silence into live playback.
        val beforeEmergency = writtenFrames.size
        track.playHead = track.written - FRAME
        sink.keepAliveTick()
        assertEquals("emergency playing guard writes a single 20 ms silence frame", beforeEmergency + 1, writtenFrames.size)

        // While paused, keep-alive still fills all the way up to the 80 ms pause low-water (4 frames).
        sink.pause()
        track.playHead = track.written
        val beforePause = writtenFrames.size
        sink.keepAliveTick()
        assertEquals("paused hold still fills to 80 ms (4 MAT frames)", beforePause + 4, writtenFrames.size)
    }

    @Test
    fun tightBuffer80ms_scalesKeepAliveSoLivePlaybackNeverInjectsFiller() {
        val fillerSig = Iec61937Packer.packTrueHdInPlace(TrueHdMatPacker.paddingOnlyFrame())
        val track = BoundedHeadTrack(capacityBytes = 4 * FRAME, fillerSignature = fillerSig)
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        assertTrue(sink.isKeepAliveActive)
        assertTrue(events.any { it.contains("capMs=60 lowWaterMs=20") })

        // Steady-state live playback: fill, advance 1 frame at a time, tick keep-alive every step.
        var au = 0
        repeat(10) {
            while (au < 2_000 && offer(sink, au)) au++
            sink.keepAliveTick()
            track.advance(FRAME)
            clock[0] += 20_000_000L
        }
        assertTrue("live playback on 80 ms buffer must not inject filler", track.fillerWrites == 0)
        assertTrue("no partial filler splits", track.partialWrites == 0)

        // Pause: once queue drains below 20 ms, keep-alive writes a whole 20 ms filler frame cleanly.
        sink.pause()
        track.playOut()
        sink.keepAliveTick()
        assertTrue("pause still keeps HDMI alive with whole filler frames", track.fillerWrites >= 1)
        assertEquals(0, track.written % FRAME)
    }

    @Test
    fun tinyBuffer40ms_disablesKeepAliveCleanlyInsteadOfInjectingFillerOrSplitting() {
        val fillerSig = Iec61937Packer.packTrueHdInPlace(TrueHdMatPacker.paddingOnlyFrame())
        val track = BoundedHeadTrack(capacityBytes = 2 * FRAME, fillerSignature = fillerSig)
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()

        assertFalse("keep-alive must not arm on 40 ms (2-frame) buffer", sink.isKeepAliveActive)
        assertTrue(events.any { it.startsWith("iec_keepalive_skipped reason=small_buffer") })

        var au = 0
        repeat(8) {
            while (au < 2_000 && offer(sink, au)) au++
            sink.keepAliveTick()
            track.advance(FRAME)
            clock[0] += 20_000_000L
        }
        assertEquals("zero filler injected during live playback", 0, track.fillerWrites)
        sink.pause()
        assertEquals("normal track pause used when keep-alive is off", 1, track.pauses)
        sink.flush()
        assertEquals("normal track flush used when keep-alive is off", 1, track.flushes)
    }

    @Test
    fun keepAliveTick_duringLivePlayback_drainsReadyPendingContentInsteadOfInjectingFiller() {
        val track = HeadTrack()
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()

        // Fill up to the 120 ms cap so the last accepted batch leaves a ready MAT frame in pendingFrames.
        var au = 0
        while (au < 2_000) {
            track.playHead = au * 16
            if (!offer(sink, au)) break
            au++
        }
        assertEquals(0, track.writes.count { it.filler })

        // Simulate a sudden HAL DMA burst dropping queued audio to 20 ms (< 40 ms playingLowWater)
        // while ready content is already waiting in pendingFrames.
        val contentBefore = track.contents.size
        track.playHead = track.written - FRAME
        sink.keepAliveTick()

        assertEquals(
            "keepAliveTick must drain ready pending content instead of injecting silence during live playback",
            0,
            track.writes.count { it.filler }
        )
        assertTrue(
            "expected pending content frame to be written by keepAliveTick",
            track.contents.size > contentBefore
        )
        assertTrue(events.none { it.startsWith("iec_keepalive_live_inject") })
    }

    @Test
    fun coarseHalDmaStep_expandsAdaptiveCapAutomatically_withoutAffectingSmoothHals() {
        // Smooth HAL (20 ms steps): cap stays at default 120 ms.
        val smoothTrack = HeadTrack()
        val smoothEvents = mutableListOf<String>()
        val smoothSink = sink(smoothTrack, smoothEvents)
        smoothSink.configure(trueHdFormat(), 0, null)
        smoothSink.play()
        var au = 0
        repeat(144) { if (offer(smoothSink, au)) au++ }
        repeat(6) {
            smoothTrack.playHead += FRAME
            clock[0] += 20_000_000L
            while (au < 2_000 && offer(smoothSink, au)) au++
        }
        assertTrue(
            "smooth 20 ms HAL steps must not expand the 120 ms cap",
            smoothEvents.none { it.startsWith("iec_keepalive_cap_expanded") }
        )

        // Coarse Fire TV-like HAL (80 ms DMA jump in 10 ms wall time): cap expands automatically.
        val coarseTrack = HeadTrack()
        val coarseEvents = mutableListOf<String>()
        val coarseSink = sink(coarseTrack, coarseEvents)
        coarseSink.configure(trueHdFormat(), 0, null)
        coarseSink.play()
        au = 0
        repeat(168) { if (offer(coarseSink, au)) au++ }
        // Prime headMoving with an initial small step, then simulate an 80 ms (4 MAT frames) DMA burst in 10 ms.
        coarseTrack.playHead = FRAME
        clock[0] += 20_000_000L
        while (au < 2_000 && offer(coarseSink, au)) au++
        coarseTrack.playHead += 4 * FRAME
        clock[0] += 10_000_000L
        while (au < 2_000 && offer(coarseSink, au)) au++

        assertTrue(
            "coarse 80 ms DMA step should expand adaptive cap, events=$coarseEvents",
            coarseEvents.any { it.startsWith("iec_keepalive_cap_expanded capMs=180 reason=dma_step_80ms") }
        )
        val queuedAfterExpand = coarseTrack.written - coarseTrack.playHead
        assertTrue(
            "queue should now fill past 120 ms cap (was ${queuedAfterExpand / FRAME} frames)",
            queuedAfterExpand > CAP_BYTES
        )
    }

    @Test
    fun emergencyLiveInject_emitsDiagnosticAndExpandsAdaptiveCap() {
        val track = HeadTrack()
        val events = mutableListOf<String>()
        val sink = sink(track, events)
        sink.configure(trueHdFormat(), 0, null)
        sink.play()
        feed(sink, 0 until 48, ptsStartUs = 0L)
        assertEquals(0, track.writes.count { it.filler })

        // Genuine stall: pendingFrames is empty and only 20 ms (1 frame) remains in track.
        track.playHead = track.written - FRAME
        sink.keepAliveTick()

        assertEquals(1, track.writes.count { it.filler })
        assertTrue(events.any { it.startsWith("iec_keepalive_live_inject queuedMs=20 frames=1 capMs=180") })
        assertTrue(events.any { it.startsWith("iec_keepalive_cap_expanded capMs=180 reason=live_inject") })
    }

    private fun plainDtsFormat(): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_DTS)
        .setChannelCount(6)
        .setSampleRate(48_000)
        .build()

    private fun feed(
        sink: IecPassthroughAudioSink,
        units: IntRange,
        ptsStartUs: Long,
        expectAccepted: Boolean? = true
    ) {
        var pts = ptsStartUs
        for (i in units) {
            val au = TrueHdMatPackerTest.trueHdAu(frameTime = (i * 40) and 0xFFFF, major = i == units.first)
            val accepted = sink.handleBuffer(ByteBuffer.wrap(au), pts, 1)
            if (expectAccepted != null) assertEquals("unit $i", expectAccepted, accepted)
            pts += AU_US
        }
    }

    /** One access unit, offered the way the player does it: a refused unit is offered again later. */
    private fun offer(sink: IecPassthroughAudioSink, au: Int): Boolean {
        val unit = TrueHdMatPackerTest.trueHdAu(frameTime = (au * 40) and 0xFFFF, major = au % 24 == 0)
        return sink.handleBuffer(ByteBuffer.wrap(unit), au * AU_US, 1)
    }

    private fun assertRange(data: ByteArray, offset: Int, expected: ByteArray) {
        for (i in expected.indices) assertEquals("offset ${offset + i}", expected[i], data[offset + i])
    }

    private fun trueHdFormat(): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_TRUEHD)
        .setChannelCount(8)
        .setSampleRate(48_000)
        .build()

    private fun dtsHdFormat(): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
        .setChannelCount(8)
        .setSampleRate(48_000)
        .build()

    private class Write(val bytes: Int, val filler: Boolean)

    /** A track whose playback head only moves when the test says so. */
    private class HeadTrack(
        private val fillerSignature: ByteArray = Iec61937Packer.packTrueHdInPlace(TrueHdMatPacker.paddingOnlyFrame()),
        override val payload: HbrPayload = HbrPayload.IEC_BURST
    ) : IecAudioTrack {
        override val sampleRate: Int = 192_000
        override val frameSizeBytes: Int = 16
        override val bufferSizeBytes: Int = 4 * 1024 * 1024
        var written: Int = 0
        var playHead: Int = 0
        var stamp: IecAudioTimestampSample? = null
        var latencyUs = 0L
        override fun timestamp() = stamp
        override fun outputLatencyUs() = latencyUs
        var plays = 0
        var pauses = 0
        var flushes = 0
        val writes = mutableListOf<Write>()
        val contents = mutableListOf<ByteArray>()

        override fun write(data: ByteArray, offset: Int, size: Int): Int {
            val filler = size == fillerSignature.size && data.contentEquals(fillerSignature)
            writes.add(Write(size, filler))
            if (!filler) contents.add(data.copyOfRange(offset, offset + size))
            written += size
            return size
        }

        fun playOut() {
            playHead = written
        }

        override fun play() {
            plays++
        }

        override fun pause() {
            pauses++
        }

        override fun flush() {
            flushes++
        }

        override fun release() = Unit
        override fun playbackHeadFrames(): Long = (playHead / frameSizeBytes).toLong()
        override fun setVolume(volume: Float) = Unit
        override fun underrunCount(): Int = 0
    }

    /** Like a platform AudioTrack: a fixed buffer, and once play() is called it only starts when that buffer is full. */
    private class FillTrack(
        private val capacityBytes: Int,
        private val startsWhenFull: Boolean = true
    ) : IecAudioTrack {
        override val sampleRate: Int = 192_000
        override val frameSizeBytes: Int = 16
        override val payload: HbrPayload = HbrPayload.IEC_BURST
        override val bufferSizeBytes: Int = capacityBytes
        var written: Int = 0
        var head: Int = 0
        var running = false
        private var playCalled = false

        override fun write(data: ByteArray, offset: Int, size: Int): Int {
            val count = minOf(size, capacityBytes - (written - head))
            written += count
            maybeStart()
            return count
        }

        fun advance(bytes: Int) {
            if (running) head = minOf(written, head + bytes)
        }

        private fun maybeStart() {
            if (playCalled && startsWhenFull && written - head >= capacityBytes) running = true
        }

        override fun play() {
            playCalled = true
            maybeStart()
        }

        override fun pause() {
            playCalled = false
            running = false
        }

        override fun flush() = Unit
        override fun release() = Unit
        override fun playbackHeadFrames(): Long = (head / frameSizeBytes).toLong()
        override fun setVolume(volume: Float) = Unit
        override fun underrunCount(): Int = 0
    }

    private class BoundedHeadTrack(
        private val capacityBytes: Int,
        private val fillerSignature: ByteArray
    ) : IecAudioTrack {
        override val sampleRate: Int = 192_000
        override val frameSizeBytes: Int = 16
        override val payload: HbrPayload = HbrPayload.IEC_BURST
        override val bufferSizeBytes: Int = capacityBytes
        var written: Int = 0
        var head: Int = 0
        var pauses: Int = 0
        var flushes: Int = 0
        var fillerWrites: Int = 0
        var partialWrites: Int = 0

        override fun write(data: ByteArray, offset: Int, size: Int): Int {
            val room = capacityBytes - (written - head)
            if (room <= 0) return 0
            val count = minOf(size, room)
            if (count < size) partialWrites++
            if (offset == 0 && count == fillerSignature.size && data.contentEquals(fillerSignature)) {
                fillerWrites++
            }
            written += count
            return count
        }

        fun advance(bytes: Int) {
            head = minOf(written, head + bytes)
        }

        fun playOut() {
            head = written
        }

        override fun play() = Unit
        override fun pause() { pauses++ }
        override fun flush() { flushes++ }
        override fun release() = Unit
        override fun playbackHeadFrames(): Long = (head / frameSizeBytes).toLong()
        override fun setVolume(volume: Float) = Unit
        override fun underrunCount(): Int = 0
    }

    private class RecordingSink : AudioSink {
        override fun setListener(listener: AudioSink.Listener) = Unit
        override fun supportsFormat(format: Format): Boolean = true
        override fun getFormatSupport(format: Format): Int = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
            AudioOffloadSupport.DEFAULT_UNSUPPORTED
        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 0L
        override fun getAudioTrackBufferSizeUs(): Long = C.TIME_UNSET
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) = Unit
        override fun play() = Unit
        override fun handleDiscontinuity() = Unit
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            buffer.position(buffer.limit())
            return true
        }
        override fun playToEndOfStream() = Unit
        override fun isEnded(): Boolean = true
        override fun hasPendingData(): Boolean = false
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit
        override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) = Unit
        override fun getSkipSilenceEnabled(): Boolean = false
        override fun setAudioAttributes(audioAttributes: androidx.media3.common.AudioAttributes) = Unit
        override fun getAudioAttributes(): androidx.media3.common.AudioAttributes? = null
        override fun setAudioSessionId(audioSessionId: Int) = Unit
        override fun setAuxEffectInfo(auxEffectInfo: androidx.media3.common.AuxEffectInfo) = Unit
        override fun enableTunnelingV21() = Unit
        override fun disableTunneling() = Unit
        override fun setVolume(volume: Float) = Unit
        override fun pause() = Unit
        override fun flush() = Unit
        override fun reset() = Unit
        override fun release() = Unit
    }

    private companion object {
        const val FRAME = Iec61937Packer.TRUEHD_IEC_SIZE
        const val AU_US = 833L
        const val DTS_AU_US = 10_667L
        val CORE_5_1 = DtsSilence.CoreHeader(sampleCount = 512, amode = 9, sampleRate = 48_000, lfe = true)
        val CORE_2_0 = DtsSilence.CoreHeader(sampleCount = 512, amode = 2, sampleRate = 48_000, lfe = false)
        const val CAP_BYTES = IecPassthroughAudioSink.KEEP_ALIVE_CAP_MS * 192_000L / 1000L * 16L
    }
}
