package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.mapper.toDomain
import com.nuvio.tv.data.remote.dto.BehaviorHintsDto
import com.nuvio.tv.data.remote.dto.StreamResponseDto
import com.nuvio.tv.domain.model.toStreamAudioDelayLanguage
import com.nuvio.tv.domain.model.toStreamAudioDelayMs
import com.squareup.moshi.Moshi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamAudioDelayTest {

    private val streamResponseAdapter = Moshi.Builder().build().adapter(StreamResponseDto::class.java)

    // --- AudioDelayParts: total ---

    @Test
    fun `stream delay is added to the device delay`() {
        assertEquals(1_450, AudioDelayParts(deviceMs = 200).withStream(1_250).totalMs)
        assertEquals(-800, AudioDelayParts(deviceMs = 200).withStream(-1_000).totalMs)
        assertEquals(200, AudioDelayParts(deviceMs = 200).withStream(0).totalMs)
    }

    @Test
    fun `total delay is clamped to the player range`() {
        assertEquals(AUDIO_DELAY_MAX_MS, AudioDelayParts(deviceMs = 50_000).withStream(20_000).totalMs)
        assertEquals(AUDIO_DELAY_MIN_MS, AudioDelayParts(deviceMs = -50_000).withStream(-20_000).totalMs)
    }

    @Test
    fun `stream and device delays are clamped on input`() {
        assertEquals(AUDIO_DELAY_MAX_MS, AudioDelayParts().withStream(100_000).streamMs)
        assertEquals(AUDIO_DELAY_MIN_MS, AudioDelayParts().withStream(-100_000).streamMs)
        assertEquals(AUDIO_DELAY_MAX_MS, AudioDelayParts().withDevice(100_000).deviceMs)
    }

    // --- AudioDelayParts: what gets persisted ---

    @Test
    fun `manual change without stream delay is a per-file adjustment, not the device delay`() {
        val parts = AudioDelayParts(deviceMs = 100).withManualTotal(325)

        // The per-route calibration is untouched, so the tweak cannot reach other files.
        assertEquals(100, parts.deviceMs)
        assertEquals(225, parts.fileAdjustMs)
        assertEquals(0, parts.streamAdjustMs)
        assertEquals(325, parts.totalMs)
    }

    @Test
    fun `manual change on a stream with delay is a per-file stream adjustment`() {
        val parts = AudioDelayParts(deviceMs = 100).withStream(5_000).withManualTotal(5_300)

        assertEquals(5_300, parts.totalMs)
        assertEquals(100, parts.deviceMs)
        assertEquals(0, parts.fileAdjustMs)
        assertEquals(200, parts.streamAdjustMs)
    }

    @Test
    fun `huge stream delay cannot produce a wild device delay`() {
        // Old bug: stream 100000 + one press saved -39975 as the device delay.
        val parts = AudioDelayParts().withStream(100_000).withManualTotal(AUDIO_DELAY_MAX_MS - 25)

        assertEquals(0, parts.deviceMs)
        assertEquals(-25, parts.streamAdjustMs)
    }

    // --- AudioDelayParts: stream switch / route change / player re-init ---

    @Test
    fun `per-file adjustment survives a source switch but not a snapshot reset`() {
        val onStreamA = AudioDelayParts(deviceMs = 0).withStream(5_000).withManualTotal(5_200)

        // Same file, another source without a hint: only the hint component drops out.
        val onStreamB = onStreamA.withStream(0)
        assertEquals(200, onStreamB.totalMs)
        assertEquals(200, onStreamB.streamAdjustMs)

        // Another file resolves its own snapshot: no adjustment is inherited.
        val otherFile = onStreamB.withAdjustments(fileAdjustMs = 0, streamAdjustMs = 0)
        assertEquals(0, otherFile.totalMs)
        assertEquals(25, otherFile.withManualTotal(25).fileAdjustMs)
    }

    @Test
    fun `clamped total does not corrupt the device delay on stream switch`() {
        val clamped = AudioDelayParts(deviceMs = 10_000).withStream(55_000)
        assertEquals(AUDIO_DELAY_MAX_MS, clamped.totalMs)

        val next = clamped.withStream(0)

        assertEquals(10_000, next.deviceMs)
        assertEquals(10_000, next.totalMs)
    }

    @Test
    fun `switching streams keeps the device delay and the per-file adjustment`() {
        val parts = AudioDelayParts(deviceMs = 150).withStream(5_000).withManualTotal(5_400).withStream(-2_000)

        assertEquals(150, parts.deviceMs)
        assertEquals(250, parts.streamAdjustMs)
        // The total shifts by the hint difference alone.
        assertEquals(-1_600, parts.totalMs)
    }

    @Test
    fun `reloading the stored device delay keeps the tweak on the current stream`() {
        // Player re-init (error recovery, engine failover, libass switch) or a route change.
        val parts = AudioDelayParts(deviceMs = 100).withStream(5_000).withManualTotal(5_300)

        val sameRoute = parts.withDevice(100)
        val bluetoothRoute = parts.withDevice(250)

        assertEquals(5_300, sameRoute.totalMs)
        assertEquals(5_450, bluetoothRoute.totalMs)
        assertEquals(200, bluetoothRoute.streamAdjustMs)
    }

    // --- Hint normalization ---

    @Test
    fun `hint values are rounded, clamped and non-finite values dropped`() {
        assertEquals(1_250, 1_250.toStreamAudioDelayMs())
        assertEquals(1_250, 1_250.4.toStreamAudioDelayMs())
        assertEquals(1_251, 1_250.6.toStreamAudioDelayMs())
        assertEquals(-1_251, (-1_250.6).toStreamAudioDelayMs())
        assertEquals(1_250, 1_250L.toStreamAudioDelayMs())
        assertEquals(AUDIO_DELAY_MAX_MS, 100_000.0.toStreamAudioDelayMs())
        assertEquals(AUDIO_DELAY_MIN_MS, (-100_000.0).toStreamAudioDelayMs())
        assertEquals(AUDIO_DELAY_MAX_MS, 1e12.toStreamAudioDelayMs())
        assertNull(Double.NaN.toStreamAudioDelayMs())
        assertNull(Double.POSITIVE_INFINITY.toStreamAudioDelayMs())
        assertNull(Double.NEGATIVE_INFINITY.toStreamAudioDelayMs())
        assertNull((null as Number?).toStreamAudioDelayMs())
    }

    @Test
    fun `addon behaviorHints audioDelayMs reaches the domain model`() {
        assertEquals(1_240, BehaviorHintsDto(audioDelayMs = 1_240.0).toDomain().audioDelayMs)
        assertEquals(AUDIO_DELAY_MAX_MS, BehaviorHintsDto(audioDelayMs = 100_000.0).toDomain().audioDelayMs)
        assertNull(BehaviorHintsDto(audioDelayMs = Double.NaN).toDomain().audioDelayMs)
        assertNull(BehaviorHintsDto().toDomain().audioDelayMs)
    }

    // --- Real addon JSON ---

    @Test
    fun `addon response with integer, decimal or missing audioDelayMs parses`() {
        val json = """
            {"streams":[
              {"url":"https://a","behaviorHints":{"audioDelayMs":1250}},
              {"url":"https://b","behaviorHints":{"audioDelayMs":1250.6}},
              {"url":"https://c","behaviorHints":{"audioDelayMs":-400.0}},
              {"url":"https://d","behaviorHints":{"audioDelayMs":250000}},
              {"url":"https://e","behaviorHints":{"bingeGroup":"x"}},
              {"url":"https://f"}
            ]}
        """.trimIndent()

        val delays = requireNotNull(streamResponseAdapter.fromJson(json)?.streams)
            .map { it.behaviorHints?.toDomain()?.audioDelayMs }

        assertEquals(listOf(1_250, 1_251, -400, AUDIO_DELAY_MAX_MS, null, null), delays)
    }
    // --- Language-scoped stream delay (audioDelayLanguage) ---

    @Test
    fun `without a language the stream delay applies to every audio track`() {
        assertTrue(StreamDelayScope.appliesToAudio(null, "en", hasSelectedAudio = true))
        val parts = AudioDelayParts(deviceMs = 100).withStream(2_000).withStreamAudioActive(false)
        assertEquals(2_100, parts.totalMs)
    }

    @Test
    fun `stream delay only applies to the audio track in the stream language`() {
        // Original English from the video, Spanish dub from the addon's audio source.
        assertTrue(StreamDelayScope.appliesToAudio("es", "es", hasSelectedAudio = true))
        assertTrue(StreamDelayScope.appliesToAudio("es", "spa", hasSelectedAudio = true))
        assertFalse(StreamDelayScope.appliesToAudio("es", "en", hasSelectedAudio = true))
        assertFalse(StreamDelayScope.appliesToAudio("es", null, hasSelectedAudio = true))
        assertTrue(StreamDelayScope.appliesToAudio("it", "ita", hasSelectedAudio = true))
        // Latin American Spanish is its own language.
        assertFalse(StreamDelayScope.appliesToAudio("es", "es-419", hasSelectedAudio = true))
        assertTrue(StreamDelayScope.appliesToAudio("es-419", "es-419", hasSelectedAudio = true))
        // Tracks not loaded yet: keep the delay so the default dubbed track starts in sync.
        assertTrue(StreamDelayScope.appliesToAudio("es", null, hasSelectedAudio = false))
    }

    @Test
    fun `original audio drops the stream part but keeps the device delay and tweak`() {
        val dubbed = AudioDelayParts(deviceMs = 100).withStream(2_000, "es").withManualTotal(2_300)
        val original = dubbed.withStreamAudioActive(false)

        assertEquals(100, original.totalMs)
        // Switching back restores the stream delay and the tweak.
        assertEquals(2_300, original.withStreamAudioActive(true).totalMs)
    }

    @Test
    fun `audio panel on the original track changes the per-file adjustment only`() {
        val original = AudioDelayParts(deviceMs = 100).withStream(2_000, "es").withStreamAudioActive(false)
        val tweaked = original.withManualTotal(250)

        assertEquals(250, tweaked.totalMs)
        assertEquals(100, tweaked.deviceMs)
        assertEquals(150, tweaked.fileAdjustMs)
        assertEquals(2_250, tweaked.withStreamAudioActive(true).totalMs)
    }

    @Test
    fun `new stream resets the language scope`() {
        val parts = AudioDelayParts().withStream(2_000, "es").withStreamAudioActive(false).withStream(1_000)
        assertNull(parts.streamLanguage)
        assertTrue(parts.streamAudioActive)
        assertEquals(1_000, parts.totalMs)
        assertNull(AudioDelayParts().withStream(1_000, "  ").streamLanguage)
    }

    @Test
    fun `subtitle offset is the stream source offset without the device delay`() {
        val parts = AudioDelayParts(deviceMs = 300).withStream(2_000, "es").withManualTotal(2_450)
        assertEquals(2_150, parts.streamSourceOffsetMs)
        // Still valid while the original audio is playing: the subtitles keep their own timeline.
        assertEquals(2_150, parts.withStreamAudioActive(false).streamSourceOffsetMs)
    }

    @Test
    fun `only embedded subtitles in the stream language are shifted`() {
        assertTrue(StreamDelayScope.appliesToSubtitle("es", "es", true, addonSubtitleActive = false))
        assertFalse(StreamDelayScope.appliesToSubtitle("es", "en", true, addonSubtitleActive = false))
        // Addon (external) subtitles follow the video.
        assertFalse(StreamDelayScope.appliesToSubtitle("es", "es", true, addonSubtitleActive = true))
        assertFalse(StreamDelayScope.appliesToSubtitle("es", null, false, addonSubtitleActive = false))
        // Without a language nothing tells us which subtitles come from the audio source.
        assertFalse(StreamDelayScope.appliesToSubtitle(null, "es", true, addonSubtitleActive = false))
    }

    @Test
    fun `addon behaviorHints audioDelayLanguage parses and is normalized`() {
        val json = """
            {"streams":[
              {"url":"https://a","behaviorHints":{"audioDelayMs":2000,"audioDelayLanguage":" es "}},
              {"url":"https://b","behaviorHints":{"audioDelayMs":2000,"audioDelayLanguage":""}},
              {"url":"https://c","behaviorHints":{"audioDelayMs":2000}}
            ]}
        """.trimIndent()

        val languages = requireNotNull(streamResponseAdapter.fromJson(json)?.streams)
            .map { it.behaviorHints?.toDomain()?.audioDelayLanguage }

        assertEquals(listOf("es", null, null), languages)
        assertNull("x".repeat(36).toStreamAudioDelayLanguage())
    }
}
