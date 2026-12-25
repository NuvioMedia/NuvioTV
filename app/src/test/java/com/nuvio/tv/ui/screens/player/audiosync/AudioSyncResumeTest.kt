package com.nuvio.tv.ui.screens.player.audiosync

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.text.CuesWithTiming
import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.ui.screens.player.PlayerRuntimeController
import com.nuvio.tv.ui.screens.player.PlayerUiState
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import java.io.File
import java.util.concurrent.ExecutorService
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AudioSyncResumeTest {
    private val context = mockk<Context>()
    private val saved = mutableMapOf<String, String>()
    private var writes = 0
    private var scans = 0
    private val dialogue = lines(180)

    init {
        val resources = mockk<Resources>()
        val preferences = mockk<SharedPreferences>()
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.filesDir } returns File("build/tmp/no-speech-model")
        every { context.resources } returns resources
        every { resources.openRawResource(any()) } answers {
            File("src/main/res/raw/silero_vad_v5_16k.bin").inputStream()
        }
        every { context.getSharedPreferences(any(), any()) } returns preferences
        every { preferences.getString(any(), null) } answers { saved[firstArg<String>()] }
        every { preferences.contains(any()) } answers { firstArg<String>() in saved }
        every { preferences.all } answers {
            scans++
            saved.toMap()
        }
        every { preferences.edit() } returns editor
        every { editor.putString(any(), any()) } answers {
            saved[firstArg<String>()] = secondArg<String>()
            writes++
            editor
        }
        every { editor.remove(any()) } answers {
            saved.remove(firstArg<String>())
            editor
        }
    }

    private fun lines(seed: Int): List<Triple<Long, Long, String>> {
        val random = Random(seed)
        var time = 0L
        return List(1_200) { i ->
            val start = time + random.nextLong(300L, 4_000L)
            time = start + random.nextLong(800L, 4_000L)
            Triple(start, time, "Dialogue $i")
        }
    }

    private inner class Playback(var media: String) {
        private val events = ArrayDeque<AudioSyncStatus>()
        private var now = 0L
        private val worker = mockk<ExecutorService>(relaxed = true).also { executor ->
            every { executor.execute(any()) } answers { firstArg<Runnable>().run() }
        }
        val timeline = SpeechTimeline()
        val controller = AudioSubtitleSyncController(
            context = context,
            manualDelayMs = { 0 },
            mediaKey = { media },
            onStatus = { events.add(it) },
            requestSwitch = {},
            timeline = timeline,
            aligner = worker,
        )

        fun start(url: String, lines: List<Triple<Long, Long, String>>) {
            controller.startSession(url, lines.map { (start, end, text) ->
                CuesWithTiming(listOf(Cue.Builder().setText(text).build()), start * 1000L, (end - start) * 1000L)
            })
        }

        fun next() = events.removeFirst()

        fun align(positionMs: Long = 0L) {
            now += 10_000L
            controller.onPlaybackPosition(positionMs, now = now)
        }

        fun hear(lines: List<Triple<Long, Long, String>>, shiftMs: Long = 4_000L) {
            record(lines, shiftMs, 0, 10_000)
            align()
        }

        fun hearContradictoryAudio(resume: Long) {
            // The tracker needs two agreeing local estimates before changing the mapping.
            val first = (resume / SpeechTimeline.FRAME_DURATION_MS).toInt()
            record(dialogue, -2_000L, first, 3_750)
            align(resume)
            record(dialogue, -2_000L, first + 3_750, 300)
            align(resume + 10_000L)
            assertIs<AudioSyncStatus.Adjusted>(next())
        }

        fun record(lines: List<Triple<Long, Long, String>>, shiftMs: Long, first: Int, frames: Int) {
            val offset = shiftMs + SubtitleAudioAligner.DETECTOR_BIAS_MS.toLong()
            val track = SubtitleSpeechTrack.fromCues(lines.map { (start, end, text) ->
                Triple(start + offset, end + offset, text)
            })
            track.render(first, first + frames, 1.0).forEachIndexed { index, p ->
                timeline.record(first + index, p.toFloat())
            }
        }
    }

    private fun play(
        media: String = "file",
        url: String = "sub",
        lines: List<Triple<Long, Long, String>> = dialogue,
        position: Long = 0L,
        check: Playback.() -> Unit,
    ) {
        val playback = Playback(media)
        val controller = playback.controller
        try {
            controller.onSourceChanged("stream?start=$position")
            controller.onPlaybackPosition(position)
            playback.start(url, lines)
            playback.check()
        } finally {
            controller.release()
        }
    }

    @Test
    fun lateVideoHashKeepsTheListenerUntilTheSourceChanges() = runTest {
        val runtime = mockk<PlayerRuntimeController>(relaxed = true)
        val player = mockk<ExoPlayer>(relaxed = true)
        val playbackScope = backgroundScope
        every { runtime.context } returns context
        every { runtime.scope } returns playbackScope
        every { runtime.currentInternalPlayerEngine } returns InternalPlayerEngine.EXOPLAYER
        every { runtime._exoPlayer } returns player
        every { player.currentTracks } returns Tracks.EMPTY
        every { runtime._uiState } returns MutableStateFlow(PlayerUiState())
        every { runtime.currentHeaders } returns emptyMap()
        every { runtime.currentStreamUrl } returns "stream"
        every { runtime.currentStreamBluray } returns null
        every { runtime.discTitlePlaylists } returns emptyMap()
        every { runtime.currentVideoHash } returns null
        mockkObject(AudioSyncFallback.Companion, AudioSyncSettings) {
            every { AudioSyncFallback.initialize(any()) } returns Unit
            every { AudioSyncSettings.fallbackEnabled } returns MutableStateFlow(true)
            try {
                val listener = assertNotNull(AudioSyncFallback.of(runtime))
                every { runtime.currentVideoHash } returns "abcdef0123456789"
                every { runtime.currentVideoSize } returns 1_000_000L
                assertSame(listener, AudioSyncFallback.of(runtime))
                every { runtime.currentStreamUrl } returns "another-stream"
                assertNotSame(listener, assertNotNull(AudioSyncFallback.of(runtime)))
            } finally {
                AudioSyncFallback.release(runtime)
            }
        }
    }

    @Test
    fun nextSessionReadsTheLatestMediaKeyWithoutDiscardingSpeech() {
        play(media = "url:old") {
            assertEquals(AudioSyncStatus.Listening, next())
            controller.stopSession()
            record(dialogue, 4_000L, 0, 10_000)
            media = "video:resolved"
            start("sub", dialogue)
            assertEquals(AudioSyncStatus.Listening, next())
            align()
            assertIs<AudioSyncStatus.Synced>(next())
        }
        play(media = "url:old") { assertEquals(AudioSyncStatus.Listening, next()) }
        play(media = "video:resolved") { assertIs<AudioSyncStatus.Synced>(next()) }
    }

    @Test
    fun restoresConfirmedSpeechTimingBeforeHearingAnyAudioOnResume() {
        play {
            assertEquals(AudioSyncStatus.Listening, next())
            assertTrue(saved.isEmpty())
            hear(dialogue)
            val sync = assertIs<AudioSyncStatus.Synced>(next())
            assertTrue(abs(sync.offsetMs - 4_000L) < 100)
            assertEquals(1, saved.size)
        }
        play(position = 45 * 60_000L, url = "sub?renewed") {
            val sync = assertIs<AudioSyncStatus.Synced>(next())
            assertTrue(abs(sync.offsetMs - 4_000L) < 100)
            assertEquals(0, timeline.knownFrameCount())
            assertTrue(controller.isModelConfirmed)
        }
        play(media = "other cut") { assertEquals(AudioSyncStatus.Listening, next()) }
        play(lines = dialogue.drop(1)) { assertEquals(AudioSyncStatus.Listening, next()) }
    }

    @Test
    fun refinementReplacesThePreviousShiftForTheNextResume() {
        play {
            assertEquals(AudioSyncStatus.Listening, next())
            hear(dialogue)
            assertIs<AudioSyncStatus.Synced>(next())
        }
        play {
            assertIs<AudioSyncStatus.Synced>(next())
            writes = 0
            hear(dialogue, shiftMs = 4_450L)
            // Refinements update the mapping silently.
            assertEquals(1, writes)
        }
        play(position = 45 * 60_000L) {
            val sync = assertIs<AudioSyncStatus.Synced>(next())
            assertTrue(abs(sync.offsetMs - 4_450L) < 100)
        }
    }

    @Test
    fun resumedDistantLockCanStillBeReplacedAcrossTheWholeVideo() {
        val resume = 45 * 60_000L
        play {
            assertEquals(AudioSyncStatus.Listening, next())
            for (minute in listOf(15, 56, 80)) {
                record(dialogue, 4_000L, (minute * 60_000 / SpeechTimeline.FRAME_DURATION_MS).toInt(), 1_875)
            }
            align(resume)
            assertIs<AudioSyncStatus.Synced>(next())
        }
        play(position = resume) {
            assertTrue(abs(assertIs<AudioSyncStatus.Synced>(next()).offsetMs - 4_000L) < 100)
            hearContradictoryAudio(resume)
            assertEquals(1, controller.currentModel()!!.segments.size)
        }
        play(position = resume - 60_000L) {
            assertTrue(abs(assertIs<AudioSyncStatus.Synced>(next()).offsetMs + 2_000L) < 100)
        }
    }

    @Test
    fun localConfirmationSurvivesResumeEvenWhenTheShiftDoesNotMove() {
        play {
            assertEquals(AudioSyncStatus.Listening, next())
            hear(dialogue)
            val locked = assertIs<AudioSyncStatus.Synced>(next())
            hear(dialogue)
            assertEquals(locked.offsetMs, controller.currentModel()!!.delayUsAt(0L) / 1_000L)
            assertEquals(2, writes)
        }
        val resume = 45 * 60_000L
        play(position = resume) {
            assertIs<AudioSyncStatus.Synced>(next())
            hearContradictoryAudio(resume)
            assertEquals(2, controller.currentModel()!!.segments.size)
        }
    }

    @Test
    fun smallRefinementsAccumulateAndTheLastOneIsSavedOnExit() {
        play {
            assertEquals(AudioSyncStatus.Listening, next())
            hear(dialogue)
            assertIs<AudioSyncStatus.Synced>(next())
            hear(dialogue)
            writes = 0
            hear(dialogue, 4_160L)
            assertEquals(0, writes)
            hear(dialogue, 4_320L)
            assertEquals(1, writes)
            hear(dialogue, 4_480L)
            assertEquals(1, writes)
            controller.stopSession()
            assertEquals(2, writes)
        }
        play {
            assertTrue(abs(assertIs<AudioSyncStatus.Synced>(next()).offsetMs - 4_480L) < 50)
            hear(dialogue, 4_620L)
        }
        play {
            assertTrue(abs(assertIs<AudioSyncStatus.Synced>(next()).offsetMs - 4_620L) < 50)
        }
        assertEquals(1, scans)
    }

    @Test
    fun withdrawnMappingIsNotRestoredAgain() {
        play {
            assertEquals(AudioSyncStatus.Listening, next())
            hear(dialogue)
            assertIs<AudioSyncStatus.Synced>(next())
        }
        play {
            assertIs<AudioSyncStatus.Synced>(next())
            hear(dialogue)
            hear(dialogue, 4_150L)
            assertTrue(abs(controller.autoDelayMs() - 4_150) < 50)
            record(lines(999), 4_000L, 0, 20_000)
            align()
            assertEquals(AudioSyncStatus.Withdrawn, next())
            assertNull(controller.currentModel())
            assertTrue(saved.isEmpty())
        }
        play { assertEquals(AudioSyncStatus.Listening, next()) }
    }
}
