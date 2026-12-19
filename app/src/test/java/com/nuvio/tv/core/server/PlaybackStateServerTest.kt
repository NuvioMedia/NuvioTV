package com.nuvio.tv.core.server

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackStateServerTest {

    @Test
    fun tokenMatchesIsExact() {
        assertTrue(PlaybackStateServer.tokenMatches("abc123", "abc123"))
        assertFalse(PlaybackStateServer.tokenMatches("abc123", "abc12"))
        assertFalse(PlaybackStateServer.tokenMatches("abc123", "abc124"))
        assertFalse(PlaybackStateServer.tokenMatches("abc123", null))
    }

    @Test
    fun snapshotCarriesTitleCodecAndSubtitle() {
        val json = JsonParser.parseString(
            PlaybackStateSnapshot.buildJson(
                playing = true,
                buffering = false,
                engine = "exo",
                title = "Jurassic Park",
                contentName = "Jurassic Park",
                year = "1993",
                contentType = "movie",
                season = null,
                episode = null,
                episodeTitle = null,
                filename = "Jurassic.Park.1993.2160p.DTS-X.5.1-GRP.mkv",
                streamName = "4K DTS:X",
                audioCodecLabel = "DTS",
                audioProfiles = emptyList(),
                audioLanguage = "en",
                audioChannelCount = 6,
                subtitleLanguage = "de",
                subtitleName = "German",
                subtitleSource = "container",
                nowMs = 123L
            )
        ).asJsonObject
        assertEquals(true, json["playing"].asBoolean)
        assertEquals("exo", json["engine"].asString)
        assertEquals("Jurassic Park", json["title"].asString)
        assertEquals("1993", json["year"].asString)
        assertEquals(
            "Jurassic.Park.1993.2160p.DTS-X.5.1-GRP.mkv",
            json["filename"].asString
        )
        // Core DTS + DTS:X filename -> catalogue DTS-X, raw label kept.
        assertEquals("DTS-X", json["audio"].asJsonObject["codec"].asString)
        assertEquals("DTS", json["audio"].asJsonObject["raw_codec"].asString)
        assertEquals("en", json["audio"].asJsonObject["language"].asString)
        assertEquals("de", json["subtitles"].asJsonObject["language"].asString)
        assertEquals("container", json["subtitles"].asJsonObject["source"].asString)
    }

    @Test
    fun snapshotOmitsSubtitleWhenNoneSelected() {
        val json = JsonParser.parseString(
            PlaybackStateSnapshot.buildJson(
                playing = true,
                buffering = false,
                engine = "mpv",
                title = "Nothing",
                contentName = null,
                year = null,
                contentType = null,
                season = 1,
                episode = 4,
                episodeTitle = "The One",
                filename = null,
                streamName = null,
                audioCodecLabel = "opus",
                audioProfiles = emptyList(),
                audioLanguage = "und",
                audioChannelCount = 2,
                subtitleLanguage = null,
                subtitleName = null,
                subtitleSource = null,
                nowMs = 1L
            )
        ).asJsonObject
        assertEquals("mpv", json["engine"].asString)
        assertTrue(json["subtitles"].isJsonNull)
        assertEquals("opus", json["audio"].asJsonObject["raw_codec"].asString)
        assertTrue(json["audio"].asJsonObject["codec"].isJsonNull)
        assertEquals(4, json["episode"].asInt)
    }
}
