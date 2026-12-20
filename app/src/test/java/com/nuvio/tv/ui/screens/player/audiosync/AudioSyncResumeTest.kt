package com.nuvio.tv.ui.screens.player.audiosync

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import androidx.media3.common.text.Cue
import androidx.media3.extractor.text.CuesWithTiming
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioSyncResumeTest {
    private val context = mockk<Context>()
    private val saved = mutableMapOf<String, String>()
    private val writes = LinkedBlockingQueue<String>()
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
        every { preferences.all } answers { saved.toMap() }
        every { preferences.edit() } returns editor
        every { editor.putString(any(), any()) } answers {
            saved[firstArg<String>()] = secondArg<String>()
            writes.add(secondArg<String>())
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

    private inner class Playback {
        val events = LinkedBlockingQueue<AudioSyncStatus>()
        val timeline = SpeechTimeline()
        val controller = AudioSubtitleSyncController(
            context = context,
            manualDelayMs = { 0 },
            onStatus = { events.add(it) },
            requestSwitch = {},
            timeline = timeline,
        )

        fun next() = events.poll(10, TimeUnit.SECONDS)

        fun hear(lines: List<Triple<Long, Long, String>>, shiftMs: Long = 4_000L) {
            val offset = shiftMs + SubtitleAudioAligner.DETECTOR_BIAS_MS.toLong()
            val track = SubtitleSpeechTrack.fromCues(lines.map { (start, end, text) ->
                Triple(start + offset, end + offset, text)
            })
            val frames = track.render(0, 10_000, 1.0)
            frames.forEachIndexed { index, p -> timeline.record(index, p.toFloat()) }
            controller.onPlaybackPosition(0L)
        }
    }

    private fun play(
        media: String = "file",
        url: String = "sub",
        lines: List<Triple<Long, Long, String>> = dialogue,
        position: Long = 0L,
        check: Playback.() -> Unit,
    ) {
        val playback = Playback()
        val controller = playback.controller
        try {
            controller.onSourceChanged("stream?start=$position", media)
            controller.onPlaybackPosition(position)
            controller.startSession(url, lines.map { (start, end, text) ->
                CuesWithTiming(listOf(Cue.Builder().setText(text).build()), start * 1000L, (end - start) * 1000L)
            })
            playback.check()
        } finally {
            controller.release()
        }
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
            writes.clear()
            hear(dialogue, shiftMs = 4_450L)
            // Refinements update the mapping silently.
            assertTrue(writes.poll(10, TimeUnit.SECONDS) != null)
        }
        play(position = 45 * 60_000L) {
            val sync = assertIs<AudioSyncStatus.Synced>(next())
            assertTrue(abs(sync.offsetMs - 4_450L) < 100)
        }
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
            hear(lines(999))
            assertEquals(AudioSyncStatus.Withdrawn, next())
            assertNull(controller.currentModel())
            assertTrue(saved.isEmpty())
        }
        play { assertEquals(AudioSyncStatus.Listening, next()) }
    }
}
