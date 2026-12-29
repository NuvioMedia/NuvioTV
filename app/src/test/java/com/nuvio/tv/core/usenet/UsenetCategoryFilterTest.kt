package com.nuvio.tv.core.usenet

import com.nuvio.tv.core.streams.StreamRankingPreset
import com.nuvio.tv.core.streams.StreamRankingSettings
import com.nuvio.tv.core.usenet.UsenetCriterion.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class UsenetCategoryFilterTest {
    private val hdr = UsenetRelease("Movie.2024.1440p.WEB-DL.HEVC.DV.HDR10+.DDP5.1.Atmos.DTS-HD.MA.7.1-G",
        "hdr", size = 20, publishedAt = 10, indexerId = "a")
    private val sdr = UsenetRelease("Movie.2024.720p.BluRay.SDR.AAC2.0-G", "sdr", size = 30, publishedAt = 20, indexerId = "b")
    private val releases = listOf(hdr, sdr)

    @Test fun `each category reads release facts and preserves multiple tags and channels`() {
        assertEquals(setOf("1440p"), RESOLUTION.tags(hdr))
        assertEquals(setOf("WEB-DL"), QUALITY.tags(hdr))
        assertEquals(setOf("HEVC"), ENCODE.tags(hdr))
        assertTrue(VISUAL.tags(hdr).containsAll(listOf("DV", "HDR10+", "HDR+DV")))
        assertEquals(setOf("DD+", "Atmos", "DTS-HD MA"), AUDIO.tags(hdr))
        assertEquals(setOf("5.1", "7.1"), CHANNEL.tags(hdr))
        assertEquals(setOf("Unknown"), CHANNEL.tags(hdr.copy(title = "Film.2024.1080p")))
        assertEquals(setOf("144p"), RESOLUTION.tags(hdr.copy(title = "Film.2024.144p")))
        assertEquals(setOf("b"), INDEXER.tags(sdr))
    }

    @Test fun `any excluded tag hides a release and an included tag bypasses ordinary filters`() {
        var config = UsenetSourceConfiguration(showPasswordedNzbs = false).withRules(CHANNEL, UsenetFilterRules(required = listOf("2.0", "5.1")))
            .withRules(AUDIO, UsenetFilterRules(excluded = listOf("Atmos")))
        assertEquals(listOf(sdr), NewznabProtocol.arrange(releases, config))
        config = config.copy(maxAgeDays = 1).withRules(VISUAL, UsenetFilterRules(included = listOf("DV")))
        assertEquals(listOf(hdr), NewznabProtocol.arrange(releases + hdr.copy(nzbUrl = "locked", passworded = true), config))
    }

    @Test fun `the first enabled criterion wins before preset limits and later criteria break ties`() {
        val config = UsenetSourceConfiguration(maxResults = 1, ranking = StreamRankingSettings(StreamRankingPreset.BALANCED))
            .withRules(RESOLUTION, UsenetFilterRules(preferred = listOf("1440p", "720p")))
            .withRules(QUALITY, UsenetFilterRules(preferred = listOf("BluRay", "WEB-DL")))
        fun first(vararg order: UsenetCriterion) = NewznabProtocol.arrange(releases, config.copy(sortPriority = order.toList())).single()
        assertEquals(hdr, first(RESOLUTION, QUALITY))
        assertEquals(sdr, first(QUALITY, RESOLUTION))
        assertEquals(hdr, first(AUDIO_LANGUAGE, RESOLUTION))
        val updated = config.copy(sortPriority = listOf(SIZE, AGE), smallestFirst = true)
        assertEquals(hdr, NewznabProtocol.arrange(releases, updated).single())
        assertEquals(sdr, NewznabProtocol.arrange(releases, updated.copy(sortPriority = listOf(AGE, SIZE))).single())
        assertEquals(updated, Json.decodeFromString<UsenetSourceConfiguration>(Json.encodeToString(updated)))
        assertEquals(sdr, NewznabProtocol.arrange(releases, config.copy(sortPriority = listOf(RESOLUTION))) { if (it == hdr) 2 else 1 }.single())
    }
}
