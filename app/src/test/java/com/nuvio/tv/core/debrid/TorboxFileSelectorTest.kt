package com.nuvio.tv.core.debrid

import com.nuvio.tv.data.remote.dto.TorboxTorrentFileDto
import com.nuvio.tv.domain.model.StreamClientResolve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TorboxFileSelectorTest {
    private val selector = TorboxFileSelector()

    @Test
    fun `does not treat torrent index as torbox file id`() {
        val selected = selector.selectFile(
            files = listOf(
                file(id = 1, name = "wrong.mkv", size = 20),
                file(id = 9, name = "right.mkv", size = 10)
            ),
            resolve = resolve(fileIdx = 9),
            season = null,
            episode = null
        )

        assertNull(selected)
    }

    @Test
    fun `falls back to filename match`() {
        val selected = selector.selectFile(
            files = listOf(
                file(id = 1, name = "sample.mkv", size = 300),
                file(id = 2, name = "show.s01e02.1080p.mkv", size = 200)
            ),
            resolve = resolve(fileIdx = 88, filename = "show.s01e02.1080p.mkv"),
            season = null,
            episode = null
        )

        assertEquals(2, selected?.id)
    }

    @Test
    fun `falls back to episode pattern before largest video`() {
        val selected = selector.selectFile(
            files = listOf(
                file(id = 1, name = "show.s01e01.mkv", size = 800),
                file(id = 2, name = "show.s01e02.mkv", size = 300)
            ),
            resolve = resolve(fileIdx = null),
            season = 1,
            episode = 2
        )

        assertEquals(2, selected?.id)
    }

    @Test
    fun `falls back to largest playable video`() {
        val selected = selector.selectFile(
            files = listOf(
                file(id = 1, name = "small.txt", size = 900),
                file(id = 2, name = "small.mkv", size = 200),
                file(id = 3, name = "large.mp4", size = 500)
            ),
            resolve = resolve(fileIdx = null),
            season = null,
            episode = null
        )

        assertEquals(3, selected?.id)
    }

    @Test
    fun `matches absolute path when full name is missing`() {
        val files = listOf(
            TorboxTorrentFileDto(id = 1, absolutePath = "/Show/Season 1/Episode.mkv", shortName = "Episode.mkv"),
            TorboxTorrentFileDto(id = 2, absolutePath = "/Show/Season 2/Episode.mkv", shortName = "Episode.mkv"),
        )

        assertEquals(
            2,
            selector.selectFile(files, resolve(null, "Season 2/Episode.mkv"), null, null)?.id,
        )
    }

    @Test
    fun `supports short name only and video mime without extension`() {
        val files = listOf(
            TorboxTorrentFileDto(id = 1, shortName = "Show.S01E01.mkv"),
            TorboxTorrentFileDto(id = 2, name = "Show.S01E02", mimeType = "VIDEO/MATROSKA"),
        )

        assertEquals(1, selector.selectFile(files, resolve(null, "Show.S01E01.mkv"), null, null)?.id)
        assertEquals(2, selector.selectFile(files, resolve(null), 1, 2)?.id)
    }

    @Test
    fun `single playable video is selected when filename hint does not match`() {
        val files = listOf(
            file(id = 0, name = "Release/Info.nfo", size = 2_000),
            file(id = 1, name = "Release/movie.2026.2160p.mkv", size = 19_000),
        )

        assertEquals(1, selector.selectFile(files, resolve(null, "Some.Other.Name.2160p.mkv"), null, null)?.id)
    }

    @Test
    fun `MediaFusion folder name hint without extension selects nested video`() {
        // Recorded: MediaFusion behaviorHints.filename vs TorBox mylist file name.
        val addonFilename = "Raja Shivaji 2026 4K 2160p ÑF WEB DL DUAL DDP5.1 H 265-Spidey"
        val files = listOf(
            TorboxTorrentFileDto(
                id = 0,
                name = "$addonFilename/$addonFilename.mkv",
                mimeType = "video/x-matroska",
                size = 19_142_082_624,
            ),
        )

        assertEquals(0, selector.selectFile(files, resolve(null, addonFilename), null, null)?.id)
    }

    @Test
    fun `extensionless release hint picks main video over sample`() {
        val release = "Movie.2026.2160p.WEB-DL.DDP5.1.H.265-GRP"
        val files = listOf(
            file(id = 0, name = "$release/Sample/$release.sample.mkv", size = 50_000_000),
            file(id = 1, name = "$release/$release.mkv", size = 19_000_000_000),
        )

        assertEquals(1, selector.selectFile(files, resolve(null, release), null, null)?.id)
    }

    @Test
    fun `extensionless hint matching no file stays ambiguous across multiple videos`() {
        val files = listOf(
            file(id = 0, name = "Pack/Movie.One.mkv", size = 900),
            file(id = 1, name = "Pack/Movie.Two.mkv", size = 800),
        )

        assertNull(selector.selectFile(files, resolve(null, "Unrelated.Release"), null, null))
    }

    @Test
    fun `single video of another episode is not selected for an episode request`() {
        val files = listOf(file(id = 0, name = "Show.S01E01.mkv", size = 900))

        assertNull(selector.selectFile(files, resolve(null, "Show.S01E05.mkv"), 1, 5))
    }

    private fun file(id: Int, name: String, size: Long): TorboxTorrentFileDto = TorboxTorrentFileDto(
        id = id,
        name = name,
        shortName = null,
        absolutePath = null,
        mimeType = null,
        size = size
    )

    private fun resolve(
        fileIdx: Int?,
        filename: String? = null
    ): StreamClientResolve = StreamClientResolve(
        type = "debrid",
        infoHash = "hash",
        fileIdx = fileIdx,
        magnetUri = "magnet:?xt=urn:btih:hash",
        sources = null,
        torrentName = "show",
        filename = filename,
        mediaType = "series",
        mediaId = "tt1:1:2",
        mediaOnlyId = "tt1",
        title = "show",
        season = null,
        episode = null,
        service = "torbox",
        serviceIndex = 0,
        serviceExtension = null,
        isCached = true
    )
}
