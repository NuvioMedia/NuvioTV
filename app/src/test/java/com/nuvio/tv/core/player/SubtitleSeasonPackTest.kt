package com.nuvio.tv.core.player

import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSubtitleHttp
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SubtitleSeasonPackTest {

    private fun srt(text: String) = "1\n00:00:01,000 --> 00:00:02,000\n$text\n"

    private val pack = zip(
        "Show.S01E01.720p.srt" to srt("Episode one"),
        "Show.S01E02.WEB.srt" to srt("Two"),
        "Show.S01E02.BluRay.srt" to srt("Episode two, longer"),
        "Show.S01E03.srt" to srt("Episode three, the longest file of all"),
    )

    @Test
    fun picksTheLargestSubtitleOfThePlayingEpisode() {
        val playing = SubtitleEpisode(season = 1, episode = 2)

        val player = SubtitleDownloadBody.decode(pack.toResponseBody(null), "en", episode = playing)
        val sync = AutoSyncSubtitleHttp.readResponseBodyLimited(pack.toResponseBody(null), 4096, "en", playing)

        assertEquals(srt("Episode two, longer"), player)
        assertEquals(player, sync)
    }

    @Test
    fun givesNoSubtitleRatherThanAnotherEpisode() {
        for (playing in listOf(SubtitleEpisode(1, 5), SubtitleEpisode(2, 2))) {
            val error = assertThrows(SubtitleArchiveException::class.java) {
                SubtitleDownloadBody.decode(pack.toResponseBody(null), "en", episode = playing)
            }
            assertEquals(SubtitleArchiveException.Reason.NO_SUBTITLE, error.reason)
        }
    }

    @Test
    fun keepsTheLargestRuleWithoutAnEpisodeOrEpisodeNames() {
        assertEquals(srt("Episode three, the longest file of all"), SubtitleDownloadBody.decode(pack.toResponseBody(null), "en"))

        val releases = zip("Movie.WEB.srt" to srt("Short"), "Movie.BluRay.srt" to srt("The full one"))
        assertEquals(srt("The full one"), SubtitleDownloadBody.decode(releases.toResponseBody(null), "en", episode = SubtitleEpisode(1, 2)))
    }

    @Test
    fun keepsASingleSubtitleWhateverItsName() {
        val single = zip("Show.S01E03.srt" to srt("Only file"))

        assertEquals(srt("Only file"), SubtitleDownloadBody.decode(single.toResponseBody(null), "en", episode = SubtitleEpisode(1, 2)))
    }

    @Test
    fun readsCommonEpisodeTags() {
        val playing = SubtitleEpisode(season = 1, episode = 2)
        for (name in listOf("Show.S01E02.srt", "show.s1e2.srt", "Show S01 E02.srt", "Show.S01E01E02.srt", "Show.S01E01-E02.srt", "Show.1x02.srt", "Show.E02.srt", "Show - Ep 02.srt", "Episode.2.srt")) {
            val tag = SubtitleEpisodeTag.parse(name)
            assertTrue(name, tag != null && tag.matches(playing))
        }
        for (name in listOf("Show.S02E02.srt", "Show.S01E12.srt", "Show.2x02.srt")) {
            assertFalse(name, SubtitleEpisodeTag.parse(name)!!.matches(playing))
        }
        for (name in listOf("Movie.2007.1080p.x264.srt", "Movie.1920x1080.srt", "Movie.DDP5.1.E-AC3.srt", "Movie.HEVC.srt")) {
            assertNull(name, SubtitleEpisodeTag.parse(name))
        }
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, text) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
